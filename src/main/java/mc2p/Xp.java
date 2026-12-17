package mc2p;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Experience for the mannequin. Vanilla gives XP only to players: orbs
 * follow and get picked up by the nearest player (ExperienceOrb.followNearbyPlayer, playerTouch), kills drop orbs only
 * for a player's kill, a furnace pays out only to a player taking the output. The mod copies each rule for the mannequin:
 * it pulls an orb toward the mannequin when the mannequin is the nearest one it could follow, collects it on touch (with
 * Mending first), drops vanilla's kill XP for its kills, and keeps level and progress on vanilla's curve
 * (Player.getXpNeededForNextLevel) in the inventory's command storage. The enchanting table copies EnchantmentMenu,
 * calling vanilla's own EnchantmentHelper with a seed of the mannequin's own.
 */
final class Xp {
	static int level, points;
	private static int seed = new java.util.Random().nextInt();
	private static int touchDelay;
	private static final RandomSource RAND = RandomSource.create();
	/** The enchanting table last used: where, and the three offers it showed (cost 0 = none). */
	private static @Nullable BlockPos table;
	private static final int[] costs = new int[3];

	private Xp() {}

	static int needed(int lvl) {
		return lvl >= 30 ? 112 + (lvl - 30) * 9 : lvl >= 15 ? 37 + (lvl - 15) * 5 : 7 + lvl * 2;
	}

	static String describe() {
		return "level " + level + " (" + points + "/" + needed(level) + " to the next)";
	}

	/** Inventory.resync: the stored level, progress and enchanting seed. */
	static void load(CompoundTag root) {
		level = root.getIntOr("xp_level", 0);
		points = root.getIntOr("xp_points", 0);
		seed = root.getIntOr("xp_seed", seed);
	}

	private static void save() {
		String s = Inventory.storage();
		Avatar.send("data modify storage " + s + " xp_level set value " + level);
		Avatar.send("data modify storage " + s + " xp_points set value " + points);
		Avatar.send("data modify storage " + s + " xp_seed set value " + seed);
	}

	/** Player.giveExperiencePoints: progress fills toward the next level, levels carry over. */
	static void add(int amount) {
		points += amount;
		while (points >= needed(level)) {
			points -= needed(level);
			level++;
			Mannequin m = Avatar.entity();
			if (m != null && level % 5 == 0) {
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.player.levelup player @a %.2f %.2f %.2f 0.75 1", m.getX(), m.getY(), m.getZ()));
			}
		}
		save();
	}

	// ---- orbs ----

	static void tick(Mannequin m, ClientLevel level) {
		if (touchDelay > 0) {
			touchDelay--;
		}
		Vec3 target = m.position().add(0, m.getEyeHeight() / 2.0, 0);
		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(8), x -> x instanceof ExperienceOrb && x.isAlive())) {
			ExperienceOrb orb = (ExperienceOrb) e;
			// The orb goes for the nearest player within 8 blocks; the mannequin counts as one when it's nearer than any.
			var p = level.getNearestPlayer(orb, 8.0);
			if (p != null && !p.isSpectator() && p.distanceToSqr(orb) <= m.distanceToSqr(orb) || anotherAgentNearer(m, orb)) {
				continue;
			}
			if (orb.getBoundingBox().intersects(m.getBoundingBox()) && touchDelay == 0) {
				touchDelay = 2; // Player.takeXpDelay
				Avatar.send("kill " + orb.getUUID());
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.experience_orb.pickup player @a %.2f %.2f %.2f 0.1 %.2f", m.getX(), m.getY(), m.getZ(),
					0.5F * ((RAND.nextFloat() - RAND.nextFloat()) * 0.7F + 1.8F)));
				int left = mend(orb.getValue());
				if (left > 0) {
					add(left);
				}
				continue;
			}
			// ExperienceOrb.tick: pulled harder the nearer it is, (1 - d/8)^2 * 0.1 a tick toward the middle of the body.
			if (level.getGameTime() % 4 == 0) {
				Vec3 d = target.subtract(orb.position());
				double power = 1.0 - d.length() / 8.0;
				if (power > 0) {
					Vec3 v = orb.getDeltaMovement().add(d.normalize().scale(power * power * 0.1 * 4));
					Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", orb.getUUID(), v.x, v.y, v.z));
				}
			}
		}
	}

	/**
	 * Another agent's mannequin counts as a player too: the nearest one gets the orb. Each agent used to pull every orb
	 * toward its own mannequin, and one standing nearby took an orb dropped at another's feet (2026-12-16).
	 */
	private static boolean anotherAgentNearer(Mannequin m, ExperienceOrb orb) {
		double mine = m.distanceToSqr(orb);
		for (var agent : mc2p.hub.Hub.agents()) {
			Entity other = agent.entity();
			if (other != null && other != m && other.isAlive() && other.distanceToSqr(orb) < Math.min(mine, 64)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * ExperienceOrb.repairPlayerItems: Mending on something worn or held that's damaged takes the XP first, 2 durability
	 * a point. Returns what's left for the bar.
	 */
	private static int mend(int amount) {
		ClientLevel level = Minecraft.getInstance().level;
		int[] slots = {Inventory.selected(), Inventory.OFFHAND, 36, 37, 38, 39};
		List<Integer> mendable = new ArrayList<>();
		for (int s : slots) {
			ItemStack it = Inventory.get(s);
			if (!it.isEmpty() && it.isDamaged() && Hands.enchantLevel(level, Enchantments.MENDING, it) > 0) {
				mendable.add(s);
			}
		}
		if (mendable.isEmpty()) {
			return amount;
		}
		int s = mendable.get(RAND.nextInt(mendable.size()));
		ItemStack it = Inventory.get(s);
		int repair = Math.min(amount * 2, it.getDamageValue());
		Inventory.setDamage(s, it.getDamageValue() - repair);
		return amount - (repair + 1) / 2;
	}

	/** Body: a mob the mannequin killed drops what it would for a player (Mob.getBaseExperienceReward; babies none). */
	static void onKill(LivingEntity victim) {
		if (!(victim instanceof Mob mob) || mob.isBaby()) {
			return;
		}
		int xp;
		if (victim instanceof Animal) {
			xp = 1 + RAND.nextInt(3); // Animal.getBaseExperienceReward
		} else {
			xp = ((mc2p.mixin.MobAccessor) mob).mc2p$xpReward();
			if (xp > 0) {
				for (EquipmentSlot slot : EquipmentSlot.VALUES) {
					if (slot.canIncreaseExperience() && !mob.getItemBySlot(slot).isEmpty()) {
						xp += 1 + RAND.nextInt(3); // gear it would drop adds a little (approximated: any gear)
					}
				}
			}
		}
		if (xp > 0) {
			orb(victim.position(), xp);
		}
	}

	static void orb(Vec3 at, int value) {
		Avatar.send(String.format(Locale.ROOT, "summon experience_orb %.2f %.2f %.2f {Value:%d}", at.x, at.y + 0.3, at.z, value));
	}

	/** Death: a player drops level x 7 XP (at most 100) and loses the rest (Player.getBaseExperienceReward). */
	static void onDeath(Vec3 at) {
		int drop = Math.min(level * 7, 100);
		if (drop > 0) {
			orb(at, drop);
		}
		level = points = 0;
		save();
	}

	private static final Map<String, Float> RECIPE_XP = new HashMap<>();

	/**
	 * Inventory.take from a furnace's output: the XP its recipes owe (AbstractFurnaceBlockEntity.getRecipesToAwardAndPopExperience:
	 * each recipe's "experience" times how many, the fraction a chance at one more), dropped at the mannequin.
	 */
	static void furnaceOutput(BlockPos p) {
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		Feedback.expect("commands.data.block.query", 2000).thenAccept(r -> Minecraft.getInstance().execute(() -> {
			try {
				Object[] args = ((TranslatableContents) BlockUses.first(r).getContents()).getArgs();
				CompoundTag used = TagParser.parseCompoundFully(((Component) args[args.length - 1]).getString());
				float total = 0;
				for (String recipe : used.keySet()) {
					total += recipeXp(recipe) * used.getIntOr(recipe, 0);
				}
				int whole = (int) Math.floor(total);
				if (RAND.nextFloat() < total - whole) {
					whole++;
				}
				Avatar.send("data modify block " + xyz + " RecipesUsed set value {}");
				Mannequin m = Avatar.entity();
				if (whole > 0 && m != null) {
					orb(m.position(), whole);
				}
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p: couldn't read a furnace's recipes", e);
			}
		}));
		Avatar.send("data get block " + xyz + " RecipesUsed");
	}

	private static float recipeXp(String id) {
		return RECIPE_XP.computeIfAbsent(id, k -> {
			try (var in = Xp.class.getClassLoader().getResourceAsStream("data/minecraft/recipe/" + k.substring(k.indexOf(':') + 1) + ".json")) {
				JsonObject o = JsonParser.parseString(new String(in.readAllBytes())).getAsJsonObject();
				return o.has("experience") ? o.get("experience").getAsFloat() : 0f;
			} catch (Exception e) {
				return 0f;
			}
		});
	}

	// ---- the enchanting table (EnchantmentMenu) ----

	private static int bookshelves(ClientLevel level, BlockPos p) {
		int n = 0;
		for (BlockPos offset : EnchantingTableBlock.BOOKSHELF_OFFSETS) {
			if (EnchantingTableBlock.isValidBookShelf(level, p, offset)) {
				n++;
			}
		}
		return n;
	}

	/** EnchantmentMenu.getEnchantmentList, on the menu's one random, reseeded per option. */
	private static List<EnchantmentInstance> list(ClientLevel level, RandomSource r, ItemStack stack, int slot, int cost) {
		r.setSeed(seed + slot);
		Optional<HolderSet.Named<Enchantment>> tag = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(EnchantmentTags.IN_ENCHANTING_TABLE);
		if (tag.isEmpty()) {
			return List.of();
		}
		List<EnchantmentInstance> out = new ArrayList<>(EnchantmentHelper.selectEnchantment(r, stack, cost, tag.get().stream()));
		if (stack.is(Items.BOOK) && out.size() > 1) {
			out.remove(r.nextInt(out.size()));
		}
		return out;
	}

	/** Using an enchanting table: the three offers for the item in hand, each with one enchantment shown, as the screen does. */
	static String openTable(ClientLevel level, BlockPos p) {
		table = p.immutable();
		ItemStack held = Inventory.held();
		if (held.isEmpty() || !held.isEnchantable()) {
			java.util.Arrays.fill(costs, 0);
			return "enchanting table: hold the item to enchant (a tool, weapon, armor or book) and use the table again";
		}
		int shelves = bookshelves(level, p);
		RandomSource r = RandomSource.create(seed);
		StringBuilder sb = new StringBuilder("enchanting table (" + shelves + " bookshelves), for " + Inventory.name(held) + ":");
		for (int i = 0; i < 3; i++) {
			costs[i] = EnchantmentHelper.getEnchantmentCost(r, i, shelves, held);
			if (costs[i] < i + 1) {
				costs[i] = 0;
			}
		}
		for (int i = 0; i < 3; i++) {
			if (costs[i] <= 0) {
				sb.append(" ").append(i + 1).append(") nothing;");
				continue;
			}
			List<EnchantmentInstance> l = list(level, r, held, i, costs[i]);
			String clue = "?";
			if (!l.isEmpty()) {
				EnchantmentInstance shown = l.get(r.nextInt(l.size())); // EnchantmentMenu.slotsChanged: the clue
				clue = Enchantment.getFullname(shown.enchantment(), shown.level()).getString();
			}
			sb.append(String.format(Locale.ROOT, " %d) %s . . . ? for %d lapis, needs level %d;", i + 1, clue, i + 1, costs[i]));
		}
		sb.append(" you're ").append(describe()).append(" with ").append(Inventory.count(Items.LAPIS_LAZULI)).append(" lapis. mc2p_inventory enchant {slot: 1-3} picks one.");
		return sb.toString();
	}

	/** EnchantmentMenu.clickMenuButton: the option's enchantments onto the held item, costing the option's number (1-3) in lapis and levels. */
	static String enchant(int option) {
		ClientLevel level = Minecraft.getInstance().level;
		Mannequin m = Avatar.entity();
		if (table == null || m == null || level == null || !level.getBlockState(table).is(net.minecraft.world.level.block.Blocks.ENCHANTING_TABLE)
			|| m.getEyePosition().distanceTo(Vec3.atCenterOf(table)) > Hands.BLOCK_REACH + 0.5) {
			return "no enchanting table open; [use] one first";
		}
		int i = option - 1;
		if (i < 0 || i > 2 || costs[i] <= 0) {
			return "there's no option " + option;
		}
		ItemStack held = Inventory.held();
		if (Inventory.count(Items.LAPIS_LAZULI) < option) {
			return "needs " + option + " lapis lazuli";
		}
		if (Xp.level < costs[i] || Xp.level < option) {
			return "needs level " + costs[i] + " (you're level " + Xp.level + ")";
		}
		List<EnchantmentInstance> l = list(level, RandomSource.create(), held, i, costs[i]);
		if (l.isEmpty()) {
			return "nothing to enchant with";
		}
		ItemStack result = held.is(Items.BOOK) ? held.transmuteCopy(Items.ENCHANTED_BOOK, 1) : held.copyWithCount(1);
		for (EnchantmentInstance e : l) {
			result.enchant(e.enchantment(), e.level());
		}
		if (held.getCount() == 1) {
			Inventory.replaceHeld(result);
		} else {
			Inventory.adjust(Inventory.selected(), -1);
			Inventory.addNew(result, Inventory.snbt(result));
		}
		Inventory.takeItems(Items.LAPIS_LAZULI, option);
		Xp.level = Math.max(0, Xp.level - option); // Player.onEnchantmentPerformed: vanilla's button id + 1 levels, not the shown cost
		Xp.points = 0;
		seed = RAND.nextInt();
		save();
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:block.enchantment_table.use block @a %.1f %.1f %.1f 1 %.2f", table.getX() + 0.5, table.getY() + 0.5,
			table.getZ() + 0.5, RAND.nextFloat() * 0.1F + 0.9F));
		Advancements.enchanted(result, option);
		java.util.Arrays.fill(costs, 0);
		StringBuilder got = new StringBuilder();
		for (EnchantmentInstance e : l) {
			got.append(got.isEmpty() ? "" : ", ").append(Enchantment.getFullname(e.enchantment(), e.level()).getString());
		}
		return "enchanted " + Inventory.name(result) + ": " + got + "; now " + describe();
	}
}
