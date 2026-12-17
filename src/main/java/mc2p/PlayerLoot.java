package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.enchantment.Enchantments;
import org.jspecify.annotations.Nullable;

/**
 * Loot only a player's kill drops (the killed_by_player condition: blaze rods, wither skeleton skulls, a zombie's rare
 * iron), for the mannequin's kills. The server already dropped the rest; crediting your player instead would count the
 * kill toward your stats and advancements. So the mod rolls just those entries from the entity's loot table in the game
 * jar, with vanilla's chance, count and Looting rules, and drops what comes up where the mob died. Conditions it can't
 * judge on the client fail closed (nothing extra drops).
 */
final class PlayerLoot {
	private static final Map<String, Optional<JsonObject>> TABLES = new HashMap<>();
	private static final RandomSource RAND = RandomSource.create();

	private PlayerLoot() {}

	static void onKill(LivingEntity victim) {
		String type = BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).getPath();
		JsonObject table = TABLES.computeIfAbsent(type, t -> {
			try (var in = PlayerLoot.class.getClassLoader().getResourceAsStream("data/minecraft/loot_table/entities/" + t + ".json")) {
				return in == null ? Optional.empty() : Optional.of(JsonParser.parseString(new String(in.readAllBytes())).getAsJsonObject());
			} catch (Exception e) {
				return Optional.empty();
			}
		}).orElse(null);
		if (table == null || !table.has("pools")) {
			return;
		}
		var level = Minecraft.getInstance().level;
		int looting = Hands.enchantLevel(level, Enchantments.LOOTING, Inventory.held());
		for (JsonElement pe : table.getAsJsonArray("pools")) {
			JsonObject pool = pe.getAsJsonObject();
			boolean poolGated = gated(pool);
			if (poolGated && !pass(pool, victim, looting)) {
				continue;
			}
			int rolls = (int) Math.round(number(pool.get("rolls"), 1));
			for (int r = 0; r < rolls; r++) {
				// A pool gated as a whole: LootPool picks one of its entries whose own conditions pass, by weight (only
				// one of a zombie's iron ingot, carrot or potato drops; all three dropped before 2026-12-02). In a pool vanilla rolled already, only the
				// player-gated entries are the mod's.
				java.util.List<JsonObject> eligible = new java.util.ArrayList<>();
				int total = 0;
				for (JsonElement ee : pool.getAsJsonArray("entries")) {
					JsonObject entry = ee.getAsJsonObject();
					if (poolGated) {
						if (pass(entry, victim, looting)) {
							eligible.add(entry);
							total += weight(entry);
						}
					} else if (gated(entry) && pass(entry, victim, looting)) {
						drop(entry, victim, looting);
					}
				}
				if (total > 0) {
					int pick = RAND.nextInt(total);
					for (JsonObject entry : eligible) {
						pick -= weight(entry);
						if (pick < 0) {
							drop(entry, victim, looting);
							break;
						}
					}
				}
			}
		}
	}

	/** LootPoolSingletonContainer's weight (quality only counts with luck, which the mannequin hasn't). */
	private static int weight(JsonObject entry) {
		return entry.has("weight") ? Math.max(0, entry.get("weight").getAsInt()) : 1;
	}

	/** An item entry's drop, at the victim; empty and other entry types drop nothing here. */
	private static void drop(JsonObject entry, LivingEntity victim, int looting) {
		if (!entry.has("name") || !"minecraft:item".equals(entry.has("type") ? entry.get("type").getAsString() : "minecraft:item")) {
			return;
		}
		int count = count(entry, looting);
		if (count > 0) {
			Avatar.send(String.format(Locale.ROOT, "summon item %.2f %.2f %.2f {Item:{id:\"%s\",count:%d}}", victim.getX(), victim.getY() + 0.3,
				victim.getZ(), entry.get("name").getAsString(), count));
		}
	}

	/** A field that may hold one object or a list of them (the game's loot tables use both for "modifier"). */
	private static JsonArray list(JsonElement e) {
		if (e.isJsonArray()) {
			return e.getAsJsonArray();
		}
		JsonArray one = new JsonArray();
		one.add(e);
		return one;
	}

	private static JsonArray conditions(JsonObject o) {
		JsonArray out = new JsonArray();
		for (String key : new String[] {"condition", "conditions"}) {
			if (o.has(key)) {
				if (o.get(key).isJsonArray()) {
					o.getAsJsonArray(key).forEach(out::add);
				} else {
					out.add(o.get(key));
				}
			}
		}
		return out;
	}

	private static String type(JsonObject c) {
		return (c.has("type") ? c.get("type") : c.get("condition")).getAsString();
	}

	/** Whether killed_by_player is among this pool's or entry's conditions (also inside all_of). */
	private static boolean gated(JsonObject o) {
		for (JsonElement e : conditions(o)) {
			if (mentions(e.getAsJsonObject())) {
				return true;
			}
		}
		return false;
	}

	private static boolean mentions(JsonObject c) {
		String t = type(c);
		if (t.endsWith("killed_by_player")) {
			return true;
		}
		if (t.endsWith("all_of") && c.has("terms")) {
			for (JsonElement x : list(c.get("terms"))) {
				if (mentions(x.getAsJsonObject())) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean pass(JsonObject o, LivingEntity victim, int looting) {
		for (JsonElement e : conditions(o)) {
			if (!check(e.getAsJsonObject(), victim, looting)) {
				return false;
			}
		}
		return true;
	}

	private static boolean check(JsonObject c, LivingEntity victim, int looting) {
		String t = type(c).replace("minecraft:", "");
		switch (t) {
			case "killed_by_player" -> {
				return true;
			}
			case "all_of" -> {
				for (JsonElement x : list(c.get("terms"))) {
					if (!check(x.getAsJsonObject(), victim, looting)) {
						return false;
					}
				}
				return true;
			}
			case "random_chance" -> {
				return RAND.nextFloat() < number(c.get("chance"), 0);
			}
			case "random_chance_with_enchanted_bonus" -> {
				float chance = (float) number(c.get("unenchanted_chance"), 0);
				if (looting > 0 && c.has("enchanted_chance")) {
					JsonObject ec = c.getAsJsonObject("enchanted_chance");
					chance = (float) (number(ec.get("base"), 0) + number(ec.get("per_level_above_first"), 0) * (looting - 1));
				}
				return RAND.nextFloat() < chance;
			}
			case "entity_properties" -> {
				Criteria.Ctx ctx = new Criteria.Ctx(Minecraft.getInstance().level, Avatar.entity());
				return Criteria.entity(Criteria.obj(c, "predicate"), victim, ctx.about(victim));
			}
			default -> {
				return false; // something it can't judge here: nothing extra drops
			}
		}
	}

	/** set_count, then enchanted_count_increase (Looting adds 0..max per level). */
	private static int count(JsonObject entry, int looting) {
		double n = 1;
		for (String key : new String[] {"modifier", "functions"}) {
			if (!entry.has(key)) {
				continue;
			}
			for (JsonElement fe : list(entry.get(key))) { // one object or a list: reading a single object as a list crashes (2026-12-02)
				JsonObject f = fe.getAsJsonObject();
				String t = type(f.has("type") ? f : f).replace("minecraft:", "");
				if (f.has("function")) {
					t = f.get("function").getAsString().replace("minecraft:", "");
				}
				if (t.equals("set_count")) {
					n = number(f.get("count"), 1);
				} else if (t.equals("enchanted_count_increase") || t.equals("looting_enchant")) {
					for (int i = 0; i < looting; i++) {
						n += number(f.get("count"), 0);
					}
				}
			}
		}
		return (int) Math.max(0, Math.floor(n));
	}

	/** A number provider: a constant, or uniform/binomial/constant objects. */
	private static double number(@Nullable JsonElement e, double fallback) {
		if (e == null) {
			return fallback;
		}
		if (e.isJsonPrimitive()) {
			return e.getAsDouble();
		}
		JsonObject o = e.getAsJsonObject();
		String t = o.has("type") ? o.get("type").getAsString().replace("minecraft:", "") : "uniform";
		return switch (t) {
			case "uniform" -> {
				double min = number(o.get("min"), 0), max = number(o.get("max"), 0);
				yield min + RAND.nextDouble() * (max - min + (Math.floor(max) == max && Math.floor(min) == min ? 1 : 0));
			}
			case "constant" -> number(o.get("value"), fallback);
			case "binomial" -> {
				int n = (int) number(o.get("n"), 0), k = 0;
				double p = number(o.get("p"), 0);
				for (int i = 0; i < n; i++) {
					if (RAND.nextDouble() < p) {
						k++;
					}
				}
				yield k;
			}
			default -> fallback;
		};
	}

	@SuppressWarnings("unused")
	private static Identifier id(String s) {
		return Identifier.parse(s);
	}
}
