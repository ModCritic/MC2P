package mc2p;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.MobVisibility;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Hostile mobs pick targets by class and a mannequin isn't a player, so none would ever come for
 * Claude. When a hostile mob would pick the mannequin the way vanilla picks
 * a player (see tick), this hits it once for 0 "by" the mannequin; a mob turns on whoever hit it, so it
 * comes after Claude. This imitates the mob noticing, using positions the mob would know, not Claude's senses.
 * Neutral mobs, spiders in daylight and peaceful worlds are left alone, as they would be for you.
 */
public final class Mobs {
	public static boolean enabled = true;
	/** "drown" is the one damage type with no knockback (the no_impact tag); the probe checks it works. */
	public static String damageType = "drown";
	/** When each mob was last poked, in our ticks. */
	private static final Map<UUID, Long> POKED = new HashMap<>();
	/** When each mob could first have picked the mannequin, for the dev log's "after N ticks". */
	private static final Map<UUID, Long> ELIGIBLE_SINCE = new HashMap<>();
	private static final RandomSource RANDOM = RandomSource.create();
	private static final double MAX_RANGE = 64;
	private static long tick;

	private Mobs() {}

	private static final Map<Integer, String> LABELS = new HashMap<>();
	/** Labels whose mob died or left, and when: a number isn't handed out again for 60 s, so one log never names two mobs alike. */
	private static final Map<String, Long> RETIRED = new HashMap<>();

	/**
	* "zombie 2": a short name that stays with one mob while it lives, so Claude can tell which one a
	* look lists, a hit landed on, or a hit came from, the way a player keeps track of them. Each type
	* takes the lowest number no living mob of that type is using.
	*/
	static String label(Entity e) {
		String have = LABELS.get(e.getId());
		if (have != null) {
			return have;
		}
		var level = Minecraft.getInstance().level;
		long now = System.currentTimeMillis();
		LABELS.entrySet().removeIf(en -> {
			Entity x = level == null ? null : level.getEntity(en.getKey());
			if (x == null || !x.isAlive()) {
				RETIRED.put(en.getValue(), now);
				return true;
			}
			return false;
		});
		RETIRED.values().removeIf(t -> now - t > 60_000);
		String type = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
		int n = 1;
		while (LABELS.containsValue(type + " " + n) || RETIRED.containsKey(type + " " + n)) {
			n++;
		}
		LABELS.put(e.getId(), type + " " + n);
		return type + " " + n;
	}

	/** Hostile as the game marks it (Enemy), minus mobs that leave you alone until provoked. */
	static boolean hostile(Entity e) {
		return e instanceof net.minecraft.world.entity.monster.Enemy && e instanceof LivingEntity && e.isAlive() && !(e instanceof NeutralMob)
			&& !(e instanceof Spider s && s.getLightLevelDependentMagicValue() >= 0.5f)
			// Piglins leave alone a player wearing gold (PiglinAi.isWearingSafeArmor); brutes don't care.
			&& !(e instanceof net.minecraft.world.entity.monster.piglin.Piglin && Avatar.entity() != null
				&& net.minecraft.world.entity.monster.piglin.PiglinAi.isWearingSafeArmor(Avatar.entity()));
	}

	/**
	 * Every other tick, as a mob's full AI tick runs (Mob.serverAiStep), each hostile mob that isn't
	 * already chasing something rolls the way NearestAttackableTargetGoal does: 1 in 5 checks even
	 * look (randomInterval 10, halved by reducedTickDelay), so noticing takes 0.5 s on average and
	 * sometimes several. A look succeeds when TargetingConditions would let the mob pick the
	 * mannequin as a player: within its follow range times the mannequin's visibility, in line of
	 * sight, and nearer than any player the mob could pick instead (getNearestPlayer).
	 */
	/**
	 * Hearing: a hurt sound that came from a mob this poked in the last 1.5 s is the poke's, not a fight's. Vanilla
	 * noticing makes no sound; the 0-damage hit plays the mob's hurt sound (its damage event). Hands.markAction
	 * keeps only one mark, which Claude's mining and placing overwrite, so without this "Creeper hurts" got through
	 * with nobody hitting it (2026-11-30).
	 */
	static boolean pokeSound(net.minecraft.world.phys.Vec3 src, String soundId) {
		if (!soundId.contains(".hurt") || POKED.isEmpty()) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return false;
		}
		for (Entity e : mc.level.getEntities((Entity) null, new net.minecraft.world.phys.AABB(src, src).inflate(1.5), x -> POKED.containsKey(x.getUUID()))) {
			if (tick - POKED.get(e.getUUID()) < 30) {
				return true;
			}
		}
		return false;
	}

	/** Whether Mobs poked this mob within the last few ticks (its hurt cooldown then started from 0 damage). */
	static boolean pokedWithin(Entity e, int ticks) {
		Long last = POKED.get(e.getUUID());
		return last != null && tick - last <= ticks;
	}

	static void tick(Minecraft mc) {
		if (!enabled || ++tick % 2 != 0) {
			return;
		}
		Mannequin m = Avatar.entity();
		ClientLevel level = mc.level;
		if (m == null || level == null || m.isDeadOrDying() || Actions.creative() || level.getDifficulty() == Difficulty.PEACEFUL) {
			return;
		}
		// Every hostile mob, not only Monster subclasses: shulkers, ghasts, phantoms, slimes, magma cubes and hoglins are
		// Enemy mobs of other kinds, and a Monster-only search never lets them notice the mannequin (fixed 2026-12-02).
		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(MAX_RANGE), x -> x instanceof net.minecraft.world.entity.Mob && hostile(x))) {
			net.minecraft.world.entity.Mob mob = (net.minecraft.world.entity.Mob) e;
			if (e instanceof NeutralMob || e instanceof Spider s && s.getLightLevelDependentMagicValue() >= 0.5f
				|| e instanceof net.minecraft.world.entity.monster.piglin.Piglin && net.minecraft.world.entity.monster.piglin.PiglinAi.isWearingSafeArmor(m)) {
				continue; // piglins ignore a player wearing gold (PiglinAi.isWearingSafeArmor)
			}
			// Already after something: its attack goal sets this synced flag (MeleeAttackGoal, ZombieAttackGoal,
			// RangedBowAttackGoal), and a mob with a target doesn't search. The pause covers mobs whose goals
			// never set it, and the ticks before a fresh poke shows up in the flag.
			Long last = POKED.get(e.getUUID());
			if (mob.isAggressive() || last != null && tick - last < 100) {
				continue;
			}
			// A poke is a hurt, and a hurt animal falls out of love (Animal.hurtServer calls resetLove): a hoglin the
			// mannequin just fed would never breed. Vanilla's targeting hurts nothing, so one in love (InLove's 600
			// ticks from the feeding) is left alone.
			Long loved = MobUses.LOVED.get(e.getId());
			if (loved != null && System.currentTimeMillis() - loved < 30_000) {
				continue;
			}
			if (!canPick(mob, m, visibility(m, mob, Motor.sneak), level)) {
				ELIGIBLE_SINCE.remove(e.getUUID());
				continue;
			}
			ELIGIBLE_SINCE.putIfAbsent(e.getUUID(), tick);
			if (RANDOM.nextInt(5) != 0 || playerNearer(mob, m, level)) {
				continue;
			}
			long waited = tick - ELIGIBLE_SINCE.remove(e.getUUID());
			POKED.put(e.getUUID(), tick);
			if (Boolean.getBoolean("mc2p.dev")) {
				Mc2pClient.LOG.info(String.format(java.util.Locale.ROOT, "mobs: %s noticed the mannequin at %.1f blocks (range %.1f) after %d ticks in range",
					BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath(), e.distanceTo(m), followRange(mob), waited));
			}
			Hands.markAction(e.blockPosition()); // its hurt sound comes from this poke, not a fight: hearing leaves it out
			Avatar.send("damage " + e.getUUID() + " 0 minecraft:" + damageType + " by " + m.getUUID());
		}
		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(MAX_RANGE), x -> x instanceof net.minecraft.world.entity.monster.Enderman && x.isAlive())) {
			stare((net.minecraft.world.entity.monster.Enderman) e, m, level);
		}
		if (tick % 200 == 0) {
			POKED.keySet().removeIf(id -> level.getEntity(id) == null);
			ELIGIBLE_SINCE.keySet().removeIf(id -> level.getEntity(id) == null);
		}
	}

	/** The modifier that holds an enderman still while the mannequin stares at it, and the ones it's been sent for. */
	private static final net.minecraft.resources.Identifier FROZEN = net.minecraft.resources.Identifier.fromNamespaceAndPath("mc2p", "stared_at");
	private static final java.util.Set<UUID> FREEZING = new java.util.HashSet<>();

	/** Endermen being stared at by the mannequin: since when (Mobs ticks), and when each last played its stare sound. */
	private static final Map<UUID, Long> STARE_SINCE = new HashMap<>();
	private static final Map<UUID, Long> STARE_SOUND = new HashMap<>();

	/**
	 * Enderman.EndermanLookForPlayerGoal for the mannequin, which it only runs for players. Its search is a
	 * NearestAttackableTargetGoal (1 in 5 full AI ticks look) with a combat TargetingConditions over the follow range
	 * (64, times the looker's visibility, in line of sight) whose selector is isBeingStaredBy. When one finds the
	 * stare, setBeingStaredAt makes every client play the stare sound (Enderman.playStareSound, at most every 400
	 * ticks); after aggroTime, adjustedTickDelay(5) = 3 AI ticks (6 game ticks) of the stare going on, it takes the
	 * player as its target. Here that's the poke. Once angry and after the mannequin, being stared at from within 4
	 * blocks makes it teleport away (the goal's tick), and from within 16 it stands still while stared at
	 * (EndermanFreezeWhenLookedAt, which needs a Player target): a x0 movement speed modifier while the stare lasts.
	 */
	private static void stare(net.minecraft.world.entity.monster.Enderman e, Mannequin m, ClientLevel level) {
		UUID id = e.getUUID();
		boolean staring = staredBy(e, m, level);
		Long poked = POKED.get(id);
		boolean freeze = false;
		if (e.isCreepy() || poked != null && tick - poked < 100) {
			STARE_SINCE.remove(id);
			freeze = staring && poked != null && e.distanceToSqr(m) <= 256.0;
			if (staring && poked != null && e.distanceToSqr(m) < 16.0 && !e.isPassenger()) {
				teleportAway(e, level);
			}
		}
		// The client sees the modifier (movement speed syncs), so one left from before a restart is taken off too.
		boolean frozen = e.getAttribute(Attributes.MOVEMENT_SPEED) != null && e.getAttribute(Attributes.MOVEMENT_SPEED).getModifier(FROZEN) != null;
		if (freeze && !frozen && !FREEZING.contains(id)) {
			FREEZING.add(id);
			Avatar.send("attribute " + id + " minecraft:movement_speed modifier add " + FROZEN + " -1 add_multiplied_total");
		} else if (!freeze && (frozen || FREEZING.contains(id))) {
			FREEZING.remove(id);
			Avatar.send("attribute " + id + " minecraft:movement_speed modifier remove " + FROZEN);
		}
		if (e.isCreepy() || poked != null && tick - poked < 100) {
			return;
		}
		Long since = STARE_SINCE.get(id);
		if (since == null) {
			if (!staring || RANDOM.nextInt(5) != 0) {
				return;
			}
			STARE_SINCE.put(id, tick);
			Long played = STARE_SOUND.get(id);
			if (!e.isSilent() && (played == null || tick - played >= 400)) {
				STARE_SOUND.put(id, tick);
				Avatar.send(String.format(java.util.Locale.ROOT, "playsound minecraft:entity.enderman.stare hostile @a %.2f %.2f %.2f 2.5 1", e.getX(), e.getEyeY(), e.getZ()));
			}
			return;
		}
		if (!staring) {
			STARE_SINCE.remove(id); // canContinueToUse: the stare has to go on until it turns
			return;
		}
		if (tick - since >= 6) {
			STARE_SINCE.remove(id);
			POKED.put(id, tick);
			Hands.markAction(e.blockPosition());
			Avatar.send("damage " + id + " 0 minecraft:" + damageType + " by " + m.getUUID());
		}
	}

	/**
	 * Enderman.isBeingStaredBy: nothing in #gaze_disguise_equipment (a carved pumpkin) on the head, and
	 * LivingEntity.isLookingAtMe(player, 0.025, true, false, eyeY): the look within 1 - 0.025 / distance (as a dot
	 * product) of the line from the eyes to the enderman's eyes, that line not blocked by a block's collision shape.
	 * The look is Motor's, the eyes are where the server has them. Plus the goal's combat conditions (canPick).
	 */
	private static boolean staredBy(net.minecraft.world.entity.monster.Enderman e, Mannequin m, ClientLevel level) {
		if (m.getItemBySlot(EquipmentSlot.HEAD).is(net.minecraft.tags.ItemTags.GAZE_DISGUISE_EQUIPMENT)
				|| !canPick(e, m, visibility(m, e, Motor.sneak), level)) {
			return false;
		}
		Vec3 eye = Motor.serverPos(m).add(0, m.getEyeHeight(), 0);
		Vec3 to = new Vec3(e.getX(), e.getEyeY(), e.getZ());
		Vec3 dir = to.subtract(eye);
		double dist = dir.length();
		if (Hands.look().dot(dir.normalize()) <= 1.0 - 0.025 / dist) {
			return false;
		}
		return level.clip(new ClipContext(eye, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, m)).getType() == HitResult.Type.MISS;
	}

	/**
	 * Enderman.teleport(): one try at a random spot up to 32 blocks away each way (up and down too). LivingEntity.
	 * randomTeleport goes down from there to the first block in #entities_can_teleport_to and stands on it, unless that
	 * block is in #enderman_does_not_teleport_to, and only where it fits out of any liquid (checkPositionAndTeleport).
	 * The goal tries again every AI tick while stared at.
	 */
	private static void teleportAway(net.minecraft.world.entity.monster.Enderman e, ClientLevel level) {
		double x = e.getX() + (RANDOM.nextDouble() - 0.5) * 64.0, z = e.getZ() + (RANDOM.nextDouble() - 0.5) * 64.0;
		double y = e.getY() + RANDOM.nextInt(64) - 32;
		net.minecraft.core.BlockPos.MutableBlockPos p = net.minecraft.core.BlockPos.containing(x, y, z).mutable();
		if (!level.hasChunkAt(p)) {
			return;
		}
		net.minecraft.world.level.block.state.BlockState ground = null;
		while (p.getY() > level.getMinY()) {
			p.move(net.minecraft.core.Direction.DOWN);
			net.minecraft.world.level.block.state.BlockState st = level.getBlockState(p);
			if (st.is(net.minecraft.tags.BlockTags.ENTITIES_CAN_TELEPORT_TO)) {
				ground = st;
				break;
			}
			y--;
		}
		if (ground == null || ground.is(net.minecraft.tags.BlockTags.ENDERMAN_DOES_NOT_TELEPORT_TO)) {
			return;
		}
		net.minecraft.world.phys.AABB box = e.getBoundingBox().move(x - e.getX(), y - e.getY(), z - e.getZ());
		if (!level.noCollision(e, box) || level.containsAnyLiquid(box)) {
			return;
		}
		Vec3 from = e.position();
		Avatar.send(String.format(java.util.Locale.ROOT, "tp %s %.3f %.3f %.3f", e.getUUID(), x, y, z));
		Avatar.send(String.format(java.util.Locale.ROOT, "playsound minecraft:entity.enderman.teleport hostile @a %.2f %.2f %.2f", from.x, from.y, from.z));
		Avatar.send(String.format(java.util.Locale.ROOT, "playsound minecraft:entity.enderman.teleport hostile @a %.2f %.2f %.2f", x, y, z));
	}

	/**
	 * The mob's follow range. Mob.finalizeSpawn gives every mob a permanent triangle(0, 0.11485) bonus on
	 * the base; the client never learns the roll, so each mob draws its own from its UUID: the same
	 * spread, steady for that mob. (Zombies can also roll a leader bonus that depends on the local
	 * difficulty, which the client can't work out; it's left out.)
	 */
	static double followRange(LivingEntity mob) {
		java.util.Random r = new java.util.Random(mob.getUUID().getLeastSignificantBits() ^ mob.getUUID().getMostSignificantBits());
		double bonus = 0.11485 * (r.nextDouble() - r.nextDouble());
		return Math.min(MAX_RANGE, mob.getAttributeValue(Attributes.FOLLOW_RANGE) * (1 + bonus));
	}

	/** TargetingConditions.test for a combat search with line of sight, run on the client's copy of the world. */
	private static boolean canPick(net.minecraft.world.entity.Mob mob, LivingEntity target, double visibility, ClientLevel level) {
		double range = Math.max(followRange(mob) * visibility, 2.0);
		if (mob.distanceToSqr(target.getX(), target.getY(), target.getZ()) > range * range) {
			return false;
		}
		// Entity.hasLineOfSight: eye height to eye height, at most 128 blocks, blocks by their collision shape.
		Vec3 from = new Vec3(mob.getX(), mob.getEyeY(), mob.getZ()), to = new Vec3(target.getX(), target.getEyeY(), target.getZ());
		return to.distanceTo(from) <= 128
			&& level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mob)).getType() == HitResult.Type.MISS;
	}

	/** LivingEntity.getVisibilityPercent, which needs a ServerLevel, redone from what the client sees. */
	static double visibility(LivingEntity target, Entity looker, boolean crouching) {
		double v = crouching ? 0.8 : 1.0;
		if (target.isInvisible()) {
			v *= 0.7 * Math.max(0.1f, target.getArmorCoverPercentage());
		}
		for (EquipmentSlot slot : EquipmentSlot.VALUES) {
			ItemStack item = target.getItemBySlot(slot);
			MobVisibility mv = item.get(DataComponents.MOB_VISIBILITY);
			Equippable eq = item.get(DataComponents.EQUIPPABLE);
			if (mv != null && eq != null && slot == eq.slot() && mv.targetingEntityTypes().contains(looker.typeHolder())) {
				v *= mv.visibility(); // a worn head of the mob's own kind
			}
		}
		return Math.clamp(v, 0.0, 10.0);
	}

	/** /dev/mobcheck: each step of the noticing decision for every hostile mob near the mannequin. */
	static com.google.gson.JsonArray debug(Minecraft mc) {
		com.google.gson.JsonArray out = new com.google.gson.JsonArray();
		Mannequin m = Avatar.entity();
		ClientLevel level = mc.level;
		if (m == null || level == null) {
			return out;
		}
		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(MAX_RANGE), x -> x instanceof net.minecraft.world.entity.Mob && hostile(x))) {
			net.minecraft.world.entity.Mob mob = (net.minecraft.world.entity.Mob) e;
			com.google.gson.JsonObject o = new com.google.gson.JsonObject();
			o.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath());
			o.addProperty("dist", e.distanceTo(m));
			o.addProperty("followRange", followRange(mob));
			o.addProperty("visibility", visibility(m, mob, Motor.sneak));
			o.addProperty("aggressive", mob.isAggressive());
			o.addProperty("canPick", canPick(mob, m, visibility(m, mob, Motor.sneak), level));
			o.addProperty("playerNearer", playerNearer(mob, m, level));
			o.addProperty("poked", POKED.containsKey(e.getUUID()));
			out.add(o);
		}
		com.google.gson.JsonObject state = new com.google.gson.JsonObject();
		state.addProperty("creative", Actions.creative());
		state.addProperty("difficulty", level.getDifficulty().toString());
		state.addProperty("dead", m.isDeadOrDying());
		state.addProperty("enabled", enabled);
		out.add(state);
		return out;
	}

	/** True when a player the mob could pick is nearer to it than the mannequin; vanilla's AI goes for that player itself. */
	private static boolean playerNearer(net.minecraft.world.entity.Mob mob, Mannequin m, ClientLevel level) {
		Vec3 eye = new Vec3(mob.getX(), mob.getEyeY(), mob.getZ());
		double mine = m.distanceToSqr(eye);
		for (Player p : level.players()) {
			if (!p.isSpectator() && !p.isCreative() && p.isAlive() && p.distanceToSqr(eye) < mine
					&& canPick(mob, p, visibility(p, mob, p.isDiscrete()), level)) {
				return true;
			}
		}
		return false;
	}
}
