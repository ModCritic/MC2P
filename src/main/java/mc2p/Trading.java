package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.jspecify.annotations.Nullable;

/**
 * Trading with villagers, where vanilla's own trade data decides.
 *
 * A villager only rolls its offers when a player opens its trade screen or it works at its job site; no command does
 * it. So when one has none, the mod rolls them the way AbstractVillager.addOffersFromTradeSet does, from the trade data
 * in the game jar: the level's trade set gives how many and which tag, the trades are drawn from that tag at random
 * without repeats (skipping any that come out empty), and each trade's item modifiers run on the server with the villager
 * as the loot context (`execute as <villager> run item modify`, on a spare slot of the mannequin). An enchanted book's
 * extra emerald cost copies EnchantRandomlyFunction: 2 + random(5 + 10 x level) + 3 x level, doubled for the
 * #double_trade_price enchantments. The odds match vanilla's; the draws are the mod's own (since 2026-12-01).
 *
 * A trade pays and receives through the stored inventory, wears the offer, and gives the villager its XP and, at the
 * threshold, its next level with that level's offers rolled the same way (Villager.rewardTradeXp, increaseMerchantCareer).
 */
final class Trading {
	private static final RandomSource RAND = RandomSource.create();
	private static @Nullable UUID villager;
	private static List<MerchantOffer> offers = new ArrayList<>();
	private static int xp, level;
	private static boolean rolling;

	private Trading() {}

	/** [use] on a villager or wandering trader: read its offers, rolling them first if it has none. */
	static String open(Mannequin m, AbstractVillager v) {
		if (v.isBaby()) {
			return "a baby villager doesn't trade";
		}
		if (v instanceof Villager vil) {
			String prof = vil.getVillagerData().profession().unwrapKey().map(k -> k.identifier().getPath()).orElse("none");
			if (prof.equals("none") || prof.equals("nitwit")) {
				return "this villager has nothing to trade (" + (prof.equals("none") ? "no job yet" : "a nitwit") + ")";
			}
		}
		villager = v.getUUID();
		read(v, true);
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.villager.trade neutral @a %.1f %.1f %.1f", v.getX(), v.getY(), v.getZ()));
		return "asked " + Body.who(v) + " for its trades (they arrive in a moment)";
	}

	/** `data get entity <villager>`: its offers, XP and level. With none and allowed to, rolls them. */
	private static void read(AbstractVillager v, boolean rollIfNone) {
		Feedback.expectAlways(Set.of("commands.data.entity.query", "argument.entity.notfound.entity"), 5000).whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
			if (r == null || !(BlockUses.first(r).getContents() instanceof TranslatableContents tc) || !tc.getKey().equals("commands.data.entity.query")) {
				Events.add("the villager didn't answer (out of reach?)", null);
				return;
			}
			try {
				CompoundTag tag = TagParser.parseCompoundFully(((Component) tc.getArgs()[tc.getArgs().length - 1]).getString());
				var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
				offers = new ArrayList<>(tag.getCompound("Offers").map(o -> MerchantOffers.CODEC.parse(ops, o).result().orElse(new MerchantOffers()))
					.orElse(new MerchantOffers()));
				xp = tag.getIntOr("Xp", 0);
				level = v instanceof Villager vil ? vil.getVillagerData().level() : 1;
				if (offers.isEmpty() && rollIfNone && v instanceof Villager vil) {
					roll(vil, level, () -> Events.add(describe(v), null));
				} else {
					Events.add(describe(v), null);
				}
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p trading: couldn't read the villager", e);
				Events.add("couldn't read the villager's trades", null);
			}
		}));
		Avatar.send("data get entity " + v.getUUID());
	}

	private static String describe(AbstractVillager v) {
		if (offers.isEmpty()) {
			return Body.who(v) + " has no trades";
		}
		StringBuilder sb = new StringBuilder(Body.who(v) + "'s trades (mc2p_inventory trade {slot}):");
		for (int i = 0; i < offers.size(); i++) {
			MerchantOffer o = offers.get(i);
			sb.append(String.format(Locale.ROOT, " %d) %s%s -> %s%s;", i + 1, stack(o.getCostA()), o.getCostB().isEmpty() ? "" : " + " + stack(o.getCostB()),
				stack(o.getResult()), o.isOutOfStock() ? " (out of stock)" : String.format(Locale.ROOT, " (%d/%d used)", o.getUses(), o.getMaxUses())));
		}
		return sb.toString();
	}

	private static String stack(ItemStack s) {
		ItemEnchantments e = s.getOrDefault(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
		String ench = e.isEmpty() ? "" : " " + e.entrySet().stream().map(en -> en.getKey().unwrapKey().map(k -> k.identifier().getPath()).orElse("?") + " " + en.getIntValue()).toList();
		return s.getCount() + " " + Inventory.name(s) + ench;
	}

	// ---- rolling a level's offers ----

	/** AbstractVillager.addOffersFromTradeSet for this profession and level; offers are appended, then written. */
	private static void roll(Villager v, int lvl, Runnable done) {
		if (rolling) {
			return;
		}
		String prof = v.getVillagerData().profession().unwrapKey().map(k -> k.identifier().getPath()).orElse("none");
		JsonObject set = json("data/minecraft/trade_set/" + prof + "/level_" + lvl + ".json");
		if (set == null) {
			done.run();
			return;
		}
		List<String> pool = new ArrayList<>(tag(set.get("trades").getAsString().replace("#", "")));
		int amount = intOf(set.get("amount"), 2);
		rolling = true;
		List<MerchantOffer> made = new ArrayList<>();
		next(v, pool, amount, made, () -> {
			rolling = false;
			offers.addAll(made);
			write(v);
			done.run();
		});
	}

	/** addOffersFromItemListingsWithoutDuplicates: one random trade at a time, skipping any that come out empty. */
	private static void next(Villager v, List<String> pool, int left, List<MerchantOffer> made, Runnable done) {
		if (left <= 0 || pool.isEmpty()) {
			done.run();
			return;
		}
		String id = pool.remove(RAND.nextInt(pool.size()));
		JsonObject trade = json("data/" + Identifier.parse(id).getNamespace() + "/villager_trade/" + Identifier.parse(id).getPath() + ".json");
		if (trade == null) {
			next(v, pool, left, made, done);
			return;
		}
		build(v, trade, offer -> {
			if (offer != null) {
				made.add(offer);
				next(v, pool, left - 1, made, done);
			} else {
				next(v, pool, left, made, done);
			}
		});
	}

	/** VillagerTrade.getOffer, with the item modifiers run on the server as the villager. */
	private static void build(Villager v, JsonObject t, Consumer<@Nullable MerchantOffer> out) {
		Mannequin m = Avatar.entity();
		JsonObject gives = t.getAsJsonObject("gives");
		JsonArray mods = new JsonArray();
		if (gives.has("components")) {
			JsonObject sc = new JsonObject();
			sc.addProperty("function", "minecraft:set_components");
			sc.add("components", gives.get("components"));
			mods.add(sc);
		}
		if (t.has("given_item_modifier")) {
			JsonElement g = t.get("given_item_modifier");
			if (g.isJsonArray()) {
				g.getAsJsonArray().forEach(mods::add);
			} else {
				mods.add(g);
			}
		}
		String id = gives.get("id").getAsString();
		int count = gives.has("count") ? gives.get("count").getAsInt() : 1;
		if (mods.isEmpty() || m == null) {
			ItemStack result = new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.parse(id)), count);
			out.accept(offer(t, result, 0));
			return;
		}
		// The modifiers run on the server, on the mannequin's unused body slot, as the villager (the loot context's entity).
		Avatar.send("item replace entity " + m.getUUID() + " armor.body with " + id + " " + count);
		Avatar.send("execute as " + v.getUUID() + " run item modify entity " + m.getUUID() + " armor.body " + toFunctions(mods));
		Feedback.expectAlways(Set.of("commands.data.entity.query", "arguments.nbtpath.nothing_found", "argument.entity.notfound.entity"), 5000)
			.whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
				ItemStack result = ItemStack.EMPTY;
				if (r != null && BlockUses.first(r).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.entity.query")) {
					try {
						var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
						result = ItemStack.CODEC.parse(ops, TagParser.parseCompoundFully(((Component) tc.getArgs()[tc.getArgs().length - 1]).getString()))
							.result().orElse(ItemStack.EMPTY);
					} catch (Exception e) {
						Mc2pClient.LOG.warn("mc2p trading: couldn't read a rolled item", e);
					}
				}
				Avatar.send("item replace entity " + m.getUUID() + " armor.body with air");
				if (result.isEmpty()) {
					out.accept(null); // a filter discarded it (a book with no enchantment): vanilla skips this trade
					return;
				}
				int extra = 0;
				if (includesCost(t)) {
					ItemEnchantments e = result.getOrDefault(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
					if (e.isEmpty()) {
						e = result.getOrDefault(net.minecraft.core.component.DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
					}
					int lvl = e.entrySet().stream().mapToInt(en -> en.getIntValue()).max().orElse(0);
					if (lvl > 0) {
						extra = 2 + RAND.nextInt(5 + lvl * 10) + 3 * lvl; // EnchantRandomlyFunction's ADDITIONAL_TRADE_COST
						if (t.has("double_trade_price_enchantments")) {
							Set<String> dbl = enchantTag(t.get("double_trade_price_enchantments").getAsString().replace("#", ""));
							if (e.keySet().stream().anyMatch(h -> dbl.contains(h.unwrapKey().map(k -> k.identifier().toString()).orElse("")))) {
								extra *= 2;
							}
						}
					}
				}
				out.accept(offer(t, result, extra));
			}));
		Avatar.send("data get entity " + m.getUUID() + " equipment.body");
	}

	private static boolean includesCost(JsonObject t) {
		return t.has("given_item_modifier") && t.get("given_item_modifier").toString().contains("\"include_additional_cost_component\":true");
	}

	private static @Nullable MerchantOffer offer(JsonObject t, ItemStack result, int extra) {
		JsonObject wants = t.getAsJsonObject("wants");
		int cost = intOf(wants.get("count"), 1) + extra;
		if (cost < 1) {
			return null;
		}
		var item = BuiltInRegistries.ITEM.getValue(Identifier.parse(wants.get("id").getAsString()));
		ItemCost a = new ItemCost(item, Math.min(cost, new ItemStack(item).getMaxStackSize()));
		Optional<ItemCost> b = Optional.empty();
		if (t.has("additional_wants")) {
			JsonObject aw = t.getAsJsonObject("additional_wants");
			int n = intOf(aw.get("count"), 1);
			if (n < 1) {
				return null;
			}
			b = Optional.of(new ItemCost(BuiltInRegistries.ITEM.getValue(Identifier.parse(aw.get("id").getAsString())), n));
		}
		return new MerchantOffer(a, b, result, Math.max(intOf(t.get("max_uses"), 4), 1), Math.max(intOf(t.get("xp"), 1), 0),
			(float) Math.max(numOf(t.get("reputation_discount"), 0.05), 0));
	}

	private static void write(Villager v) {
		var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		MerchantOffers all = new MerchantOffers();
		all.addAll(offers);
		var tag = MerchantOffers.CODEC.encodeStart(ops, all).getOrThrow();
		Avatar.send("data modify entity " + v.getUUID() + " Offers set value " + tag);
	}

	// ---- trading ----

	/** mc2p_inventory trade {slot}: offer `slot` (from 1) of the villager last asked. */
	static String trade(int slot) {
		var level0 = Minecraft.getInstance().level;
		Mannequin m = Avatar.entity();
		if (villager == null || m == null || level0 == null || !(level0.getEntity(villager) instanceof AbstractVillager v)) {
			return "no villager to trade with: [use] on one first";
		}
		if (v.distanceTo(m) > 8) {
			return "too far from the villager (within 8 blocks, like a player's trade screen)";
		}
		if (rolling || offers.isEmpty()) {
			return rolling ? "the villager is still setting out its trades" : "it has nothing to trade";
		}
		if (slot < 1 || slot > offers.size()) {
			return "no trade " + slot + " (1-" + offers.size() + ")";
		}
		MerchantOffer o = offers.get(slot - 1);
		if (o.isOutOfStock()) {
			return "that trade is out of stock until the villager restocks";
		}
		ItemStack a = o.getCostA(), b = o.getCostB();
		if (Inventory.count(a.getItem()) < a.getCount() || !b.isEmpty() && Inventory.count(b.getItem()) < b.getCount()) {
			return "you need " + stack(a) + (b.isEmpty() ? "" : " and " + stack(b));
		}
		Inventory.takeItems(a.getItem(), a.getCount());
		if (!b.isEmpty()) {
			Inventory.takeItems(b.getItem(), b.getCount());
		}
		ItemStack result = o.getResult().copy();
		if (!Inventory.addNew(result, Inventory.snbt(result))) {
			Avatar.send("execute at " + m.getUUID() + " run summon item ~ ~0.5 ~ {Item:" + Inventory.snbt(result) + "}");
		}
		o.increaseUses();
		Avatar.send("data modify entity " + v.getUUID() + " Offers.Recipes[" + (slot - 1) + "].uses set value " + o.getUses());
		boolean wandering = !(v instanceof Villager);
		int pop = 3 + RAND.nextInt(4);
		String levelled = "";
		if (v instanceof Villager vil) {
			xp += o.getXp();
			Avatar.send("data modify entity " + v.getUUID() + " Xp set value " + xp);
			if (VillagerData.canLevelUp(level) && xp >= VillagerData.getMaxXpPerLevel(level)) {
				level++;
				pop += 5;
				Avatar.send("data modify entity " + v.getUUID() + " VillagerData.level set value " + level);
				Avatar.send("effect give " + v.getUUID() + " minecraft:regeneration 10 0");
				roll(vil, level, () -> Events.add(describe(v), null));
				levelled = "; it reached level " + level + " and has new trades";
			}
		}
		if (o.shouldRewardExp()) {
			Avatar.send(String.format(Locale.ROOT, "summon minecraft:experience_orb %.2f %.2f %.2f {Value:%ds}", v.getX(), v.getY() + 0.5, v.getZ(), pop));
		}
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:%s neutral @a %.1f %.1f %.1f", wandering ? "entity.wandering_trader.yes" : "entity.villager.yes",
			v.getX(), v.getY(), v.getZ()));
		Advancements.traded(v, result);
		return "traded " + stack(a) + (b.isEmpty() ? "" : " and " + stack(b)) + " for " + stack(result) + levelled;
	}

	// ---- the jar's data ----

	private static @Nullable JsonObject json(String path) {
		try (InputStream in = Trading.class.getClassLoader().getResourceAsStream(path)) {
			return in == null ? null : JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (Exception e) {
			return null;
		}
	}

	/** A villager_trade tag's entries, nested tags expanded. */
	private static List<String> tag(String id) {
		List<String> out = new ArrayList<>();
		Identifier rl = Identifier.parse(id);
		JsonObject o = json("data/" + rl.getNamespace() + "/tags/villager_trade/" + rl.getPath() + ".json");
		if (o != null) {
			for (JsonElement v : o.getAsJsonArray("values")) {
				String s = v.isJsonObject() ? v.getAsJsonObject().get("id").getAsString() : v.getAsString();
				if (s.startsWith("#")) {
					out.addAll(tag(s.substring(1)));
				} else {
					out.add(s);
				}
			}
		}
		return out;
	}

	private static Set<String> enchantTag(String id) {
		Set<String> out = new java.util.HashSet<>();
		Identifier rl = Identifier.parse(id);
		JsonObject o = json("data/" + rl.getNamespace() + "/tags/enchantment/" + rl.getPath() + ".json");
		if (o != null) {
			for (JsonElement v : o.getAsJsonArray("values")) {
				String s = v.isJsonObject() ? v.getAsJsonObject().get("id").getAsString() : v.getAsString();
				if (s.startsWith("#")) {
					out.addAll(enchantTag(s.substring(1)));
				} else {
					out.add(s);
				}
			}
		}
		return out;
	}

	/** The JSON of an item modifier list, as /item modify takes it inline (SNBT reads JSON objects). */
	private static String toFunctions(JsonArray mods) {
		return mods.size() == 1 ? mods.get(0).toString() : mods.toString();
	}

	/** A context int provider: a number, or {type: uniform, min, max} / {type: constant, value}. */
	private static int intOf(@Nullable JsonElement e, int fallback) {
		return (int) Math.round(numOf(e, fallback));
	}

	private static double numOf(@Nullable JsonElement e, double fallback) {
		if (e == null) {
			return fallback;
		}
		if (e.isJsonPrimitive()) {
			return e.getAsDouble();
		}
		JsonObject o = e.getAsJsonObject();
		String type = o.has("type") ? o.get("type").getAsString().replace("minecraft:", "") : "";
		return switch (type) {
			case "uniform" -> {
				double min = numOf(o.get("min"), fallback), max = numOf(o.get("max"), fallback);
				yield min == Math.floor(min) && max == Math.floor(max) ? min + RAND.nextInt((int) (max - min) + 1) : min + RAND.nextDouble() * (max - min);
			}
			case "constant" -> numOf(o.get("value"), fallback);
			default -> o.has("value") ? numOf(o.get("value"), fallback) : o.has("min") ? numOf(o.get("min"), fallback) : fallback;
		};
	}
}
