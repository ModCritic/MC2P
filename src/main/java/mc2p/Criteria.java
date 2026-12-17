package mc2p;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.advancements.predicates.ItemPredicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Checks advancement conditions for the mannequin on the client. Vanilla's EntityPredicate and LocationPredicate need a
 * ServerLevel, and structure ids aren't in the client's registries, so this reads the criteria JSON itself. It covers
 * what 26.4's 127 displayed advancements use: the condition types all_of, any_of, inverted, entity_properties,
 * location_check, match_block and match_tool, and the entity, location, block, damage and component fields handled
 * below. Anything else fails closed and is logged once. Items go through vanilla's own
 * ItemPredicate, decoded with the client's registries. Structures can't be checked here; Advancements asks the server.
 */
final class Criteria {
	/** What a condition is checked against. "The player" of every vanilla condition is the mannequin. */
	static final class Ctx {
		final ClientLevel level;
		final Entity self;
		/** "this" in entity_properties: the player for a player condition, else the victim, killer, projectile... */
		@Nullable Entity entity;
		@Nullable Entity attacker, directAttacker, lookingAt;
		/** location_check's origin and entity_properties' distance origin: the player's position, or the trigger's block. */
		Vec3 origin;
		@Nullable BlockState state;
		@Nullable ItemStack tool;
		int lightningFires = -1;

		Ctx(ClientLevel level, Entity self) {
			this.level = level;
			this.self = self;
			this.entity = self;
			this.origin = self.position();
		}

		/** The same context with "this" set to another entity (origin stays the player's position, as in vanilla). */
		Ctx about(@Nullable Entity e) {
			Ctx c = copy();
			c.entity = e;
			return c;
		}

		Ctx copy() {
			Ctx c = new Ctx(level, self);
			c.entity = entity;
			c.attacker = attacker;
			c.directAttacker = directAttacker;
			c.lookingAt = lookingAt;
			c.origin = origin;
			c.state = state;
			c.tool = tool;
			c.lightningFires = lightningFires;
			return c;
		}
	}

	private static final Set<String> WARNED = new HashSet<>();
	private static final Map<String, Optional<ItemPredicate>> ITEM_PREDICATES = new HashMap<>();

	private Criteria() {}

	/** A condition field: absent passes; an array needs every entry; an object is one condition or a bare entity predicate. */
	static boolean all(@Nullable JsonElement conds, Ctx c) {
		if (conds == null || conds.isJsonNull()) {
			return true;
		}
		if (conds.isJsonArray()) {
			for (JsonElement e : conds.getAsJsonArray()) {
				if (!all(e, c)) {
					return false;
				}
			}
			return true;
		}
		JsonObject o = conds.getAsJsonObject();
		return o.has("type") ? condition(o, c) : entity(o, c.entity, c);
	}

	private static boolean condition(JsonObject o, Ctx c) {
		String type = path(o.get("type").getAsString());
		switch (type) {
			case "all_of" -> {
				for (JsonElement t : o.getAsJsonArray("terms")) {
					if (!all(t, c)) {
						return false;
					}
				}
				return true;
			}
			case "any_of" -> {
				for (JsonElement t : o.getAsJsonArray("terms")) {
					if (all(t, c)) {
						return true;
					}
				}
				return false;
			}
			case "inverted" -> {
				return !all(o.get("term"), c);
			}
			case "entity_properties" -> {
				String which = o.has("entity") ? o.get("entity").getAsString() : "this";
				Entity e = switch (which) {
					case "this" -> c.entity;
					case "attacker", "attacking_player" -> c.attacker;
					case "direct_attacker" -> c.directAttacker;
					default -> null;
				};
				return entity(obj(o, "predicate"), e, c);
			}
			case "location_check" -> {
				// LocationCheck: the offset is added to the origin's coordinates.
				Vec3 at = c.origin.add(num(o, "offsetX"), num(o, "offsetY"), num(o, "offsetZ"));
				return location(obj(o, "predicate"), at, c);
			}
			case "match_block" -> {
				return c.state != null && block(o, c.state);
			}
			case "match_tool" -> {
				return c.tool != null && item(obj(o, "predicate"), c.tool, c.level);
			}
			default -> {
				return unknown("condition type " + type);
			}
		}
	}

	static boolean entity(@Nullable JsonObject p, @Nullable Entity e, Ctx c) {
		if (p == null) {
			return true;
		}
		if (e == null) {
			return false;
		}
		for (var en : p.entrySet()) {
			JsonElement v = en.getValue();
			boolean ok = switch (path(en.getKey())) {
				// The mannequin earns these in a player's place, so where a criterion names the player's own type (Over-Overkill's
				// attacker), it counts as one.
				case "entity_type" -> holder(v, BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(e == c.self ? net.minecraft.world.entity.EntityTypes.PLAYER : e.getType()), Registries.ENTITY_TYPE);
				case "location" -> location(v.getAsJsonObject(), e.position(), c);
				case "stepping_on" -> location(v.getAsJsonObject(), Vec3.atCenterOf(e.getOnPos()), c);
				case "flags" -> flags(v.getAsJsonObject(), e);
				case "equipment" -> equipment(v.getAsJsonObject(), e, c);
				case "distance" -> distance(v.getAsJsonObject(), c.origin, e.position());
				case "vehicle" -> entity(v.getAsJsonObject(), e.getVehicle(), c);
				case "passenger" -> e.getPassengers().stream().anyMatch(x -> entity(v.getAsJsonObject(), x, c));
				case "components" -> components(v.getAsJsonObject(), e);
				case "type_specific/player" -> !v.getAsJsonObject().has("looking_at")
					|| entity(obj(v.getAsJsonObject(), "looking_at"), c.lookingAt != null ? c.lookingAt : lookingAt(c.level, e), c);
				case "type_specific/lightning" -> !v.getAsJsonObject().has("blocks_set_on_fire")
					|| c.lightningFires >= 0 && range(v.getAsJsonObject().get("blocks_set_on_fire"), c.lightningFires);
				default -> unknown("entity field " + en.getKey());
			};
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	static boolean location(@Nullable JsonObject p, Vec3 at, Ctx c) {
		if (p == null) {
			return true;
		}
		BlockPos pos = BlockPos.containing(at);
		for (var en : p.entrySet()) {
			JsonElement v = en.getValue();
			boolean ok = switch (en.getKey()) {
				case "position" -> {
					JsonObject o = v.getAsJsonObject();
					yield (!o.has("x") || range(o.get("x"), at.x)) && (!o.has("y") || range(o.get("y"), at.y)) && (!o.has("z") || range(o.get("z"), at.z));
				}
				case "biomes" -> holder(v, c.level.getBiome(pos), Registries.BIOME);
				case "dimension" -> c.level.dimension().identifier().equals(Identifier.parse(v.getAsString()));
				// The trigger's own block as the mod just set it: the client hears about the change a tick or two later.
				case "block" -> block(v.getAsJsonObject(), c.state != null && pos.equals(BlockPos.containing(c.origin)) ? c.state : c.level.getBlockState(pos));
				case "fluid" -> {
					JsonObject o = v.getAsJsonObject();
					var fs = c.level.getFluidState(pos);
					yield (!o.has("fluids") || holder(o.get("fluids"), BuiltInRegistries.FLUID.wrapAsHolder(fs.getType()), Registries.FLUID))
						&& (!o.has("state") || props(o.getAsJsonObject("state"), fs));
				}
				case "light" -> range(v.getAsJsonObject().get("light"), c.level.getMaxLocalRawBrightness(pos));
				case "smokey" -> v.getAsBoolean() == CampfireBlock.isSmokeyPos(c.level, pos);
				case "can_see_sky" -> v.getAsBoolean() == c.level.canSeeSky(pos);
				// The client has no structures; Advancements sends conditions with these to the server instead.
				case "structures" -> false;
				default -> unknown("location field " + en.getKey());
			};
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	/** A block predicate, or match_block's fields: "blocks" (id, #tag or list) and "state". */
	static boolean block(JsonObject p, BlockState s) {
		JsonElement blocks = p.has("blocks") ? p.get("blocks") : p.get("block");
		if (blocks != null && !holder(blocks, BuiltInRegistries.BLOCK.wrapAsHolder(s.getBlock()), Registries.BLOCK)) {
			return false;
		}
		if (p.has("nbt")) {
			return unknown("block nbt");
		}
		return !p.has("state") || props(p.getAsJsonObject("state"), s);
	}

	/** StatePropertiesPredicate: each property equals a value, or lies in {min, max}. */
	private static boolean props(JsonObject want, net.minecraft.world.level.block.state.StateHolder<?, ?> state) {
		for (var en : want.entrySet()) {
			Property<?> prop = null;
			for (Property<?> p : state.getProperties()) {
				if (p.getName().equals(en.getKey())) {
					prop = p;
				}
			}
			if (prop == null) {
				return false;
			}
			String have = name(prop, state.getValue(prop));
			JsonElement v = en.getValue();
			if (v.isJsonPrimitive()) {
				if (!have.equals(v.getAsString())) {
					return false;
				}
			} else {
				JsonObject r = v.getAsJsonObject();
				try {
					int n = Integer.parseInt(have);
					if (r.has("min") && n < Integer.parseInt(r.get("min").getAsString()) || r.has("max") && n > Integer.parseInt(r.get("max").getAsString())) {
						return false;
					}
				} catch (NumberFormatException e) {
					return false;
				}
			}
		}
		return true;
	}

	@SuppressWarnings("unchecked")
	private static <T extends Comparable<T>> String name(Property<T> prop, Comparable<?> value) {
		return prop.getName((T) value);
	}

	/** Vanilla's ItemPredicate, decoded once per JSON text; if that ever fails, items and count only. */
	static boolean item(@Nullable JsonObject p, ItemStack s, ClientLevel level) {
		if (p == null) {
			return true;
		}
		String key = p.toString();
		Optional<ItemPredicate> pred = ITEM_PREDICATES.computeIfAbsent(key, k -> {
			var r = ItemPredicate.CODEC.parse(level.registryAccess().createSerializationContext(JsonOps.INSTANCE), p);
			r.error().ifPresent(e -> warn("item predicate " + k + ": " + e.message()));
			return r.result();
		});
		if (pred.isPresent()) {
			return pred.get().test(s);
		}
		if (s.isEmpty()) {
			return false;
		}
		return (!p.has("items") || holder(p.get("items"), BuiltInRegistries.ITEM.wrapAsHolder(s.getItem()), Registries.ITEM)) && (!p.has("count") || range(p.get("count"), s.getCount()))
			&& !p.has("components") && !p.has("predicates");
	}

	private static boolean flags(JsonObject f, Entity e) {
		for (var en : f.entrySet()) {
			boolean want = en.getValue().getAsBoolean();
			boolean have = switch (en.getKey()) {
				case "is_baby" -> e instanceof LivingEntity l && l.isBaby();
				case "is_on_fire" -> e.isOnFire();
				case "is_sneaking" -> e.isCrouching();
				case "is_sprinting" -> e.isSprinting();
				case "is_swimming" -> e.isSwimming();
				case "is_on_ground" -> e.onGround();
				case "is_fall_flying" -> e instanceof LivingEntity l && l.isFallFlying();
				default -> {
					unknown("flag " + en.getKey());
					yield !want;
				}
			};
			if (have != want) {
				return false;
			}
		}
		return true;
	}

	private static boolean equipment(JsonObject p, Entity e, Ctx c) {
		if (!(e instanceof LivingEntity l)) {
			return false;
		}
		for (var en : p.entrySet()) {
			EquipmentSlot slot;
			try {
				slot = EquipmentSlot.byName(en.getKey());
			} catch (IllegalArgumentException ex) {
				return unknown("equipment slot " + en.getKey());
			}
			if (!item(en.getValue().getAsJsonObject(), l.getItemBySlot(slot), c.level)) {
				return false;
			}
		}
		return true;
	}

	/** DistancePredicate: each axis is the absolute difference; horizontal and absolute are straight-line. */
	static boolean distance(JsonObject p, Vec3 a, Vec3 b) {
		double dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
		return (!p.has("x") || range(p.get("x"), Math.abs(dx))) && (!p.has("y") || range(p.get("y"), Math.abs(dy)))
			&& (!p.has("z") || range(p.get("z"), Math.abs(dz)))
			&& (!p.has("horizontal") || range(p.get("horizontal"), Math.sqrt(dx * dx + dz * dz)))
			&& (!p.has("absolute") || range(p.get("absolute"), Math.sqrt(dx * dx + dy * dy + dz * dz)));
	}

	/** Entity components such as minecraft:cat/variant: the entity's value is a registry entry with that id. */
	private static boolean components(JsonObject p, Entity e) {
		for (var en : p.entrySet()) {
			DataComponentType<?> type = BuiltInRegistries.DATA_COMPONENT_TYPE.getValue(Identifier.parse(en.getKey()));
			if (type == null) {
				return unknown("component " + en.getKey());
			}
			Object have = e.get(type);
			if (have == null) {
				return false; // a wolf asked about a cat's variant: simply not a match
			}
			if (!(have instanceof Holder<?> h) || !en.getValue().isJsonPrimitive()) {
				return unknown("component value " + en.getKey());
			}
			if (!h.is(Identifier.parse(en.getValue().getAsString()))) {
				return false;
			}
		}
		return true;
	}

	/** DamageSourcePredicate: tags (each expected or not), direct_entity, source_entity, is_direct. */
	static boolean damageSource(@Nullable JsonObject p, @Nullable DamageSource s, Ctx c) {
		if (p == null) {
			return true;
		}
		if (s == null) {
			return false;
		}
		if (p.has("tags")) {
			for (JsonElement t : p.getAsJsonArray("tags")) {
				JsonObject o = t.getAsJsonObject();
				String id = o.get("id").getAsString();
				TagKey<net.minecraft.world.damagesource.DamageType> tag = TagKey.create(Registries.DAMAGE_TYPE, Identifier.parse(id.startsWith("#") ? id.substring(1) : id));
				if (s.is(tag) != o.get("expected").getAsBoolean()) {
					return false;
				}
			}
		}
		if (p.has("direct_entity") && !entity(obj(p, "direct_entity"), s.getDirectEntity(), c)) {
			return false;
		}
		if (p.has("source_entity") && !entity(obj(p, "source_entity"), s.getEntity(), c)) {
			return false;
		}
		return !p.has("is_direct") || p.get("is_direct").getAsBoolean() == s.isDirect();
	}

	/** DamagePredicate: dealt and taken amounts, blocked, the source entity and the damage type. */
	static boolean damage(@Nullable JsonObject p, DamageSource s, float dealt, float taken, boolean blocked, Ctx c) {
		if (p == null) {
			return true;
		}
		return (!p.has("dealt") || range(p.get("dealt"), dealt)) && (!p.has("taken") || range(p.get("taken"), taken))
			&& (!p.has("blocked") || p.get("blocked").getAsBoolean() == blocked)
			&& (!p.has("source_entity") || entity(obj(p, "source_entity"), s.getEntity(), c))
			&& (!p.has("type") || damageSource(obj(p, "type"), s, c));
	}

	/** An id, a #tag, or a list of either, against a registry entry. */
	static <T> boolean holder(JsonElement v, Holder<T> h, ResourceKey<? extends Registry<T>> registry) {
		if (v.isJsonArray()) {
			for (JsonElement x : v.getAsJsonArray()) {
				if (holder(x, h, registry)) {
					return true;
				}
			}
			return false;
		}
		String s = v.getAsString();
		return s.startsWith("#") ? h.is(TagKey.create(registry, Identifier.parse(s.substring(1)))) : h.is(Identifier.parse(s));
	}

	/** An id or a list of ids (a criterion's "recipes") containing this one. */
	static boolean holderId(JsonElement v, String id) {
		if (v.isJsonArray()) {
			for (JsonElement x : v.getAsJsonArray()) {
				if (holderId(x, id)) {
					return true;
				}
			}
			return false;
		}
		return Identifier.parse(v.getAsString()).equals(Identifier.parse(id));
	}

	/** MinMaxBounds: a plain number matches exactly; an object has min and/or max. */
	/**
	 * PlayerPredicate.matches' looking_at: the nearest entity (not a spectator) along a 100-block ray from the eyes, if
	 * there's a clear line to it. Only the mannequin looks with Motor's angles; anything else uses its own.
	 */
	static @Nullable Entity lookingAt(ClientLevel level, Entity who) {
		Vec3 from = who.getEyePosition();
		Vec3 view = who == Avatar.entity() ? Hands.look() : who.getViewVector(1f);
		Vec3 to = from.add(view.scale(100));
		var hit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(level, who, from, to,
			new net.minecraft.world.phys.AABB(from, to).inflate(1.0), x -> !x.isSpectator(), 0f);
		if (hit == null) {
			return null;
		}
		Entity e = hit.getEntity();
		return who instanceof net.minecraft.world.entity.LivingEntity l && !l.hasLineOfSight(e) ? null : e;
	}

	static boolean range(@Nullable JsonElement v, double x) {
		if (v == null) {
			return true;
		}
		if (v.isJsonPrimitive()) {
			return Math.abs(x - v.getAsDouble()) < 1e-9;
		}
		JsonObject o = v.getAsJsonObject();
		return (!o.has("min") || x >= o.get("min").getAsDouble()) && (!o.has("max") || x <= o.get("max").getAsDouble());
	}

	static @Nullable JsonObject obj(JsonObject o, String key) {
		return o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
	}

	private static double num(JsonObject o, String key) {
		return o.has(key) ? o.get(key).getAsDouble() : 0;
	}

	static String path(String id) {
		return id.startsWith("minecraft:") ? id.substring(10) : id;
	}

	/** Something these checks don't cover: fail closed, and say so once in the log. */
	private static boolean unknown(String what) {
		warn("no check for " + what);
		return false;
	}

	private static void warn(String what) {
		if (WARNED.add(what)) {
			Mc2pClient.LOG.warn("mc2p advancements: {}", what);
		}
	}
}
