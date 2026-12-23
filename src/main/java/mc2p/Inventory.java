package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The mannequin's inventory. The items themselves live in the world, in the vanilla command storage
 * mc2p:inv/<mannequin uuid> as a list shaped like a chest's Items (each with a Slot byte), and only
 * ever move with data commands, so their exact data never leaves the server. This class keeps a
 * mirror for listing and planning, cached on disk and re-read from storage when feedback allows.
 *
 * Slots: 0-8 hotbar, 9-35 main, 36 feet, 37 legs, 38 chest, 39 head, 40 offhand.
 */
public final class Inventory {
	public static final int SIZE = 41, OFFHAND = 40;
	private static final String[] EQUIP = {"feet", "legs", "chest", "head"};

	private static final ItemStack[] SLOTS = new ItemStack[SIZE];
	private static int selected;

	/** Pickups sent but not yet confirmed: item entity id to the plan. */
	private record Pickup(UUID item, int slot, ItemStack result, int picked, long sentMs, boolean fromUser) {}
	/** Item entities that first showed up within 5.5 blocks of the local player: thrown by them, or from a block they broke. */
	private static final java.util.Set<Integer> FROM_USER = new java.util.HashSet<>();
	private static final Map<Integer, Pickup> PENDING = new HashMap<>();
	/** Pickups whose item is gone and whose slot is being read back. Until then the client's copy doesn't show them. */
	private static final Set<Pickup> CONFIRMING = new HashSet<>();
	/** Item entity id to the entity id that collected it, from the take-item packet. */
	private static final Map<Integer, Integer> TAKEN = new HashMap<>();
	private static final Map<Integer, Long> FIRST_SEEN = new HashMap<>();
	private static final Set<UUID> DROPPED_BY_US = new HashSet<>();
	private static boolean deathHandled;

	static {
		Arrays.fill(SLOTS, ItemStack.EMPTY);
	}

	private Inventory() {}

	public static ItemStack get(int slot) {
		return SLOTS[slot];
	}

	public static ItemStack held() {
		return SLOTS[selected];
	}

	public static int selected() {
		return selected;
	}

	static String storage() {
		return "mc2p:inv/" + Avatar.uuid();
	}

	private static String at(int slot) {
		return storage() + " items[{Slot:" + slot + "b}]";
	}

	private static String m() {
		return String.valueOf(Avatar.uuid());
	}

	// ---- binding and persistence ----

	/** A new or rebound mannequin: load the cached mirror, then ask the world for the truth. */
	static void onBind(boolean fresh) {
		Arrays.fill(SLOTS, ItemStack.EMPTY);
		selected = 0;
		deathHandled = false;
		PENDING.clear();
		CONFIRMING.clear();
		if (fresh) {
			Hunger.reset();
			Xp.level = Xp.points = 0; // a new mannequin starts with no experience, as a respawned player does
			Avatar.send("data remove storage " + storage() + " items");
			save();
			return;
		}
		load();
		resync();
	}

	/** Re-reads the stored items through command feedback; keeps the mirror if feedback is off. */
	public static void resync() {
		resync(true);
	}

	private static void resync(boolean again) {
		if (Avatar.uuid() == null) {
			return;
		}
		Feedback.expectStorage(storage(), -1, 3000).whenComplete((reply, err) -> Minecraft.getInstance().execute(() -> {
			if (reply == null) {
				if (again) {
					resync(false); // the answer got lost: once more
				}
				return;
			}
			try {
				Object[] args = ((TranslatableContents) firstTranslatable(reply).getContents()).getArgs();
				CompoundTag root = TagParser.parseCompoundFully(((Component) args[1]).getString());
				Xp.load(root);
				var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
				Arrays.fill(SLOTS, ItemStack.EMPTY);
				for (Tag t : root.getListOrEmpty("items")) {
					if (t instanceof CompoundTag c) {
						int slot = c.getByteOr("Slot", (byte) -1);
						if (slot >= 0 && slot < SIZE) {
							SLOTS[slot] = ItemStack.CODEC.parse(ops, c).result().orElse(ItemStack.EMPTY);
						}
					}
				}
				save();
				refreshEquipment();
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p could not read the stored inventory", e);
			}
		}));
		Avatar.send("data get storage " + storage());
	}

	private static Component firstTranslatable(Component c) {
		if (c.getContents() instanceof TranslatableContents) {
			return c;
		}
		for (Component s : c.getSiblings()) {
			Component f = firstTranslatable(s);
			if (f != null && f.getContents() instanceof TranslatableContents) {
				return f;
			}
		}
		return c;
	}

	private static Path cacheFile() {
		return Bridge.infoFile().resolveSibling("inventory").resolve(Avatar.uuid() + ".json");
	}

	static void save() {
		ClientLevel level = Minecraft.getInstance().level;
		if (Avatar.uuid() == null || level == null) {
			return;
		}
		var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
		JsonObject o = new JsonObject();
		o.addProperty("selected", selected);
		o.addProperty("food", Hunger.food);
		o.addProperty("saturation", Hunger.saturation);
		JsonArray arr = new JsonArray();
		for (ItemStack s : SLOTS) {
			arr.add(ItemStack.OPTIONAL_CODEC.encodeStart(ops, s).result().orElse(new JsonObject()));
		}
		o.add("slots", arr);
		try {
			Files.createDirectories(cacheFile().getParent());
			Files.writeString(cacheFile(), o.toString());
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p could not cache the inventory", e);
		}
		Advancements.inventoryChanged();
	}

	private static void load() {
		ClientLevel level = Minecraft.getInstance().level;
		try {
			if (level == null || !Files.isRegularFile(cacheFile())) {
				return;
			}
			var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
			JsonObject o = JsonParser.parseString(Files.readString(cacheFile())).getAsJsonObject();
			selected = o.get("selected").getAsInt();
			Hunger.food = o.has("food") ? o.get("food").getAsInt() : 20;
			Hunger.saturation = o.has("saturation") ? o.get("saturation").getAsFloat() : 5f;
			JsonArray arr = o.getAsJsonArray("slots");
			for (int i = 0; i < Math.min(SIZE, arr.size()); i++) {
				JsonElement e = arr.get(i);
				SLOTS[i] = ItemStack.OPTIONAL_CODEC.parse(ops, e).result().orElse(ItemStack.EMPTY);
			}
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p could not read the inventory cache", e);
		}
	}

	// ---- equipment ----

	/** Copies what is selected and worn from storage onto the mannequin's real equipment slots. */
	public static void refreshEquipment() {
		equip("mainhand", selected);
		equip("offhand", OFFHAND);
		for (int i = 0; i < 4; i++) {
			equip(EQUIP[i], 36 + i);
		}
	}

	private static void equip(String slotName, int slot) {
		if (SLOTS[slot].isEmpty()) {
			Avatar.send("data remove entity " + m() + " equipment." + slotName);
		} else {
			Avatar.send("data modify entity " + m() + " equipment." + slotName + " set from storage " + at(slot));
		}
	}

	public static void select(int hotbar) {
		selected = Math.clamp(hotbar, 0, 8);
		equip("mainhand", selected);
		save();
	}

	public static void swapHands() {
		move(selected, OFFHAND);
		refreshEquipment();
	}

	/**
	 * Curse of Binding (binding_curse.json, prevent_armor_change): a cursed item in an armor slot can't be taken out,
	 * except in creative (ArmorSlot.mayPickup). Says why when the slot is locked, null when it isn't.
	 */
	static @org.jspecify.annotations.Nullable String bound(int slot) {
		if (slot >= 36 && slot < 40 && !Actions.creative()
				&& net.minecraft.world.item.enchantment.EnchantmentHelper.has(SLOTS[slot], net.minecraft.world.item.enchantment.EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE)) {
			return "the " + name(SLOTS[slot]) + " has Curse of Binding: it can't come off";
		}
		return null;
	}

	/** Swaps two slots, empty or not. */
	public static void move(int a, int b) {
		if (a == b) {
			return;
		}
		// Through a temporary slot number so the two renames don't collide.
		if (!SLOTS[a].isEmpty()) {
			Avatar.send("data modify storage " + at(a) + ".Slot set value 99b");
		}
		if (!SLOTS[b].isEmpty()) {
			Avatar.send("data modify storage " + at(b) + ".Slot set value " + a + "b");
		}
		if (!SLOTS[a].isEmpty()) {
			Avatar.send("data modify storage " + storage() + " items[{Slot:99b}].Slot set value " + b + "b");
		}
		ItemStack t = SLOTS[a];
		SLOTS[a] = SLOTS[b];
		SLOTS[b] = t;
		save();
	}

	/** Changes one slot's count by delta (negative to use up), removing the stack at zero. */
	public static void adjust(int slot, int delta) {
		ItemStack s = SLOTS[slot];
		if (s.isEmpty()) {
			return;
		}
		int n = s.getCount() + delta;
		if (n <= 0) {
			Avatar.send("data remove storage " + at(slot));
			SLOTS[slot] = ItemStack.EMPTY;
		} else {
			Avatar.send("data modify storage " + at(slot) + ".count set value " + n);
			SLOTS[slot] = s.copyWithCount(n);
		}
		if (slot == selected || slot >= 36) {
			refreshEquipment();
		}
		save();
	}

	/** Adds a stack made from plain data (crafting results). Returns false when there is no room. */
	public static boolean addNew(ItemStack stack, String snbt) {
		int slot = planInsert(stack);
		if (slot < 0) {
			return false;
		}
		if (SLOTS[slot].isEmpty()) {
			Avatar.send("data modify storage " + storage() + " items append value " + snbt.replaceFirst("\\{", "{Slot:" + slot + "b,"));
			SLOTS[slot] = stack.copy();
		} else {
			int n = SLOTS[slot].getCount() + stack.getCount();
			Avatar.send("data modify storage " + at(slot) + ".count set value " + n);
			SLOTS[slot] = SLOTS[slot].copyWithCount(n);
		}
		if (slot == selected) {
			refreshEquipment();
		}
		save();
		return true;
	}

	/** How many of an item the inventory holds, all slots together. */
	static int count(net.minecraft.world.item.Item item) {
		int n = 0;
		for (ItemStack s : SLOTS) {
			if (s.is(item)) {
				n += s.getCount();
			}
		}
		return n;
	}

	/** Takes n of an item from wherever it is (lapis for the enchanting table). */
	static void takeItems(net.minecraft.world.item.Item item, int n) {
		for (int i = 0; i < SIZE && n > 0; i++) {
			if (SLOTS[i].is(item)) {
				int k = Math.min(n, SLOTS[i].getCount());
				adjust(i, -k);
				n -= k;
			}
		}
	}

	/** Sets a slot's damage (Mending). */
	static void setDamage(int slot, int damage) {
		Avatar.send("data modify storage " + at(slot) + ".components.\"minecraft:damage\" set value " + damage);
		ItemStack c = SLOTS[slot].copy();
		c.setDamageValue(damage);
		SLOTS[slot] = c;
		if (slot == selected || slot >= 36) {
			refreshEquipment();
		}
		save();
	}

	/** Swaps the held stack for another (a compass that now tracks a lodestone). */
	static void replaceHeld(ItemStack c) {
		Avatar.send("data modify storage " + at(selected) + " set value " + snbt(c).replaceFirst("\\{", "{Slot:" + selected + "b,"));
		SLOTS[selected] = c.copy();
		refreshEquipment();
		save();
	}

	/** A stack in the game's own save format, as SNBT for /data and /summon. */
	static String snbt(ItemStack s) {
		var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
		return ItemStack.CODEC.encodeStart(ops, s).getOrThrow().toString();
	}

	/**
	 * Uses up one of the held item and hands back what it turns into (a bucket after pouring, a bowl
	 * after stew): into the same slot when that emptied, else wherever it fits, else dropped at the
	 * feet. Vanilla's ItemUtils.createFilledResult does the same for a player.
	 */
	public static void useUpHeld(ItemStack result) {
		int slot = selected;
		adjust(slot, -1);
		if (result.isEmpty()) {
			return;
		}
		String nbt = snbt(result);
		if (SLOTS[slot].isEmpty()) {
			Avatar.send("data modify storage " + storage() + " items append value " + nbt.replaceFirst("\\{", "{Slot:" + slot + "b,"));
			SLOTS[slot] = result.copy();
			refreshEquipment();
			save();
		} else if (!addNew(result, nbt)) {
			Avatar.send("execute at " + m() + " run summon item ~ ~0.5 ~ {PickupDelay:40s,Item:" + nbt + "}");
			Events.add("no room for the " + name(result) + ", so it dropped", null);
		}
	}

	/** Where a bow draws its arrow from, as Player.getProjectile looks: the offhand, then the main hand, then the rest in order. */
	static int findArrow() {
		if (SLOTS[40].is(net.minecraft.tags.ItemTags.ARROWS)) {
			return 40;
		}
		if (SLOTS[selected].is(net.minecraft.tags.ItemTags.ARROWS)) {
			return selected;
		}
		for (int i = 0; i < 36; i++) {
			if (SLOTS[i].is(net.minecraft.tags.ItemTags.ARROWS)) {
				return i;
			}
		}
		return -1;
	}

	/** A pickup still on its way into this slot: the client's copy doesn't show it yet. */
	private static @Nullable Pickup onItsWay(int slot) {
		for (Pickup p : PENDING.values()) {
			if (p.slot() == slot) {
				return p;
			}
		}
		for (Pickup p : CONFIRMING) {
			if (p.slot() == slot) {
				return p;
			}
		}
		return null;
	}

	/**
	 * The slot a picked-up stack goes to, or -1 for "not now". One pickup per slot at a time: two of the same item lying
	 * together were once sent to the same slot, and the second was destroyed (seen 2026-12-18). A stack that will fit
	 * on top of one still arriving waits for it, so it doesn't start a second stack.
	 */
	private static int pickupSlot(ItemStack stack) {
		for (int i = 0; i < 36; i++) {
			Pickup p = onItsWay(i);
			if (p != null && ItemStack.isSameItemSameComponents(p.result(), stack) && p.result().getCount() + stack.getCount() <= stack.getMaxStackSize()) {
				return -1;
			}
		}
		int slot = planInsert(stack);
		if (slot >= 0 && onItsWay(slot) == null) {
			return slot;
		}
		for (int i = 0; i < 36; i++) {
			if (SLOTS[i].isEmpty() && onItsWay(i) == null) {
				return i;
			}
		}
		return -1;
	}

	/** Where a stack would go: a matching stack with room for all of it, else the first empty slot (hotbar first). */
	static int planInsert(ItemStack stack) {
		for (int i = 0; i < 36; i++) {
			ItemStack s = SLOTS[i];
			if (!s.isEmpty() && ItemStack.isSameItemSameComponents(s, stack) && s.getCount() + stack.getCount() <= s.getMaxStackSize()) {
				return i;
			}
		}
		for (int i = 0; i < 36; i++) {
			if (SLOTS[i].isEmpty()) {
				return i;
			}
		}
		return -1;
	}

	// ---- durability ----

	/** Uses up durability on the held item, with Unbreaking's chance to skip, and breaks it at zero. */
	static void damageHeld(int amount, ClientLevel level) {
		damageHeldConverting(amount, level, ItemStack.EMPTY);
	}

	/** damageHeld, with what the item turns into when it breaks (ItemStack.hurtAndConvertOnBreak: a fishing rod for a stick). */
	static void damageHeldConverting(int amount, ClientLevel level, ItemStack brokenInto) {
		damageSlot(selected, amount, level, brokenInto);
	}

	/** Wear on something worn (36-39) or in the offhand (40), the way damageHeld wears the held item. */
	static void damageWorn(int slot, int amount, ClientLevel level) {
		damageSlot(slot, amount, level, ItemStack.EMPTY);
	}

	private static void damageSlot(int slot, int amount, ClientLevel level, ItemStack brokenInto) {
		ItemStack s = SLOTS[slot];
		if (!s.isDamageableItem()) {
			return;
		}
		// unbreaking.json: each point is skipped at level/(level+1), or 0.4 x level/(level+1) for armor
		// (#enchantable/armor), rolled once per point as vanilla's remove_binomial does.
		int unbreaking = Hands.enchantLevel(level, net.minecraft.world.item.enchantment.Enchantments.UNBREAKING, s);
		double skip = unbreaking == 0 ? 0 : (s.is(net.minecraft.tags.ItemTags.ARMOR_ENCHANTABLE) ? 0.4 : 1.0) * unbreaking / (unbreaking + 1.0);
		int taken = 0;
		for (int i = 0; i < amount; i++) {
			if (Math.random() >= skip) {
				taken++;
			}
		}
		if (taken == 0) {
			return;
		}
		int damage = s.getDamageValue() + taken;
		Advancements.durabilityChanged(s, damage);
		if (damage >= s.getMaxDamage()) {
			Avatar.send("data remove storage " + at(slot));
			SLOTS[slot] = ItemStack.EMPTY;
			Avatar.send("execute at " + m() + " run playsound minecraft:entity.item.break player @a ~ ~ ~");
			Events.add("the " + name(s) + " broke", null);
			if (slot == selected && brokenInto.isEmpty()) {
				Actions.stopSoon("your " + name(s) + " broke"); // a player stops there too
			}
			if (!brokenInto.isEmpty() && slot == selected) {
				useUpHeld(brokenInto); // the slot is empty now, so the new item goes into it
				return;
			}
		} else {
			Avatar.send("data modify storage " + at(slot) + ".components.\"minecraft:damage\" set value " + damage);
			ItemStack c = s.copy();
			c.setDamageValue(damage);
			SLOTS[slot] = c;
		}
		if (slot == selected) {
			equip("mainhand", selected);
		} else if (slot == OFFHAND) {
			equip("offhand", OFFHAND);
		} else if (slot >= 36 && slot < 40) {
			equip(EQUIP[slot - 36], slot);
		}
		save();
	}

	// ---- containers (opened with [use]) ----

	/**
	 * What the server holds in one slot of a container block, read with /data get (null when the slot is empty). The
	 * client's copy (Hands.containerItems) can be stale: trusting it, a furnace `put` on a server left items only in
	 * that copy, and the server never had them (2026-12-12). So every put and take checks the server before and after.
	 */
	static CompletableFuture<CompoundTag> serverSlot(net.minecraft.core.BlockPos p, int containerSlot) {
		CompletableFuture<Component> reply = Feedback.expectAny(java.util.Set.of("commands.data.block.query", "arguments.nbtpath.nothing_found"), 3000);
		Avatar.send("data get block " + p.getX() + " " + p.getY() + " " + p.getZ() + " Items[{Slot:" + containerSlot + "b}]");
		return reply.thenApply(c -> {
			Component f = Hands.find(c);
			if (!(f.getContents() instanceof TranslatableContents tc) || !tc.getKey().equals("commands.data.block.query")) {
				return null;
			}
			try {
				Tag tag = TagParser.parseCompoundFully("{v:" + ((Component) tc.getArgs()[3]).getString() + "}").get("v");
				return tag instanceof CompoundTag ct ? ct : null;
			} catch (Exception e) {
				return null;
			}
		});
	}

	/** Runs on the game thread, and hands back what it returns. */
	private static <T> CompletableFuture<T> onGame(java.util.function.Supplier<T> work) {
		return CompletableFuture.supplyAsync(work, Minecraft.getInstance());
	}

	private static String itemText(CompoundTag c) {
		return c.getIntOr("count", 1) + " " + c.getStringOr("id", "?").replace("minecraft:", "");
	}

	/** Replaces one slot in the client's copy of the open container with what the server says it holds. */
	private static void mirrorSlot(int containerSlot, @org.jspecify.annotations.Nullable CompoundTag server) {
		java.util.List<CompoundTag> list = new java.util.ArrayList<>();
		for (CompoundTag c : Hands.containerItems) {
			if (c.getByteOr("Slot", (byte) -1) != containerSlot) {
				list.add(c);
			}
		}
		if (server != null) {
			list.add(server);
		}
		Hands.containerItems = list.toArray(CompoundTag[]::new);
	}

	/**
	 * Takes a container slot into the inventory, from what the server holds there (not the client's copy), and only
	 * removes it from the container once it's in the inventory storage. Game thread to start; the answer comes later.
	 */
	public static CompletableFuture<String> take(int containerSlot) {
		net.minecraft.core.BlockPos p = Hands.openContainer;
		Mannequin m = Avatar.entity();
		if (p == null || m == null) {
			return CompletableFuture.completedFuture("no container is open; [use] one first");
		}
		if (m.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > Hands.BLOCK_REACH + 0.5) {
			return CompletableFuture.completedFuture("the container is out of reach");
		}
		return serverSlot(p, containerSlot).thenCompose(found -> onGame(() -> {
			mirrorSlot(containerSlot, found);
			if (found == null) {
				return CompletableFuture.completedFuture("container slot " + (containerSlot + 1) + " is empty");
			}
			var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
			ItemStack stack = ItemStack.CODEC.parse(ops, found).result().orElse(ItemStack.EMPTY);
			int slot = planInsert(stack);
			if (stack.isEmpty() || slot < 0) {
				return CompletableFuture.completedFuture("no room");
			}
			String block = "block " + p.getX() + " " + p.getY() + " " + p.getZ();
			if (SLOTS[slot].isEmpty()) {
				Avatar.send("data modify storage " + storage() + " moving set from " + block + " Items[{Slot:" + containerSlot + "b}]");
				Avatar.send("data modify storage " + storage() + " moving.Slot set value " + slot + "b");
				Avatar.send("data modify storage " + storage() + " items append from storage " + storage() + " moving");
				Avatar.send("data remove storage " + storage() + " moving");
				SLOTS[slot] = stack;
			} else {
				int n = SLOTS[slot].getCount() + stack.getCount();
				Avatar.send("data modify storage " + at(slot) + ".count set value " + n);
				SLOTS[slot] = SLOTS[slot].copyWithCount(n);
			}
			if (containerSlot <= 2 && Minecraft.getInstance().level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.BrewingStandBlockEntity) {
				Advancements.brewedPotion(); // BrewingStandMenu's potion slot: brewed_potion when a player takes one out
			}
			if (containerSlot == 2 && Minecraft.getInstance().level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) {
				Xp.furnaceOutput(p); // the XP the smelted items owe goes to whoever takes them
			}
			Avatar.send("data remove " + block + " Items[{Slot:" + containerSlot + "b}]");
			if (slot == selected) {
				refreshEquipment();
			}
			save();
			resync(); // the inventory storage, read back: what the server really holds now
			String took = "took " + stack.getCount() + " " + name(stack);
			return serverSlot(p, containerSlot).thenApply(after -> {
				Minecraft.getInstance().execute(() -> mirrorSlot(containerSlot, after));
				return after == null ? took : took + ", but container slot " + (containerSlot + 1) + " still shows " + itemText(after)
					+ " on the server: check with container and your inventory";
			});
		})).thenCompose(f -> f);
	}

	/**
	 * Puts a stack into the open container: into slot `to` (from 0) when given, as dragging it there would, else the first
	 * free one. The slot is checked empty on the server first; the stack is copied into it from a staging spot in the
	 * inventory storage (Slot already set, so a failed copy can't renumber another item); and it leaves the inventory only
	 * once the server shows it in the container. Game thread to start; the answer comes later.
	 */
	public static CompletableFuture<String> put(int slot, int to) {
		net.minecraft.core.BlockPos p = Hands.openContainer;
		Mannequin m = Avatar.entity();
		if (p == null || m == null) {
			return CompletableFuture.completedFuture("no container is open; [use] one first");
		}
		if (SLOTS[slot].isEmpty()) {
			return CompletableFuture.completedFuture("that slot is empty");
		}
		if (bound(slot) != null) {
			return CompletableFuture.completedFuture(bound(slot));
		}
		if (m.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > Hands.BLOCK_REACH + 0.5) {
			return CompletableFuture.completedFuture("the container is out of reach");
		}
		int size = Minecraft.getInstance().level.getBlockEntity(p) instanceof net.minecraft.world.Container c ? c.getContainerSize() : 27;
		java.util.Set<Integer> used = new java.util.HashSet<>();
		for (CompoundTag c : Hands.containerItems) {
			used.add((int) c.getByteOr("Slot", (byte) -1));
		}
		int free = -1;
		if (to >= 0) {
			if (to >= size) {
				return CompletableFuture.completedFuture("the container has slots 1-" + size);
			}
			if (used.contains(to)) {
				return CompletableFuture.completedFuture("container slot " + (to + 1) + " is taken");
			}
			free = to;
		}
		for (int i = 0; i < size && free < 0; i++) {
			if (!used.contains(i)) {
				free = i;
			}
		}
		if (free < 0) {
			return CompletableFuture.completedFuture("the container is full");
		}
		final int target = free;
		final ItemStack moving = SLOTS[slot];
		final String what = moving.getCount() + " " + name(moving);
		final String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(moving.getItem()).toString();
		String block = "block " + p.getX() + " " + p.getY() + " " + p.getZ();
		return serverSlot(p, target).thenCompose(before -> onGame(() -> {
			if (before != null) {
				mirrorSlot(target, before);
				return CompletableFuture.completedFuture("container slot " + (target + 1) + " already holds " + itemText(before) + " on the server; nothing moved");
			}
			Avatar.send("data modify storage " + storage() + " moving set from storage " + at(slot));
			Avatar.send("data modify storage " + storage() + " moving.Slot set value " + target + "b");
			Avatar.send("data modify " + block + " Items append from storage " + storage() + " moving");
			Avatar.send("data remove storage " + storage() + " moving");
			return serverSlot(p, target).thenCompose(after -> onGame(() -> {
				mirrorSlot(target, after);
				boolean arrived = after != null && after.getStringOr("id", "").equals(id) && after.getIntOr("count", 1) == moving.getCount();
				if (!arrived) {
					return "the container didn't take the " + what + " (the server shows container slot " + (target + 1) + " "
						+ (after == null ? "empty" : "holding " + itemText(after)) + "); it's still in your inventory";
				}
				Avatar.send("data remove storage " + at(slot));
				if (SLOTS[slot] == moving) {
					SLOTS[slot] = ItemStack.EMPTY;
				}
				if (slot == selected || slot >= 36) {
					refreshEquipment();
				}
				save();
				return "put " + what + " in container slot " + (target + 1);
			}));
		})).thenCompose(f -> f);
	}

	// ---- pickup ----

	static void onTake(int itemId, int collectorId) {
		TAKEN.put(itemId, collectorId);
		ClientLevel level = Minecraft.getInstance().level;
		Mannequin m = Avatar.entity();
		if (level != null && level.getEntity(itemId) instanceof ItemEntity item && DROPPED_BY_US.contains(item.getUUID())
			&& (m == null || collectorId != m.getId()) && level.getEntity(collectorId) instanceof Entity by) {
			Advancements.thrownItemPickedUp(by, item.getItem().copy()); // a mob took what the mannequin threw
		}
	}

	/**
	 * ClientEntityEvents.ENTITY_LOAD: an item that appears close to the local player came from them (the client isn't told
	 * who threw an item), so picking it up wakes Claude, since an item handed over is meant for it (since 2026-12-12). The
	 * mannequin's own throws don't count.
	 */
	static void onItemLoad(Entity e) {
		var you = Minecraft.getInstance().player;
		if (e instanceof ItemEntity && you != null && !DROPPED_BY_US.contains(e.getUUID()) && e.distanceTo(you) <= 5.5) {
			FROM_USER.add(e.getId());
		}
	}

	/**
	 * An item entity left the client. If our pickup commands were waiting on it and nobody else collected it, the storage
	 * is read back, and only what's really there counts as picked up: an item a blast or a despawn removed, or one the
	 * commands couldn't copy, would otherwise be logged as "picked up" all the same (seen 2026-12-12).
	 */
	static void onUnload(Entity e) {
		Pickup p = PENDING.remove(e.getId());
		Integer collector = TAKEN.remove(e.getId());
		FIRST_SEEN.remove(e.getId());
		FROM_USER.remove(e.getId());
		Mannequin m = Avatar.entity();
		if (p == null) {
			return;
		}
		if (collector != null && (m == null || collector != m.getId())) {
			return; // you (or a mob) got there first; our commands found nothing to copy
		}
		String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(p.result().getItem()).toString();
		CompletableFuture<Component> reply = Feedback.expectStorage(storage(), p.slot(), 3000);
		CONFIRMING.add(p);
		Avatar.send("data get storage " + at(p.slot()));
		reply.whenComplete((c, err) -> Minecraft.getInstance().execute(() -> {
			CONFIRMING.remove(p);
			CompoundTag got = null;
			if (c != null && Hands.find(c).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.storage.query")) {
				try {
					Tag tag = TagParser.parseCompoundFully("{v:" + ((Component) tc.getArgs()[1]).getString() + "}").get("v");
					got = tag instanceof CompoundTag ct ? ct : null;
				} catch (Exception ignored) {
					// unreadable: treated as not there
				}
			}
			if (got == null || !got.getStringOr("id", "").equals(id) || got.getIntOr("count", 1) != p.result().getCount()) {
				resync(); // the storage decides; the client's guess goes
				return;
			}
			SLOTS[p.slot()] = p.result();
			if (p.slot() == selected) {
				refreshEquipment();
			}
			save();
			String picked = "picked up " + p.picked() + " " + name(p.result()) + (p.fromUser() ? " that your user gave you" : "");
			if (!Actions.note(picked)) {
				// during a chain the pickup goes in its log instead, once; one the local player handed over wakes Claude
				if (p.fromUser()) {
					Events.addUrgent(picked, null);
				} else {
					Events.add(picked, null);
				}
			}
		}));
	}

	static void tick(Mannequin m, ClientLevel level) {
		if (m.isDeadOrDying()) {
			onDeath(m);
			return;
		}
		long now = System.currentTimeMillis();
		// A pickup still waiting after 3 s didn't happen: the item vanished some other way, or the guarded commands left it on the
		// ground because the storage didn't hold what the client expected. Read the storage back before trying again.
		if (PENDING.values().removeIf(p -> now - p.sentMs() > 3000)) {
			resync();
		}
		AABB box = m.getBoundingBox().inflate(1.0, 0.5, 1.0);
		for (Entity it : level.getEntities(m, box, x -> x instanceof ItemEntity && !Fishing.isBobber(x) || Uses.isOurStuckArrow(x))) {
			// Our own arrows stuck in a block come back the same way (vanilla lets only players pick arrows up).
			ItemStack stack = it instanceof ItemEntity ie ? ie.getItem() : Uses.arrowStack(it);
			String field = it instanceof ItemEntity ? "Item" : "item";
			if (PENDING.containsKey(it.getId()) || stack.isEmpty()) {
				continue;
			}
			long seen = FIRST_SEEN.computeIfAbsent(it.getId(), k -> now);
			long delayMs = DROPPED_BY_US.contains(it.getUUID()) ? 2000 : 500; // vanilla 40 and 10 ticks
			if (now - seen < delayMs) {
				continue;
			}
			int slot = pickupSlot(stack);
			if (slot < 0) {
				continue;
			}
			String item = it.getUUID().toString();
			String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
			// The slot has to hold what the client thinks it does. If so the item gets a tag, and only a tagged item is copied
			// and then removed: with a stale client copy it stays on the ground instead of being destroyed. Each command names
			// the item, so if someone else took it first they all do nothing.
			String as = "execute as " + item + " ", got = as + "if entity @s[tag=mc2p_got] run ";
			ItemStack result;
			if (SLOTS[slot].isEmpty()) {
				Avatar.send(as + "unless data storage " + storage() + " items[{Slot:" + slot + "b}] run tag @s add mc2p_got");
				Avatar.send(got + "data modify storage " + storage() + " items append from entity @s " + field);
				// Only the entry just appended has no Slot yet: never renumber an item that was already stored.
				Avatar.send("execute if entity " + item + " if data storage " + storage() + " items[-1] unless data storage " + storage()
					+ " items[-1].Slot run data modify storage " + storage() + " items[-1].Slot set value " + slot + "b");
				result = stack.copy();
			} else {
				int have = SLOTS[slot].getCount(), n = have + stack.getCount();
				Avatar.send(as + "if data storage " + storage() + " items[{Slot:" + slot + "b,id:\"" + id + "\"" + (have > 1 ? ",count:" + have : "")
					+ "}] run tag @s add mc2p_got");
				Avatar.send(got + "data modify storage " + at(slot) + ".count set value " + n);
				result = SLOTS[slot].copyWithCount(n);
			}
			Avatar.send(got + "kill @s");
			PENDING.put(it.getId(), new Pickup(it.getUUID(), slot, result, stack.getCount(), now, FROM_USER.contains(it.getId())));
		}
	}

	// ---- dropping and death ----

	/** Q: throws n of the held stack forward, the way a player tosses an item. */
	public static String drop(int n) {
		Mannequin m = Avatar.entity();
		ItemStack h = held();
		if (m == null || h.isEmpty()) {
			return "nothing in hand";
		}
		int count = Math.min(Math.max(1, n), h.getCount());
		float yaw = Motor.yaw() * Mth.DEG_TO_RAD, pitch = Motor.pitch() * Mth.DEG_TO_RAD;
		Vec3 dir = new Vec3(-Mth.sin(yaw) * Mth.cos(pitch), -Mth.sin(pitch), Mth.cos(yaw) * Mth.cos(pitch));
		Vec3 eye = m.getEyePosition();
		spawnFromSlot(selected, count, new Vec3(eye.x, eye.y - 0.3, eye.z), dir.scale(0.3).add(0, 0.1, 0), 40);
		adjust(selected, -count);
		return "dropped " + count + " " + name(h);
	}

	/** Summons an item entity carrying a copy of a stored slot (exact data), with the given count. */
	private static void spawnFromSlot(int slot, int count, Vec3 pos, Vec3 motion, int pickupDelay) {
		UUID id = UUID.randomUUID();
		int[] u = UUIDUtil.uuidToIntArray(id);
		DROPPED_BY_US.add(id);
		Avatar.send(String.format(Locale.ROOT,
			"summon item %.3f %.3f %.3f {UUID:[I;%d,%d,%d,%d],Item:{id:\"minecraft:stone\",count:1},PickupDelay:%ds,Motion:[%.3fd,%.3fd,%.3fd]}",
			pos.x, pos.y, pos.z, u[0], u[1], u[2], u[3], pickupDelay, motion.x, motion.y, motion.z));
		Avatar.send("data modify entity " + id + " Item set from storage " + at(slot));
		Avatar.send("data modify entity " + id + " Item.count set value " + count);
	}

	/**
	 * A mannequin drops nothing of its own when it dies, so the mod spills the inventory like a player's. Items with
	 * Curse of Vanishing (prevent_equipment_drop) are destroyed instead (Player.destroyVanishingCursedItems).
	 */
	private static void onDeath(Mannequin m) {
		if (deathHandled) {
			return;
		}
		deathHandled = true;
		Vec3 at = m.position().add(0, 0.5, 0);
		int n = 0;
		for (int i = 0; i < SIZE; i++) {
			if (!SLOTS[i].isEmpty() && !net.minecraft.world.item.enchantment.EnchantmentHelper.has(SLOTS[i],
					net.minecraft.world.item.enchantment.EnchantmentEffectComponents.PREVENT_EQUIPMENT_DROP)) {
				double a = i * 2.4;
				spawnFromSlot(i, SLOTS[i].getCount(), at, new Vec3(Math.cos(a) * 0.1, 0.2, Math.sin(a) * 0.1), 40);
				n++;
			}
		}
		Avatar.send("data remove storage " + storage() + " items");
		Arrays.fill(SLOTS, ItemStack.EMPTY);
		save();
		Xp.onDeath(at);
		Events.addUrgent("the mannequin died and dropped " + n + " stacks", null);
	}

	// ---- words ----

	static String name(ItemStack s) {
		return BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
	}

	public static JsonObject describe() {
		JsonObject o = new JsonObject();
		o.addProperty("selectedHotbarSlot", selected + 1);
		JsonArray arr = new JsonArray();
		String[] labels = {"feet", "legs", "chest", "head", "offhand"};
		for (int i = 0; i < SIZE; i++) {
			ItemStack s = SLOTS[i];
			if (s.isEmpty()) {
				continue;
			}
			String where = i < 9 ? "hotbar " + (i + 1) : i < 36 ? "slot " + (i + 1) : labels[i - 36];
			String extra = s.isDamageableItem() ? String.format(Locale.ROOT, " (%d/%d durability)", s.getMaxDamage() - s.getDamageValue(), s.getMaxDamage()) : "";
			String ench = s.getEnchantments().isEmpty() ? "" : " " + s.getEnchantments().entrySet().stream()
				.map(en -> en.getKey().unwrapKey().map(k -> k.identifier().getPath()).orElse("?") + " " + en.getIntValue()).toList();
			arr.add(where + ": " + s.getCount() + " " + name(s) + extra + ench);
		}
		o.add("items", arr);
		return o;
	}
}
