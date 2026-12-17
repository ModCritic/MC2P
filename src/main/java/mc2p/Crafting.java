package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Crafting from vanilla's own recipe and item-tag files, which ship inside the game jar under
 * data/minecraft (2,107 recipe files in 26.4). Shaped and shapeless crafting only; ingredients match
 * by item, ignoring extra data. Anything bigger than 2x2 needs a crafting table within reach and in view.
 */
public final class Crafting {
	private record Recipe(String file, List<Set<String>> ingredients, String result, int count, boolean needsTable) {}

	private static Map<String, List<Recipe>> byResult;
	/** Smithing table recipes: a transform (result set) or a trim (pattern set). */
	private record Smithing(String id, Set<String> template, Set<String> base, Set<String> addition, @org.jspecify.annotations.Nullable String result,
		int count, @org.jspecify.annotations.Nullable String pattern) {}
	private static final List<Smithing> SMITHING = new ArrayList<>();
	private static final Map<String, Set<String>> TAGS = new HashMap<>();

	private Crafting() {}

	private static synchronized void load() throws Exception {
		if (byResult != null) {
			return;
		}
		Map<String, List<Recipe>> loaded = new HashMap<>();
		URI uri = Crafting.class.getClassLoader().getResource("data/minecraft/recipe/stick.json").toURI();
		FileSystem fs = null;
		if ("jar".equals(uri.getScheme())) {
			try {
				fs = FileSystems.getFileSystem(uri); // the loader may already have the game jar open
			} catch (java.nio.file.FileSystemNotFoundException e) {
				fs = FileSystems.newFileSystem(uri, Map.of());
			}
		}
		Path dir = fs != null ? fs.getPath("/data/minecraft/recipe") : Path.of(uri).getParent();
		try (Stream<Path> files = Files.list(dir)) {
			for (Path f : (Iterable<Path>) files::iterator) {
				if (!Files.isRegularFile(f) || !f.getFileName().toString().endsWith(".json")) {
					continue; // the game jar keeps brewing recipes in a recipe/brewing/ folder
				}
				try {
					read(f, loaded);
				} catch (Exception e) {
					// One odd recipe file shouldn't take crafting down with it; skip it.
					Mc2pClient.LOG.warn("skipping recipe {}: {}", f.getFileName(), e.toString());
				}
			}
		}
		byResult = loaded; // only once everything loaded, so a failure can be retried
	}

	private static void read(Path f, Map<String, List<Recipe>> loaded) throws Exception {
		JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
		String type = o.has("type") ? o.get("type").getAsString() : "";
		if (type.equals("minecraft:smithing_transform") || type.equals("minecraft:smithing_trim")) {
			String rid = "minecraft:" + f.getFileName().toString().replace(".json", "");
			boolean trim = type.endsWith("trim");
			JsonObject res = trim ? null : o.getAsJsonObject("result");
			SMITHING.add(new Smithing(rid, resolve(o.get("template")), resolve(o.get("base")), resolve(o.get("addition")),
				res != null ? res.get("id").getAsString() : null, res != null && res.has("count") ? res.get("count").getAsInt() : 1,
				trim ? o.get("pattern").getAsString() : null));
			return;
		}
		// map_cloning and map_extending have "result": {} (the game works the result out itself).
		if (!o.has("result") || !o.get("result").isJsonObject() || !o.getAsJsonObject("result").has("id")) {
			return;
		}
		JsonObject res = o.getAsJsonObject("result");
		String id = res.get("id").getAsString();
		int count = res.has("count") ? res.get("count").getAsInt() : 1;
		List<Set<String>> ing = new ArrayList<>();
		boolean table;
		if (type.equals("minecraft:crafting_shaped")) {
			JsonArray pattern = o.getAsJsonArray("pattern");
			JsonObject key = o.getAsJsonObject("key");
			int width = 0;
			for (JsonElement row : pattern) {
				String r = row.getAsString();
				width = Math.max(width, r.length());
				for (char ch : r.toCharArray()) {
					if (ch != ' ') {
						ing.add(resolve(key.get(String.valueOf(ch))));
					}
				}
			}
			table = pattern.size() > 2 || width > 2;
		} else if (type.equals("minecraft:crafting_shapeless")) {
			for (JsonElement e : o.getAsJsonArray("ingredients")) {
				ing.add(resolve(e));
			}
			table = ing.size() > 4;
		} else {
			return;
		}
		loaded.computeIfAbsent(id, k -> new ArrayList<>()).add(new Recipe(f.getFileName().toString(), ing, id, count, table));
	}

	/** An ingredient: "minecraft:stick", "#minecraft:planks", or a list of those. */
	private static Set<String> resolve(JsonElement e) throws Exception {
		Set<String> out = new HashSet<>();
		if (e.isJsonArray()) {
			for (JsonElement x : e.getAsJsonArray()) {
				out.addAll(resolve(x));
			}
		} else {
			String s = e.isJsonObject() ? e.getAsJsonObject().get(e.getAsJsonObject().has("item") ? "item" : "tag").getAsString() : e.getAsString();
			out.addAll(s.startsWith("#") ? tag(s.substring(1)) : Set.of(s));
		}
		return out;
	}

	private static Set<String> tag(String id) throws Exception {
		Set<String> cached = TAGS.get(id);
		if (cached != null) {
			return cached;
		}
		Identifier rl = Identifier.parse(id);
		Set<String> out = new HashSet<>();
		try (InputStream in = Crafting.class.getClassLoader().getResourceAsStream("data/" + rl.getNamespace() + "/tags/item/" + rl.getPath() + ".json")) {
			if (in != null) {
				for (JsonElement v : JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("values")) {
					String s = v.isJsonObject() ? v.getAsJsonObject().get("id").getAsString() : v.getAsString();
					out.addAll(s.startsWith("#") ? tag(s.substring(1)) : Set.of(s));
				}
			}
		}
		TAGS.put(id, out);
		return out;
	}

	/** Crafts `times` batches of an item from what the inventory holds. Client thread. */
	public static String craft(String item, int times) throws Exception {
		load();
		String id = item.contains(":") ? item : "minecraft:" + item;
		if (id.equals("minecraft:decorated_pot")) {
			return pot();
		}
		List<Recipe> recipes = byResult.get(id);
		if (recipes == null) {
			return "no crafting recipe makes " + item;
		}
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		boolean tableNear = m != null && tableInReach(m, level);
		String why = "missing ingredients";
		int made = 0, items = 0;
		for (int t = 0; t < Math.max(1, times); t++) {
			Recipe ok = null;
			int[] plan = null;
			for (Recipe r : recipes) {
				if (r.needsTable() && !tableNear) {
					why = "needs a crafting table within reach and in view";
					continue;
				}
				plan = assign(r);
				if (plan != null) {
					ok = r;
					break;
				}
			}
			if (ok == null) {
				break;
			}
			List<ItemStack> used = new ArrayList<>();
			for (int slot : plan) {
				used.add(Inventory.get(slot).copyWithCount(1));
				Inventory.adjust(slot, -1);
			}
			Advancements.recipeCrafted("minecraft:" + ok.file().replace(".json", ""), used);
			var stack = new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.parse(ok.result())), ok.count());
			if (!Inventory.addNew(stack, "{id:\"" + ok.result() + "\",count:" + ok.count() + "}")) {
				return "made " + items + " " + item + "; no room for more";
			}
			made++;
			items += ok.count(); // per recipe: stick.json makes 4, stick_from_bamboo_item.json makes 1
		}
		return made > 0 ? "crafted " + items + " " + item : "can't craft " + item + ": " + why;
	}

	/** Which inventory slot supplies each ingredient, or null when something is missing. */
	private static int[] assign(Recipe r) {
		int[] left = new int[Inventory.SIZE];
		for (int i = 0; i < 36; i++) {
			left[i] = Inventory.get(i).getCount();
		}
		int[] plan = new int[r.ingredients().size()];
		for (int k = 0; k < plan.length; k++) {
			plan[k] = -1;
			for (int i = 0; i < 36; i++) {
				if (left[i] > 0 && r.ingredients().get(k).contains(BuiltInRegistries.ITEM.getKey(Inventory.get(i).getItem()).toString())) {
					left[i]--;
					plan[k] = i;
					break;
				}
			}
			if (plan[k] < 0) {
				return null;
			}
		}
		return plan;
	}

	/**
	 * DecoratedPotRecipe: four bricks or sherds in a diamond make a pot showing them (back, left, right, front). Sherds go
	 * on first, then bricks for the sides left over.
	 */
	private static String pot() throws Exception {
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		if (m == null || !tableInReach(m, level)) {
			return "can't craft decorated_pot: needs a crafting table within reach and in view";
		}
		Set<String> sherds = tag("minecraft:decorated_pot_sherds");
		List<Integer> slots = new ArrayList<>();
		int[] left = new int[36];
		for (int i = 0; i < 36; i++) {
			left[i] = Inventory.get(i).getCount();
		}
		for (boolean wantSherd : new boolean[] {true, false}) {
			for (int i = 0; i < 36 && slots.size() < 4; i++) {
				String id = BuiltInRegistries.ITEM.getKey(Inventory.get(i).getItem()).toString();
				boolean ok = wantSherd ? sherds.contains(id) : id.equals("minecraft:brick");
				while (ok && left[i] > 0 && slots.size() < 4) {
					left[i]--;
					slots.add(i);
				}
			}
		}
		if (slots.size() < 4) {
			return "can't craft decorated_pot: needs 4 bricks or pottery sherds";
		}
		List<ItemStack> used = new ArrayList<>();
		for (int s : slots) {
			used.add(Inventory.get(s).copyWithCount(1));
		}
		for (int s : slots) {
			Inventory.adjust(s, -1);
		}
		ItemStack pot = new ItemStack(net.minecraft.world.item.Items.DECORATED_POT);
		pot.set(net.minecraft.core.component.DataComponents.POT_DECORATIONS, new net.minecraft.world.level.block.entity.PotDecorations(
			side(used.get(0)), side(used.get(1)), side(used.get(2)), side(used.get(3))));
		if (!Inventory.addNew(pot, Inventory.snbt(pot))) {
			return "no room for the decorated pot";
		}
		Advancements.recipeCrafted("minecraft:decorated_pot", used);
		return "crafted a decorated pot showing " + String.join(", ", used.stream().map(Inventory::name).toList());
	}

	private static java.util.Optional<net.minecraft.world.item.ItemStackTemplate> side(ItemStack s) {
		return java.util.Optional.of(new net.minecraft.world.item.ItemStackTemplate(s.getItem()));
	}

	/**
	 * At a smithing table in reach: the item in `slot` as the base, with a template and an addition from the inventory
	 * (the named ones if given). A transform (diamond to netherite) keeps the base's enchantments and wear
	 * (ItemStack.transmuteCopy); a trim sets the trim component from the addition's trim material (SmithingTrimRecipe).
	 */
	public static String smith(int slot, @org.jspecify.annotations.Nullable String templateName, @org.jspecify.annotations.Nullable String additionName) throws Exception {
		load();
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		if (m == null || !blockInReach(m, level, Blocks.SMITHING_TABLE)) {
			return "needs a smithing table within reach and in view";
		}
		ItemStack base = Inventory.get(slot);
		if (base.isEmpty()) {
			return "nothing in slot " + (slot + 1);
		}
		String baseId = BuiltInRegistries.ITEM.getKey(base.getItem()).toString();
		for (Smithing r : SMITHING) {
			if (!r.base().contains(baseId)) {
				continue;
			}
			int t = find(r.template(), templateName, slot), a = find(r.addition(), additionName, slot);
			if (t < 0 || a < 0) {
				continue;
			}
			ItemStack template = Inventory.get(t).copyWithCount(1), addition = Inventory.get(a).copyWithCount(1);
			ItemStack out;
			if (r.pattern() != null) {
				var pattern = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.TRIM_PATTERN)
					.get(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.TRIM_PATTERN, Identifier.parse(r.pattern())));
				if (pattern.isEmpty()) {
					continue;
				}
				out = net.minecraft.world.item.crafting.SmithingTrimRecipe.applyTrim(base, addition, pattern.get());
				if (out.isEmpty()) {
					continue; // already that trim, or not a trim material
				}
			} else {
				out = base.transmuteCopy(BuiltInRegistries.ITEM.getValue(Identifier.parse(r.result())), r.count());
			}
			Inventory.adjust(t, -1);
			Inventory.adjust(a, -1);
			Inventory.adjust(slot, -1);
			if (!Inventory.addNew(out, Inventory.snbt(out))) {
				return "no room for the result";
			}
			Advancements.recipeCrafted(r.id(), List.of(template, base.copyWithCount(1), addition));
			Avatar.send(String.format(java.util.Locale.ROOT, "playsound minecraft:block.smithing_table.use block @a %.1f %.1f %.1f", m.getX(), m.getY(), m.getZ()));
			return "smithed " + Inventory.name(out) + (r.pattern() != null ? " with the " + r.pattern().replace("minecraft:", "") + " trim in " + Inventory.name(addition) : "");
		}
		return "nothing to smith: no template and addition in the inventory that fit " + Inventory.name(base);
	}

	/** An inventory slot whose item is in the set (and named so, if a name is given), not the base's own slot. */
	private static int find(Set<String> ids, @org.jspecify.annotations.Nullable String name, int notSlot) {
		for (int i = 0; i < 36; i++) {
			if (i == notSlot || Inventory.get(i).isEmpty()) {
				continue;
			}
			String id = BuiltInRegistries.ITEM.getKey(Inventory.get(i).getItem()).toString();
			if (ids.contains(id) && (name == null || id.equals(name.contains(":") ? name : "minecraft:" + name))) {
				return i;
			}
		}
		return -1;
	}

	private static boolean tableInReach(Mannequin m, ClientLevel level) {
		return blockInReach(m, level, Blocks.CRAFTING_TABLE);
	}

	private static boolean blockInReach(Mannequin m, ClientLevel level, net.minecraft.world.level.block.Block block) {
		Vec3 eye = m.getEyePosition();
		BlockPos c = BlockPos.containing(eye);
		for (BlockPos p : BlockPos.betweenClosed(c.offset(-5, -5, -5), c.offset(5, 5, 5))) {
			if (level.getBlockState(p).is(block) && eye.distanceTo(Vec3.atCenterOf(p)) <= Hands.BLOCK_REACH + 0.5) {
				BlockHitResult hit = level.clip(new ClipContext(eye, Vec3.atCenterOf(p), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, m));
				if (hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(p)) {
					return true;
				}
			}
		}
		return false;
	}
}
