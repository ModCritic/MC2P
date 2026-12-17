package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrafterBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Claude's own advancements. Vanilla awards every advancement only to a ServerPlayer (each trigger checks), so none
 * would ever fire for the mannequin. The mod reads the displayed advancements from the game jar, checks each criterion
 * itself (Criteria) when the mannequin does the matching thing, keeps progress in command storage
 * mc2p:adv/<your player's uuid> (so it outlives the mannequin, as a player's does), and announces with the component
 * vanilla builds (AdvancementType.createAnnouncement, Advancement.decorateName) through /tellraw.
 */
public final class Advancements {
	static final String[] TABS = {"story", "nether", "end", "adventure", "husbandry"};

	static final class Adv {
		final String id, tab;
		final DisplayInfo display;
		final Map<String, Crit> criteria = new LinkedHashMap<>();
		final List<List<String>> requirements = new ArrayList<>();

		Adv(String id, DisplayInfo display) {
			this.id = id;
			this.tab = id.substring(0, id.indexOf('/'));
			this.display = display;
		}

		String title() {
			return display.title().getString();
		}
	}

	record Crit(Adv adv, String key, String trigger, JsonObject conditions) {
		String id() {
			return adv.id + " " + key;
		}
	}

	private static @Nullable Map<String, Adv> all;
	private static final Map<String, List<Crit>> BY_TRIGGER = new HashMap<>();
	/** Done criteria as "story/mine_stone get_stone", the same strings as in storage. */
	private static final Set<String> DONE = new LinkedHashSet<>();
	private static final Set<String> AWARDED = new HashSet<>();
	private static @Nullable String loadedFor;
	private static boolean ready;
	private static final List<Runnable> WHILE_LOADING = new ArrayList<>();
	/** Announcements seen coming back in chat, for the tests: "key | text | hover". */
	static final List<String> HEARD = new ArrayList<>();
	private static final Set<String> CHECKING = new HashSet<>();
	private static final List<Watch> WATCHES = new ArrayList<>();
	private static int ticks;
	private static @Nullable Vec3 fallStart;
	private static double lastY = Double.NaN;
	private static @Nullable BlockPos lastPumpkin;
	private static long lastPumpkinMs;

	/** A check repeated each tick until it says it's finished or runs out of ticks. */
	private record Watch(int until, java.util.function.BooleanSupplier done) {}

	private Advancements() {}

	// ---- the advancements, from the game jar ----

	private static synchronized @Nullable Map<String, Adv> data(ClientLevel level) {
		if (all != null) {
			return all;
		}
		try {
			URI uri = Advancements.class.getClassLoader().getResource("data/minecraft/advancement/story/root.json").toURI();
			FileSystem fs = null;
			if ("jar".equals(uri.getScheme())) {
				try {
					fs = FileSystems.getFileSystem(uri);
				} catch (java.nio.file.FileSystemNotFoundException e) {
					fs = FileSystems.newFileSystem(uri, Map.of());
				}
			}
			Path dir = fs != null ? fs.getPath("/data/minecraft/advancement") : Path.of(uri).getParent().getParent();
			List<Path> files;
			try (Stream<Path> s = Files.walk(dir)) {
				files = s.filter(f -> f.toString().endsWith(".json")).toList();
			}
			var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
			Map<String, Adv> out = new LinkedHashMap<>();
			for (String tab : TABS) {
				List<String> ids = new ArrayList<>();
				Map<String, Path> byId = new HashMap<>();
				for (Path f : files) {
					String id = dir.relativize(f).toString().replace('\\', '/');
					id = id.substring(0, id.length() - 5);
					if (id.startsWith(tab + "/")) {
						ids.add(id);
						byId.put(id, f);
					}
				}
				ids.sort(Comparator.comparing((String id) -> !id.endsWith("/root")).thenComparing(id -> id));
				for (String id : ids) {
					JsonObject o = JsonParser.parseString(Files.readString(byId.get(id))).getAsJsonObject();
					if (!o.has("display")) {
						continue; // recipe unlocks: no display, never announced
					}
					Adv a = new Adv(id, DisplayInfo.CODEC.parse(ops, o.get("display")).getOrThrow());
					for (var en : o.getAsJsonObject("criteria").entrySet()) {
						JsonObject c = en.getValue().getAsJsonObject();
						String trigger = Criteria.path(c.get("trigger").getAsString());
						Crit crit = new Crit(a, en.getKey(), trigger, c.has("conditions") ? c.getAsJsonObject("conditions") : new JsonObject());
						a.criteria.put(en.getKey(), crit);
						BY_TRIGGER.computeIfAbsent(trigger, k -> new ArrayList<>()).add(crit);
					}
					if (o.has("requirements")) {
						for (JsonElement g : o.getAsJsonArray("requirements")) {
							List<String> group = new ArrayList<>();
							g.getAsJsonArray().forEach(x -> group.add(x.getAsString()));
							a.requirements.add(group);
						}
					} else {
						a.criteria.keySet().forEach(k -> a.requirements.add(List.of(k))); // every criterion needed
					}
					out.put(id, a);
				}
			}
			all = out;
			Mc2pClient.LOG.info("mc2p advancements: {} loaded, {} trigger types", out.size(), BY_TRIGGER.size());
		} catch (Exception e) {
			Mc2pClient.LOG.error("mc2p advancements: couldn't read them from the game jar", e);
			BY_TRIGGER.clear();
		}
		return all;
	}

	// ---- progress: command storage, with a local copy for when feedback is off ----

	private static String storage() {
		// Each agent has its own progress, as each player has; the default agent's key has no agent suffix.
		return "mc2p:adv/" + Minecraft.getInstance().player.getUUID() + (Agent.isDefault() ? "" : "/" + Agent.name);
	}

	private static Path cacheFile() {
		String world = String.valueOf(Avatar.worldKey()).replaceAll("[^A-Za-z0-9_.-]+", "_");
		return Bridge.infoFile().resolveSibling("advancements").resolve(world + "-" + Minecraft.getInstance().player.getUUID() + ".json");
	}

	private static void loadProgress(Minecraft mc) {
		DONE.clear();
		AWARDED.clear();
		WATCHES.clear();
		CHECKING.clear();
		ready = false;
		fallStart = null;
		if (data(mc.level) == null) {
			return;
		}
		try {
			if (Files.exists(cacheFile())) {
				JsonParser.parseString(Files.readString(cacheFile())).getAsJsonArray().forEach(e -> DONE.add(e.getAsString()));
			}
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p advancements: couldn't read the local copy", e);
		}
		Feedback.expect("commands.data.storage.query", 4000).whenComplete((reply, err) -> mc.execute(() -> {
			if (reply != null) {
				try {
					Object[] args = ((TranslatableContents) firstTranslatable(reply).getContents()).getArgs();
					CompoundTag root = TagParser.parseCompoundFully(((Component) args[1]).getString());
					Set<String> stored = new HashSet<>();
					for (Tag t : root.getListOrEmpty("done")) {
						t.asString().ifPresent(stored::add);
					}
					for (String d : DONE) {
						if (!stored.contains(d)) {
							Avatar.send("data modify storage " + storage() + " done append value " + StringTag.quoteAndEscape(d));
						}
					}
					DONE.addAll(stored);
				} catch (Exception e) {
					Mc2pClient.LOG.warn("mc2p advancements: couldn't read the stored progress", e);
				}
			}
			if (all != null) {
				for (Adv a : all.values()) {
					if (isDone(a)) {
						AWARDED.add(a.id); // earned before; no second announcement
					}
				}
			}
			ready = true;
			saveCache();
			List<Runnable> waiting = new ArrayList<>(WHILE_LOADING);
			WHILE_LOADING.clear();
			waiting.forEach(Runnable::run);
		}));
		Avatar.send("data get storage " + storage());
	}

	private static void saveCache() {
		try {
			JsonArray arr = new JsonArray();
			DONE.forEach(arr::add);
			Files.createDirectories(cacheFile().getParent());
			Files.writeString(cacheFile(), arr.toString());
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p advancements: couldn't save the local copy", e);
		}
	}

	private static Component firstTranslatable(Component c) {
		if (c.getContents() instanceof TranslatableContents) {
			return c;
		}
		for (Component s : c.getSiblings()) {
			Component f = firstTranslatable(s);
			if (f.getContents() instanceof TranslatableContents) {
				return f;
			}
		}
		return c;
	}

	private static boolean isDone(Adv a) {
		for (List<String> group : a.requirements) {
			if (group.stream().noneMatch(k -> DONE.contains(a.id + " " + k))) {
				return false;
			}
		}
		return true;
	}

	// ---- earning and announcing ----

	/** Runs a trigger: every criterion of that type not done yet whose conditions (and player condition) pass. */
	private static void fire(String trigger, BiPredicate<JsonObject, Criteria.Ctx> test) {
		Minecraft mc = Minecraft.getInstance();
		Mannequin m = Avatar.entity();
		if (m == null || mc.level == null || data(mc.level) == null) {
			return;
		}
		Criteria.Ctx base = new Criteria.Ctx(mc.level, m);
		for (Crit c : BY_TRIGGER.getOrDefault(trigger, List.of())) {
			if (DONE.contains(c.id())) {
				continue;
			}
			boolean ok;
			try {
				ok = Criteria.all(c.conditions().get("player"), base.copy()) && test.test(c.conditions(), base.copy());
			} catch (RuntimeException e) {
				Mc2pClient.LOG.warn("mc2p advancements: checking " + c.id() + " failed", e);
				ok = false;
			}
			if (ok) {
				if (ready) {
					grant(c);
				} else {
					WHILE_LOADING.add(() -> grant(c));
				}
			}
		}
	}

	private static void grant(Crit c) {
		if (!DONE.add(c.id())) {
			return;
		}
		Avatar.send("data modify storage " + storage() + " done append value " + StringTag.quoteAndEscape(c.id()));
		saveCache();
		if (!AWARDED.contains(c.adv().id) && isDone(c.adv())) {
			award(c.adv());
		}
	}

	private static void award(Adv a) {
		AWARDED.add(a.id);
		DisplayInfo d = a.display;
		String verb = switch (d.type()) {
			case TASK -> "made the advancement";
			case GOAL -> "reached the goal";
			case CHALLENGE -> "completed the challenge";
		};
		Events.add("you " + verb + " [" + a.title() + "]: " + d.description().getString(), null);
		if (!d.announceToChat()) {
			return; // tab roots, as in vanilla
		}
		// Vanilla's gate is the gamerule show_advancement_messages (GameRules.java:78); ask it each time.
		Feedback.expect("commands.gamerule.query", 2000).whenComplete((reply, err) -> Minecraft.getInstance().execute(() -> {
			boolean on = reply == null || !reply.getString().trim().toLowerCase(Locale.ROOT).endsWith("false");
			if (on) {
				announce(a);
			}
		}));
		Avatar.send("gamerule show_advancement_messages");
	}

	/** The line vanilla broadcasts: "Claude has made the advancement [Stone Age]", the title hovering its description. */
	static Component announcement(Adv a) {
		DisplayInfo d = a.display;
		ChatFormatting color = d.type().getChatColor();
		// Advancement.decorateName (Advancement.java:93-98)
		Component tooltip = ComponentUtils.mergeStyles(d.title().copy(), Style.EMPTY.withColor(color)).append("\n").append(d.description());
		Component title = d.title().copy().withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(tooltip)));
		Component name = ComponentUtils.wrapInSquareBrackets(title).withStyle(color);
		Mannequin m = Avatar.entity();
		Component who = m != null ? m.getDisplayName() : Component.literal(Agent.displayName());
		// AdvancementType.createAnnouncement (AdvancementType.java:48)
		return Component.translatable("chat.type.advancement." + d.type().getSerializedName(), who, name);
	}

	private static void announce(Adv a) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		Component msg = announcement(a);
		var tag = ComponentSerialization.CODEC.encodeStart(level.registryAccess().createSerializationContext(NbtOps.INSTANCE), msg).result();
		if (tag.isPresent()) {
			Chat.dontReport(msg.getString()); // Claude already has its own event for this
			Avatar.send("tellraw @a " + tag.get());
		}
	}

	/** Chat: every system line, so a test can see the announcement arrive with its hover text. */
	static void heard(Component message) {
		if (message.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("chat.type.advancement.")) {
			String hover = "";
			if (tc.getArgs().length > 1 && tc.getArgs()[1] instanceof Component name) {
				hover = hoverText(name);
			}
			HEARD.add(tc.getKey() + " | " + message.getString() + " | " + hover);
		}
	}

	/** The first hover text in a component: its own, a sibling's, or an argument's (the [ ] wrap holds the title as one). */
	private static String hoverText(Component c) {
		if (c.getStyle().getHoverEvent() instanceof HoverEvent.ShowText st) {
			return st.value().getString();
		}
		if (c.getContents() instanceof TranslatableContents tc) {
			for (Object a : tc.getArgs()) {
				if (a instanceof Component ac) {
					String h = hoverText(ac);
					if (!h.isEmpty()) {
						return h;
					}
				}
			}
		}
		for (Component s : c.getSiblings()) {
			String h = hoverText(s);
			if (!h.isEmpty()) {
				return h;
			}
		}
		return "";
	}

	// ---- triggers, called from where the mod knows the mannequin did something ----

	/** Inventory.save: InventoryChangeTrigger checks the whole inventory; each item predicate needs a matching stack. */
	static void inventoryChanged() {
		List<ItemStack> inv = new ArrayList<>();
		for (int i = 0; i < Inventory.SIZE; i++) {
			if (!Inventory.get(i).isEmpty()) {
				inv.add(Inventory.get(i));
			}
		}
		fire("inventory_changed", (k, c) -> {
			if (k.has("items")) {
				for (JsonElement ip : k.getAsJsonArray("items")) {
					if (inv.stream().noneMatch(s -> Criteria.item(ip.getAsJsonObject(), s, c.level))) {
						return false;
					}
				}
			}
			if (k.has("slots")) {
				JsonObject sl = k.getAsJsonObject("slots");
				int occupied = inv.size(), full = (int) inv.stream().filter(s -> s.getCount() >= s.getMaxStackSize()).count();
				return Criteria.range(sl.get("occupied"), occupied) && Criteria.range(sl.get("full"), full)
					&& Criteria.range(sl.get("empty"), Inventory.SIZE - occupied);
			}
			return true;
		});
	}

	/** Body: a kill credited to the mannequin (its swing or its arrow dealt the last damage). */
	static void killed(LivingEntity victim, @Nullable DamageSource source) {
		fire("player_killed_entity", (k, c) -> Criteria.all(k.get("entity"), c.about(victim))
			&& (!k.has("killing_blow") || Criteria.damageSource(Criteria.obj(k, "killing_blow"), source, c)));
		// SculkCatalystBlockEntity: a catalyst within its 8-block listening range blooms for the death.
		ClientLevel level = Minecraft.getInstance().level;
		List<BlockPos> catalysts = new ArrayList<>();
		BlockPos at = victim.blockPosition();
		for (BlockPos p : BlockPos.betweenClosed(at.offset(-8, -8, -8), at.offset(8, 8, 8))) {
			if (level.getBlockState(p).is(Blocks.SCULK_CATALYST) && Vec3.atCenterOf(p).distanceTo(victim.position()) <= 8.5) {
				catalysts.add(p.immutable());
			}
		}
		if (!catalysts.isEmpty()) {
			watch(20, () -> {
				for (BlockPos p : catalysts) {
					BlockState s = level.getBlockState(p);
					if (s.is(Blocks.SCULK_CATALYST) && s.getValue(BlockStateProperties.BLOOM)) {
						fire("kill_mob_near_sculk_catalyst", (k, c) -> Criteria.all(k.get("entity"), c.about(victim))
							&& (!k.has("killing_blow") || Criteria.damageSource(Criteria.obj(k, "killing_blow"), source, c)));
						return true;
					}
				}
				return false;
			});
		}
	}

	/** Body: the mannequin died. */
	static void killedBy(@Nullable DamageSource source) {
		fire("entity_killed_player", (k, c) -> Criteria.all(k.get("entity"), c.about(source != null ? source.getEntity() : null))
			&& (!k.has("killing_blow") || Criteria.damageSource(Criteria.obj(k, "killing_blow"), source, c)));
	}

	/** Body: the mannequin's swing or arrow hurt something. dealt is what the mod sent (NaN when the server works it out). */
	static void hurt(Entity target, DamageSource source, float dealt) {
		fire("player_hurt_entity", (k, c) -> Criteria.all(k.get("entity"), c.about(target))
			&& Criteria.damage(Criteria.obj(k, "damage"), source, dealt, dealt, false, c));
	}

	/**
	 * Uses.arrowKilled: everything one arrow has killed so far, and the weapon it left (AbstractArrow.onHitEntity fires
	 * killed_by_arrow after each hit with the running list). Each victim predicate needs its own victim
	 * (KilledByArrowTrigger.matches).
	 */
	static void killedByArrow(List<LivingEntity> victims, @Nullable ItemStack weapon) {
		fire("killed_by_arrow", (k, c) -> {
			if (k.has("fired_from_weapon") && (weapon == null || !Criteria.item(Criteria.obj(k, "fired_from_weapon"), weapon, c.level))) {
				return false;
			}
			if (k.has("victims")) {
				List<LivingEntity> left = new ArrayList<>(victims);
				for (JsonElement want : k.getAsJsonArray("victims")) {
					LivingEntity found = null;
					for (LivingEntity v : left) {
						if (Criteria.all(want, c.copy().about(v))) {
							found = v;
							break;
						}
					}
					if (found == null) {
						return false;
					}
					left.remove(found);
				}
			}
			long unique = victims.stream().map(Entity::getType).distinct().count();
			return Criteria.range(k.get("unique_entity_types"), unique);
		});
	}

	/**
	 * Uses: at the top of a launch by an explosion (ServerPlayer.trackStartFallingPosition's fall_after_explosion), with
	 * where the blast caught it and what caused it.
	 */
	static void fallAfterExplosion(Vec3 start, Vec3 now, @Nullable Entity cause) {
		fire("fall_after_explosion", (k, c) -> (!k.has("start_position") || Criteria.location(Criteria.obj(k, "start_position"), start, c))
			&& (!k.has("distance") || Criteria.distance(Criteria.obj(k, "distance"), start, now))
			&& (!k.has("cause") || cause != null && Criteria.all(k.get("cause"), c.about(cause))));
	}

	/** Uses: a spear charge struck something; count is every living thing stabbed in this charge (KineticWeapon's spear_mobs). */
	static void spearMobs(int count) {
		fire("spear_mobs", (k, c) -> !k.has("count") || count >= k.get("count").getAsInt());
	}

	/**
	 * Fishing: reeled in a catch (FishingHook.retrieve's fishing_rod_hooked). The item test passes if any caught stack
	 * matches; there's no hooked entity, so an entity test sees none.
	 */
	static void fishingRodHooked(ItemStack rod, List<ItemStack> caught) {
		fire("fishing_rod_hooked", (k, c) -> (!k.has("rod") || Criteria.item(Criteria.obj(k, "rod"), rod, c.level))
			&& !k.has("entity")
			&& (!k.has("item") || caught.stream().anyMatch(s -> Criteria.item(Criteria.obj(k, "item"), s, c.level))));
	}

	/**
	 * Crafting: a recipe made something (RecipeCraftedTrigger: the recipe's id is among "recipes", and each "ingredients"
	 * predicate takes its own ingredient).
	 */
	static void recipeCrafted(String recipeId, List<ItemStack> ingredients) {
		fire("recipe_crafted", (k, c) -> {
			JsonElement r = k.get("recipes");
			boolean idOk = r == null || (r.isJsonArray() ? r.getAsJsonArray().asList().stream().anyMatch(x -> x.getAsString().equals(recipeId))
				: r.getAsString().equals(recipeId));
			if (!idOk) {
				return false;
			}
			if (k.has("ingredients")) {
				List<ItemStack> left = new ArrayList<>(ingredients);
				for (JsonElement want : k.getAsJsonArray("ingredients")) {
					ItemStack found = left.stream().filter(x -> Criteria.item(want.getAsJsonObject(), x, c.level)).findFirst().orElse(null);
					if (found == null) {
						return false;
					}
					left.remove(found);
				}
			}
			return true;
		});
	}

	/** Trading: a trade went through (AbstractVillager.notifyTrade's villager_trade). */
	static void traded(Entity villager, ItemStack result) {
		fire("villager_trade", (k, c) -> Criteria.all(k.get("villager"), c.about(villager))
			&& (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), result, c.level)));
	}

	/** Wither: an entity the mannequin's placement brought to life (summoned_entity: the wither). */
	static void summoned(Entity e) {
		fire("summoned_entity", (k, c) -> Criteria.all(k.get("entity"), c.about(e)));
	}

	/** Wither: a beacon near the mannequin turned on with this many levels (construct_beacon). */
	static void beacon(int levels) {
		fire("construct_beacon", (k, c) -> Criteria.range(k.get("level"), levels));
	}

	/** Raids: the raid the mannequin fought in was won (Raid's hero_of_the_village for its heroes). */
	static void raidWin() {
		fire("hero_of_the_village", (k, c) -> true);
	}

	/** Quiet: a sneaking step a sculk sensor or warden would have heard and turned away (avoid_vibration). */
	static void avoidVibration() {
		fire("avoid_vibration", (k, c) -> true);
	}

	/** Riding: the mannequin's vehicle gained a rider, the mannequin included (Entity.startRiding's started_riding). */
	static void startedRiding() {
		fire("started_riding", (k, c) -> true);
	}

	/** Riding: still riding something in lava since it entered at start (ride_entity_in_lava: distance from there to now). */
	static void rideInLava(Vec3 start) {
		Mannequin m = Avatar.entity();
		if (m == null) {
			return;
		}
		Vec3 now = m.position();
		fire("ride_entity_in_lava", (k, c) -> !k.has("distance") || Criteria.distance(Criteria.obj(k, "distance"), start, now));
	}

	/**
	 * Inventory: an item lost or got back durability (ItemStack.applyDamage's item_durability_changed: the item as it was,
	 * the durability left after, and the change).
	 */
	static void durabilityChanged(ItemStack stack, int newDamage) {
		int left = stack.getMaxDamage() - newDamage, delta = stack.getDamageValue() - newDamage;
		fire("item_durability_changed", (k, c) -> (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), stack, c.level))
			&& (!k.has("durability") || Criteria.range(k.get("durability"), left))
			&& (!k.has("delta") || Criteria.range(k.get("delta"), delta)));
	}

	/** Shield: a raised shield stopped a projectile (LivingEntity.hurtServer's entity_hurt_player, blocked). */
	static void blocked(net.minecraft.world.damagesource.DamageSource source, float damage) {
		fire("entity_hurt_player", (k, c) -> Criteria.damage(Criteria.obj(k, "damage"), source, damage, 0f, true, c));
	}

	/** Bed: lay down in a bed that set the respawn point (ServerPlayer.startSleepInBed's slept_in_bed). */
	static void sleptInBed() {
		fire("slept_in_bed", (k, c) -> true);
	}

	/** Uses: each tick an item is held in use (LivingEntity.updatingUsingItem's using_item: the spyglass). */
	static void usingItem(ItemStack item) {
		fire("using_item", (k, c) -> !k.has("item") || Criteria.item(Criteria.obj(k, "item"), item, c.level));
	}

	/** Uses: a crossbow let its loaded arrows go (CrossbowItem.performShooting's shot_crossbow). */
	static void shotCrossbow(ItemStack crossbow) {
		fire("shot_crossbow", (k, c) -> !k.has("item") || Criteria.item(Criteria.obj(k, "item"), crossbow, c.level));
	}

	/** Uses: the mannequin finished eating or drinking. */
	static void consumed(ItemStack item) {
		fire("consume_item", (k, c) -> !k.has("item") || Criteria.item(Criteria.obj(k, "item"), item, c.level));
	}

	/** Hands.place: checked a few ticks later, once the client has the block the server set. */
	static void placed(BlockPos p, ItemStack item) {
		ClientLevel level = Minecraft.getInstance().level;
		ItemStack tool = item.copy();
		if (item.is(Items.CARVED_PUMPKIN) || item.is(Items.JACK_O_LANTERN)) {
			lastPumpkin = p.immutable();
			lastPumpkinMs = System.currentTimeMillis();
		}
		Actions.later(4, () -> {
			BlockState s = level.getBlockState(p);
			fire("placed_block", (k, c) -> {
				c.origin = Vec3.atCenterOf(p);
				c.state = s;
				c.tool = tool;
				return Criteria.all(k.get("location"), c);
			});
		});
	}

	/**
	 * An item used on a block (ServerPlayerGameMode.useItemOn and the items' own useOn): the condition is checked at the
	 * block with the state given, so callers pass the state before a change and after it, as vanilla fires both.
	 */
	static void itemUsedOnBlock(BlockPos p, BlockState state, ItemStack tool) {
		ItemStack t = tool.copy();
		fire("item_used_on_block", (k, c) -> {
			c.origin = Vec3.atCenterOf(p);
			c.state = state;
			c.tool = t;
			return Criteria.all(k.get("location"), c);
		});
	}

	/** A container's or a suspicious block's loot rolled for the mannequin (RandomizableContainer.unpackLootTable). */
	static void containerLoot(String table) {
		fire("player_generates_container_loot", (k, c) -> k.has("loot_tables") && Criteria.holderId(k.get("loot_tables"), table));
	}

	/** MobUses: an item used on a mob (ServerPlayer.interactOn's player_interacted_with_entity). */
	static void interactedWith(Entity e, ItemStack item) {
		fire("player_interacted_with_entity", (k, c) -> (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), item, c.level))
			&& Criteria.all(k.get("entity"), c.about(e)));
	}

	/** MobUses: a pet took to the mannequin (TamableAnimal.tame's tame_animal). */
	static void tamed(Entity e) {
		fire("tame_animal", (k, c) -> Criteria.all(k.get("entity"), c.about(e)));
	}

	/** MobUses: a water bucket took a mob (Bucketable.bucketMobPickup's filled_bucket). */
	static void filledBucket(ItemStack filled) {
		ItemStack f = filled.copy();
		fire("filled_bucket", (k, c) -> !k.has("item") || Criteria.item(Criteria.obj(k, "item"), f, c.level));
	}

	/** MobUses: shears took a mob's equipment off (player_sheared_equipment). */
	static void shearedEquipment(Entity e, ItemStack item) {
		fire("player_sheared_equipment", (k, c) -> (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), item, c.level))
			&& Criteria.all(k.get("entity"), c.about(e)));
	}

	/** MobUses: animals the mannequin put in love bred (Animal.finalizeSpawnChildFromBreeding; turtles, frogs and sniffers have no child yet). */
	static void bred(Entity parent, @Nullable Entity partner, @Nullable Entity child) {
		fire("bred_animals", (k, c) -> Criteria.all(k.get("parent"), c.about(parent)) && Criteria.all(k.get("partner"), c.about(partner))
			&& (!k.has("child") || child != null && Criteria.all(k.get("child"), c.about(child))));
	}

	/** MobUses: a zombie villager the mannequin cured turned back (ZombieVillager.finishConversion's cured_zombie_villager). */
	static void cured(Entity villager) {
		fire("cured_zombie_villager", (k, c) -> Criteria.all(k.get("villager"), c.about(villager)) && !k.has("zombie"));
	}

	/** Xp: an item enchanted at a table, for so many levels (EnchantmentMenu's enchanted_item). */
	static void enchanted(ItemStack item, int levels) {
		fire("enchanted_item", (k, c) -> (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), item, c.level)) && Criteria.range(k.get("levels"), levels));
	}

	/** Travel: the mannequin changed dimension (ServerPlayer.triggerDimensionChangeTriggers' changed_dimension). */
	static void changedDimension(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> from, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> to) {
		fire("changed_dimension", (k, c) -> (!k.has("from") || k.get("from").getAsString().equals(from.identifier().toString()))
			&& (!k.has("to") || k.get("to").getAsString().equals(to.identifier().toString())));
	}

	/** Travel: back in the Overworld after the Nether; nether_travel compares where it left and where it came out. */
	static void netherTravel(Vec3 entered, Vec3 exited) {
		fire("nether_travel", (k, c) -> (!k.has("start_position") || Criteria.location(Criteria.obj(k, "start_position"), entered, c))
			&& (!k.has("distance") || Criteria.distance(k.getAsJsonObject("distance"), entered, exited)));
	}

	/** Travel: the body newly overlaps this block (enter_block). */
	static void enteredBlock(BlockState s) {
		fire("enter_block", (k, c) -> Criteria.block(k, s)); // "blocks" and "state", as in the criterion
	}

	/** Travel: levitating, so far this high over so many ticks (levitation). */
	static void levitated(Vec3 start, Vec3 now, int ticks) {
		fire("levitation", (k, c) -> (!k.has("distance") || Criteria.distance(k.getAsJsonObject("distance"), start, now))
			&& Criteria.range(k.get("duration"), ticks));
	}

	/** Travel: the mannequin's effects changed (effects_changed: every listed effect present). */
	static void effectsChanged(Set<String> effects) {
		fire("effects_changed", (k, c) -> {
			if (k.has("source")) {
				return false; // a source mob (the axolotl's help) counts only through effectsChangedBy
			}
			if (k.has("effects")) {
				for (String id : k.getAsJsonObject("effects").keySet()) {
					if (!effects.contains(id)) {
						return false;
					}
				}
			}
			return true;
		});
	}

	/** Effects: an effect given with a mob as its source (effects_changed with "source": the axolotl's help). */
	static void effectsChangedBy(Entity source) {
		Set<String> effects = Travel.effectIds();
		fire("effects_changed", (k, c) -> {
			if (k.has("source") && !Criteria.all(k.get("source"), c.about(source))) { // conditions about the source, as "this"
				return false;
			}
			if (k.has("effects")) {
				for (String id : k.getAsJsonObject("effects").keySet()) {
					if (!effects.contains(id)) {
						return false;
					}
				}
			}
			return true;
		});
	}

	/** Inventory: a potion taken out of a brewing stand. */
	static void brewedPotion() {
		fire("brewed_potion", (k, c) -> !k.has("potion"));
	}

	/** Body: the mannequin's totem of undying saved it. */
	static void usedTotem(ItemStack totem) {
		fire("used_totem", (k, c) -> !k.has("item") || Criteria.item(Criteria.obj(k, "item"), totem, c.level));
	}

	/** Hands: a bee nest or beehive broken, with how many bees were inside (read just before it went). */
	static void beeNestDestroyed(BlockState s, ItemStack tool, int bees) {
		fire("bee_nest_destroyed", (k, c) -> (!k.has("blocks") || Criteria.block(k, s))
			&& (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), tool, c.level))
			&& Criteria.range(k.get("num_bees_inside"), bees));
	}

	/** Inventory: a mob picked up an item the mannequin threw. */
	static void thrownItemPickedUp(Entity by, ItemStack item) {
		fire("thrown_item_picked_up_by_entity", (k, c) -> Criteria.all(k.get("entity"), c.about(by))
			&& (!k.has("item") || Criteria.item(Criteria.obj(k, "item"), item, c.level)));
	}

	/** Uses: one of the mannequin's arrows came to rest in a block. A target block shows its signal a tick or two later. */
	static void arrowLanded(Entity arrow) {
		ClientLevel level = Minecraft.getInstance().level;
		Mannequin m = Avatar.entity();
		if (level == null || m == null) {
			return;
		}
		// An arrow stuck in a block rests about 0.05 in front of the face it hit (in the air block before it), and a stuck
		// arrow's velocity is zero on the client, so look around its resting point for the target block it's touching.
		Vec3 at = arrow.position();
		BlockPos target = null;
		double best = Double.MAX_VALUE;
		for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(at.add(-0.3, -0.3, -0.3)), BlockPos.containing(at.add(0.3, 0.3, 0.3)))) {
			if (level.getBlockState(p).is(Blocks.TARGET)) {
				double dist = new AABB(p).distanceToSqr(at);
				if (dist < best) {
					best = dist;
					target = p.immutable();
				}
			}
		}
		if (target == null) {
			return;
		}
		BlockPos t = target;
		Vec3 from = m.position();
		watch(6, () -> {
			int signal = level.getBlockState(t).is(Blocks.TARGET) ? level.getBlockState(t).getValue(BlockStateProperties.POWER) : 0;
			if (signal == 0) {
				return false;
			}
			fire("target_hit", (k, c) -> {
				c.origin = from;
				return Criteria.range(k.get("signal_strength"), signal) && Criteria.all(k.get("projectile"), c.about(arrow));
			});
			return true;
		});
	}

	/** Every entity the client starts tracking: crafter output, built iron golems, lightning. */
	static void onEntityLoad(Entity e) {
		Mannequin m = Avatar.entity();
		if (m == null || !ready) {
			return;
		}
		MobUses.onEntityLoad(e);
		MobUses.onVillagerLoad(e);
		if (e instanceof ItemEntity item) {
			// CrafterBlock.dispenseFrom spits the result out of its front; players within a 17-block box get the trigger.
			// The crafter is looked for around where the item appeared: the item's stack arrives a tick or so after the
			// entity, and by the time it's known the item has flown on (about 0.22 blocks a tick), sometimes into the second
			// cell from the crafter, which a box around its later position missed (2026-12-16).
			BlockPos appeared = item.blockPosition();
			Actions.later(2, () -> {
				if (!item.getItem().is(Items.CRAFTER)) {
					return;
				}
				ClientLevel level = Minecraft.getInstance().level;
				for (BlockPos p : BlockPos.betweenClosed(appeared.offset(-1, -1, -1), appeared.offset(1, 1, 1))) {
					BlockState s = level.getBlockState(p);
					if (s.getBlock() instanceof CrafterBlock && AABB.ofSize(Vec3.atCenterOf(p), 17, 17, 17).contains(m.position())) {
						fire("crafter_recipe_crafted", (k, c) -> k.has("recipes") && Criteria.holderId(k.get("recipes"), "minecraft:crafter"));
						return;
					}
				}
			});
		} else if (e instanceof IronGolem golem) {
			// CarvedPumpkinBlock.trySpawnGolem: players within 5 blocks of a golem built from a pumpkin. Here: one the
			// mannequin just finished with its own pumpkin.
			if (lastPumpkin != null && System.currentTimeMillis() - lastPumpkinMs < 3000
				&& Vec3.atCenterOf(lastPumpkin).distanceTo(golem.position()) < 3.5 && golem.getBoundingBox().inflate(5).intersects(m.getBoundingBox())) {
				lastPumpkin = null;
				fire("summoned_entity", (k, c) -> Criteria.all(k.get("entity"), c.about(golem)));
			}
		} else if (e instanceof LightningBolt bolt) {
			watchLightning(bolt);
			channeled(bolt);
		}
		Wither.onEntityLoad(e);
		Dragon.onEntityLoad(e);
	}

	private static @Nullable LivingEntity tridentVictim;
	private static @Nullable Vec3 tridentVictimAt;
	private static long tridentHitMs;

	/** Body: a trident of ours hit something. A Channeling bolt may follow on it (channeled). */
	static void tridentHit(LivingEntity victim) {
		tridentVictim = victim;
		tridentVictimAt = victim.position();
		tridentHitMs = System.currentTimeMillis();
	}

	/**
	 * Channeling's post_attack effect summons a bolt on the mob a thrown trident hit in a thunderstorm, but only gives it
	 * a cause, and so channeled_lightning, when the thrower is a player (SummonEntityEffect). A bolt that lands on the
	 * mob our trident just hit is that bolt; its victims are what LightningBolt.tick strikes, everything alive in its
	 * 3-block box, the hit mob first (a villager turns into a witch as it's struck).
	 */
	private static void channeled(LightningBolt bolt) {
		LivingEntity victim = tridentVictim;
		if (victim == null || tridentVictimAt == null || System.currentTimeMillis() - tridentHitMs > 1500 || bolt.position().distanceTo(tridentVictimAt) > 3) {
			return;
		}
		tridentVictim = null;
		Vec3 at = bolt.position();
		AABB box = new AABB(at.x - 3, at.y - 3, at.z - 3, at.x + 3, at.y + 6 + 3, at.z + 3);
		List<Entity> victims = new ArrayList<>();
		victims.add(victim);
		for (Entity x : Minecraft.getInstance().level.getEntities(bolt, box, Entity::isAlive)) {
			if (x != victim && x != Avatar.entity()) {
				victims.add(x);
			}
		}
		fire("channeled_lightning", (k, c) -> {
			if (!k.has("victims")) {
				return true;
			}
			List<Entity> left = new ArrayList<>(victims);
			for (JsonElement want : k.getAsJsonArray("victims")) {
				Entity found = left.stream().filter(v -> Criteria.all(want, c.copy().about(v))).findFirst().orElse(null);
				if (found == null) {
					return false;
				}
				left.remove(found);
			}
			return true;
		});
	}

	/**
	 * LightningBolt.tick: when a bolt finishes, players within 256 blocks get the trigger with every living thing in
	 * the 15-block box around it that the bolt didn't hit (hit = within its 3-block box), and its count of fires set.
	 */
	private static void watchLightning(LightningBolt bolt) {
		ClientLevel level = Minecraft.getInstance().level;
		Vec3 at = bolt.position();
		watch(60, () -> {
			if (!bolt.isRemoved()) {
				return false;
			}
			int fires = 0;
			for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(at).offset(-2, -2, -2), BlockPos.containing(at).offset(2, 2, 2))) {
				if (level.getBlockState(p).is(Blocks.FIRE)) {
					fires++;
				}
			}
			AABB near = new AABB(at.x - 15, at.y - 15, at.z - 15, at.x + 15, at.y + 6 + 15, at.z + 15);
			AABB hit = new AABB(at.x - 3, at.y - 3, at.z - 3, at.x + 3, at.y + 6 + 3, at.z + 3);
			List<Entity> around = level.getEntities(bolt, near, x -> x.isAlive() && !hit.intersects(x.getBoundingBox()));
			int f = fires;
			fire("lightning_strike", (k, c) -> {
				Criteria.Ctx lc = c.about(bolt);
				lc.lightningFires = f;
				if (!Criteria.all(k.get("lightning"), lc)) {
					return false;
				}
				return !k.has("bystander") || around.stream().anyMatch(x -> Criteria.all(k.get("bystander"), c.about(x)));
			});
			return true;
		});
	}

	private static void watch(int ticksLeft, java.util.function.BooleanSupplier done) {
		WATCHES.add(new Watch(ticks + ticksLeft, done));
	}

	// ---- every tick ----

	static void tick(Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			loadedFor = null;
			return;
		}
		String key = Avatar.worldKey() + " " + mc.player.getUUID();
		if (!key.equals(loadedFor)) {
			loadedFor = key;
			loadProgress(mc);
		}
		ticks++;
		if (!WATCHES.isEmpty()) {
			List<Watch> now = new ArrayList<>(WATCHES);
			WATCHES.clear();
			for (Watch w : now) {
				boolean finished;
				try {
					finished = w.done().getAsBoolean();
				} catch (RuntimeException e) {
					Mc2pClient.LOG.warn("mc2p advancements: a check failed", e);
					finished = true;
				}
				if (!finished && ticks < w.until()) {
					WATCHES.add(w);
				}
			}
		}
		Mannequin m = Avatar.entity();
		if (!ready && Boolean.getBoolean("mc2p.dev") && ticks % 200 == 0) {
			Mc2pClient.LOG.info("mc2p advancements: still loading progress (for " + loadedFor + ")");
		}
		if (m == null || !ready || m.isDeadOrDying()) {
			fallStart = null;
			lastY = Double.NaN;
			return;
		}
		trackFall(m);
		MobUses.tick(mc.level);
		MobUses.tickCuring(mc.level);
		if (ticks % 20 == 0) {
			location(m);
			honeySlide(m, mc.level);
		}
	}

	/**
	 * ServerPlayer.trackStartFallingPosition and resetFallDistance: the fall starts where the body first moves down,
	 * and the trigger fires on landing (ground or water) with the start and the end.
	 */
	private static void trackFall(Mannequin m) {
		boolean stopped = m.onGround() || m.isInWater() || m.isInLava() || m.onClimbable();
		Vec3 now = m.position();
		if (stopped) {
			if (fallStart != null) {
				Vec3 start = fallStart;
				fallStart = null;
				fire("fall_from_height", (k, c) -> Criteria.location(Criteria.obj(k, "start_position"), start, c)
					&& (!k.has("distance") || Criteria.distance(k.getAsJsonObject("distance"), start, now)));
			}
		} else if (fallStart == null && !Double.isNaN(lastY) && now.y < lastY - 1e-4) {
			fallStart = new Vec3(now.x, lastY, now.z);
		}
		lastY = now.y;
	}

	/**
	 * The location trigger, every 20 ticks like ServerPlayer.tick. Conditions naming structures go to the server as
	 * "execute as <mannequin> at @s if predicate <the condition>", vanilla checking vanilla's own JSON.
	 */
	private static void location(Mannequin m) {
		// Seen in the Nether or the End means it got there (since 2026-12-01); no server question needed.
		var here = Minecraft.getInstance().level.dimension();
		if (Boolean.getBoolean("mc2p.dev") && ticks % 100 == 0) {
			Mc2pClient.LOG.info(String.format(java.util.Locale.ROOT, "location pass: %s at %s, biome %s, %d location criteria", here.identifier(),
				m.blockPosition().toShortString(), Minecraft.getInstance().level.getBiome(m.blockPosition()).unwrapKey().map(k -> k.identifier().getPath()).orElse("?"),
				BY_TRIGGER.getOrDefault("location", List.of()).size()));
		}
		if (here != net.minecraft.world.level.Level.OVERWORLD) {
			changedDimension(net.minecraft.world.level.Level.OVERWORLD, here);
		}
		for (Crit c : BY_TRIGGER.getOrDefault("location", List.of())) {
			try {
				locationOne(m, c);
			} catch (RuntimeException e) {
				Mc2pClient.LOG.warn("mc2p advancements: location check " + c.id() + " failed", e); // one bad check mustn't stop the rest
			}
		}
	}

	private static void locationOne(Mannequin m, Crit c) {
		{
			if (DONE.contains(c.id())) {
				return;
			}
			JsonElement player = c.conditions().get("player");
			String structure = player == null ? null : player.toString().contains("\"minecraft:fortress\"") ? "fortress"
				: player.toString().contains("\"minecraft:bastion_remnant\"") ? "bastion_remnant"
				: player.toString().contains("\"minecraft:end_city\"") ? "end_city"
				: player.toString().contains("\"minecraft:stronghold\"") ? "stronghold"
				: player.toString().contains("\"minecraft:trial_chambers\"") ? "trial_chambers" : null;
			if (structure != null) {
				if (Structures.inside(m, structure)) {
					grant(c);
				}
				return;
			}
			if (player != null && player.toString().contains("\"structures\"")) {
				if (CHECKING.add(c.id())) {
					JsonElement cond = player.isJsonArray() ? allOf(player.getAsJsonArray()) : player;
					Feedback.expectAlways(Set.of("commands.execute.conditional.pass", "commands.execute.conditional.fail", "argument.entity.notfound.entity"), 5000)
						.whenComplete((reply, err) -> Minecraft.getInstance().execute(() -> {
							CHECKING.remove(c.id());
							if (reply != null && firstTranslatable(reply).getContents() instanceof TranslatableContents tc
								&& tc.getKey().equals("commands.execute.conditional.pass") && !DONE.contains(c.id())) {
								grant(c);
							}
						}));
					Avatar.send("execute as " + m.getUUID() + " at @s if predicate " + cond);
				}
				return;
			}
			Criteria.Ctx ctx = new Criteria.Ctx(Minecraft.getInstance().level, m);
			if (Criteria.all(player, ctx)) {
				grant(c);
			}
		}
	}

	private static JsonObject allOf(JsonArray terms) {
		JsonObject o = new JsonObject();
		o.addProperty("type", "minecraft:all_of");
		o.add("terms", terms);
		return o;
	}

	/**
	 * HoneyBlock.isSlidingDown: in the honey block's cell but not on top of it, below its top, falling, and against
	 * its side. Vanilla checks on game ticks divisible by 20 (maybeDoSlideAchievement). Its speed test undoes one tick
	 * of gravity on the server's velocity; the client only sees positions, and a slide moves a steady 0.05 a tick
	 * (doSlideMovement), so here "falling" means moving down faster than 0.03 a tick.
	 */
	private static void honeySlide(Mannequin m, ClientLevel level) {
		AABB box = m.getBoundingBox().deflate(1e-5);
		double dy = m.getY() - m.yo;
		for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			BlockState s = level.getBlockState(p);
			if (!s.is(Blocks.HONEY_BLOCK) || m.onGround() || m.getY() > p.getY() + 0.9375 - 1e-7 || dy >= -0.03) {
				continue;
			}
			double half = m.getBbWidth() / 2;
			double ox = Math.abs(p.getX() + 0.5 - m.getX()), oz = Math.abs(p.getZ() + 0.5 - m.getZ());
			if (ox + 1e-7 > 0.4375 + half || oz + 1e-7 > 0.4375 + half) {
				fire("slide_down_block", (k, c) -> Criteria.block(k, s));
				return;
			}
		}
	}

	// ---- what Claude sees (mc2p_advancements) ----

	/**
	 * Every advancement by tab: done ones, then the rest with their description and, for multi-part ones, what's left
	 * by name (since 2026-11-30; the vanilla screen only gives a count). Hidden ones
	 * stay out until earned, as in vanilla.
	 */
	static JsonObject describe(@Nullable String onlyTab) {
		JsonObject out = new JsonObject();
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || data(level) == null) {
			out.addProperty("report", "advancements aren't loaded (no world?)");
			return out;
		}
		StringBuilder sb = new StringBuilder();
		int done = 0, total = 0;
		for (String tab : TABS) {
			if (onlyTab != null && !onlyTab.equalsIgnoreCase(tab)) {
				continue;
			}
			List<String> got = new ArrayList<>(), todo = new ArrayList<>();
			int hidden = 0;
			for (Adv a : all.values()) {
				if (!a.tab.equals(tab)) {
					continue;
				}
				total++;
				if (AWARDED.contains(a.id)) {
					done++;
					got.add(a.title());
					continue;
				}
				if (a.display.hidden()) {
					hidden++;
					continue;
				}
				StringBuilder line = new StringBuilder("- " + a.title());
				if (a.display.type() != net.minecraft.advancements.AdvancementType.TASK) {
					line.append(" (").append(a.display.type().getSerializedName()).append(')');
				}
				line.append(": ").append(a.display.description().getString().replace('\n', ' '));
				if (a.requirements.size() > 1) {
					List<String> left = new ArrayList<>();
					int have = 0;
					for (List<String> g : a.requirements) {
						if (g.stream().anyMatch(k -> DONE.contains(a.id + " " + k))) {
							have++;
						} else {
							left.add(String.join("/", g.stream().map(Criteria::path).toList()));
						}
					}
					line.append(" [").append(have).append('/').append(a.requirements.size()).append("; left: ").append(String.join(", ", left)).append(']');
				}
				todo.add(line.toString());
			}
			sb.append(tab.toUpperCase(Locale.ROOT)).append('\n');
			sb.append("done: ").append(got.isEmpty() ? "none" : String.join(", ", got)).append('\n');
			todo.forEach(t -> sb.append(t).append('\n'));
			if (hidden > 0) {
				sb.append("(and ").append(hidden).append(hidden == 1 ? " hidden one" : " hidden ones").append(", shown once earned)\n");
			}
		}
		out.addProperty("done", done);
		out.addProperty("total", total);
		out.addProperty("report", sb.toString().trim());
		return out;
	}

	// ---- dev ----

	/** /dev/adv: {"reset": true} forgets this world's progress; always lists what's done and the announcements heard. */
	static JsonObject dev(JsonObject body) {
		JsonObject out = new JsonObject();
		if (body.has("reset") && body.get("reset").getAsBoolean()) {
			DONE.clear();
			AWARDED.clear();
			HEARD.clear();
			Avatar.send("data remove storage " + storage() + " done");
			saveCache();
		}
		JsonArray done = new JsonArray(), awarded = new JsonArray(), heard = new JsonArray();
		DONE.forEach(done::add);
		AWARDED.forEach(awarded::add);
		HEARD.forEach(heard::add);
		out.add("criteria", done);
		out.add("awarded", awarded);
		out.add("heard", heard);
		out.addProperty("ready", ready);
		return out;
	}
}
