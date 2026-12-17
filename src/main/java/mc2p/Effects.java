package mc2p;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.dolphin.Dolphin;
import net.minecraft.world.entity.animal.nautilus.AbstractNautilus;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Effects vanilla gives only to players. When vanilla would give a player standing there the effect, the mod gives it
 * to the mannequin with /effect. Each copies its vanilla rule:
 * - a beacon's powers every 80 ticks within levels x 10 + 10 across and all the way up (BeaconBlockEntity.applyEffects);
 * - a conduit's power every 40 ticks within its range, in water or rain (ConduitBlockEntity.applyEffects);
 * - an elder guardian's mining fatigue III every 1200 ticks within 50 blocks (ElderGuardian.customServerAiStep);
 * - a warden's darkness every 120 ticks within 20 blocks (Warden.customServerAiStep, applyDarknessAround);
 * - a dolphin's grace while swimming with it, the nearest player-like swimmer within 10 (DolphinSwimWithPlayerGoal);
 * - a nautilus's breath while riding one (AbstractNautilus.applyEffects);
 * - an axolotl's regeneration when the mannequin finishes off a mob the axolotl was fighting (Axolotl.onStopAttacking),
 *   with the axolotl as the source of effects_changed (The Healing Power of Friendship!).
 * The server can't say when one of these mobs' own clocks tick, so each is timed from the client's game time.
 */
final class Effects {
	private static final RandomSource RAND = RandomSource.create();
	private static final Map<String, Long> NEXT = new HashMap<>();
	/** Sources that already said so once (an event the first time each reaches the mannequin). */
	private static final Set<String> TOLD = new HashSet<>();
	private static Dolphin swimmingWith;

	private Effects() {}

	private static void give(Mannequin m, String effect, int ticks, int amplifier, boolean hideParticles) {
		Avatar.send(String.format(Locale.ROOT, "effect give %s minecraft:%s %d %d %s", m.getUUID(), effect, (ticks + 19) / 20, amplifier, hideParticles));
	}

	private static void tell(String key, String text) {
		if (TOLD.add(key)) {
			Events.add(text, null);
		}
	}

	/** Every so many game ticks per key, counted from when the key was first asked about. */
	private static boolean every(String key, long now, long period, long phase) {
		Long next = NEXT.get(key);
		if (next == null) {
			long first = now + Math.floorMod(phase - now, period);
			NEXT.put(key, first);
			next = first;
		}
		if (now >= next) {
			NEXT.put(key, next + period * Math.max(1, (now - next) / period + 1));
			return true;
		}
		return false;
	}

	static void tick(Minecraft mc) {
		Mannequin m = Avatar.entity();
		ClientLevel level = mc.level;
		if (m == null || level == null || !m.isAlive()) {
			return;
		}
		long now = level.getGameTime();
		BlockPos c = m.blockPosition();

		// Beacons: BeaconBlockEntity.tick every 80 game ticks; its powers come with its update tag. Conduits: every 40,
		// active (16 frame blocks or more, ConduitBlockEntity.updateShape), within frames / 7 x 16 blocks, in water or rain.
		boolean beacons = every("beacons", now, 80, 0), conduits = every("conduits", now, 40, 0) && m.isInWaterOrRain();
		if (beacons || conduits) {
			for (var be : blockEntitiesNear(level, c, 4)) {
				BlockPos p = be.getBlockPos();
				if (beacons && be instanceof BeaconBlockEntity beacon) {
					beacon(level, m, p, beacon);
				}
				if (conduits && be instanceof ConduitBlockEntity conduit) {
					var frame = ((mc2p.mixin.ConduitBlockEntityAccessor) conduit).mc2p$effectBlocks();
					int range = frame.size() / 7 * 16;
					if (frame.size() >= 16 && p.closerThan(m.blockPosition(), range)) {
						give(m, "conduit_power", 260, 0, false);
						tell("conduit " + p.toShortString(), "the conduit's power reaches you");
					}
				}
			}
		}

		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(50))) {
			// MobEffectUtil.addEffectToPlayersAround: within the radius of the mob, survival players (as the mannequin is).
			if (e instanceof ElderGuardian g && g.isAlive() && e.position().closerThan(m.position(), 50) && every("elder " + e.getId(), now, 1200, e.getId())) {
				give(m, "mining_fatigue", 6000, 2, false);
				tell("elder", "an elder guardian's curse slows your mining (mining fatigue III)");
			}
			if (e instanceof Warden w && w.isAlive() && e.position().closerThan(m.position(), 20) && every("warden " + e.getId(), now, 120, e.getId())) {
				give(m, "darkness", 260, 0, true);
				tell("warden", "darkness pulses from the warden");
			}
		}

		// DolphinSwimWithPlayerGoal: the nearest player within 10 of a dolphin, swimming (sprinting in water), and not
		// its target; grace at the start, then 1 in 6 each tick while it swims, until 16 apart.
		boolean swimming = Motor.sprintingNow && m.isInWater();
		if (swimmingWith != null && (!swimming || !swimmingWith.isAlive() || swimmingWith.distanceToSqr(m) >= 256)) {
			swimmingWith = null;
		}
		if (swimming && swimmingWith == null) {
			for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(10), x -> x instanceof Dolphin)) {
				Player p = level.getNearestPlayer(e, 10);
				if (e.distanceTo(m) <= 10 && (p == null || p.isSpectator() || p.distanceTo(e) > e.distanceTo(m))) {
					swimmingWith = (Dolphin) e;
					give(m, "dolphins_grace", 100, 0, false);
					tell("dolphin", "a dolphin swims with you (dolphin's grace)");
					break;
				}
			}
		} else if (swimmingWith != null && RAND.nextInt(6) == 0) {
			give(m, "dolphins_grace", 100, 0, false);
		}

		if (every("omens", now, 20, 0)) {
			omens(level, m);
		}

		// AbstractNautilus.applyEffects: whoever rides it breathes, refreshed every 40 game ticks.
		if (m.getVehicle() instanceof AbstractNautilus && (every("nautilus", now, 40, 0) || !Travel.hasEffect("minecraft:breath_of_the_nautilus"))) {
			give(m, "breath_of_the_nautilus", 60, 0, true);
		}
	}

	/**
	 * Bad Omen's two turns, every 20 ticks as the trial spawner detects (TrialSpawnerStateData.tryDetectPlayers):
	 * - a trial spawner that isn't ominous, within its 14 blocks (the config's default) and with a clear line from its
	 *   middle to the eyes (PlayerDetector.inLineOfSight), turns Bad Omen into Trial Omen for 18000 ticks a level and
	 *   becomes ominous (TrialSpawner.applyOminous only changes the block state, and /setblock to the same block keeps
	 *   its block entity; the mobs it already spawned aren't cleared, as vanilla does);
	 * - in a village, Bad Omen turns into Raid Omen for 600 ticks (BadOmenMobEffect.applyEffectTick). Whether a place
	 *   is a village is the server's (village POIs a villager has claimed, within one section): Village reads the
	 *   claims from the villagers nearby. When Raid Omen runs out, a raid comes only for a player.
	 */
	private static void omens(ClientLevel level, Mannequin m) {
		boolean bad = Travel.hasEffect("minecraft:bad_omen"), trial = Travel.hasEffect("minecraft:trial_omen");
		if (!bad && !trial || level.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL) {
			return;
		}
		for (var be : blockEntitiesNear(level, m.blockPosition(), 1)) {
			BlockPos p = be.getBlockPos();
			var s = level.getBlockState(p);
			if (!(be instanceof net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity) || s.getValue(net.minecraft.world.level.block.TrialSpawnerBlock.OMINOUS)
					|| !m.blockPosition().closerThan(p, 14)) {
				continue;
			}
			var eye = m.getEyePosition();
			var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, Vec3.atCenterOf(p), net.minecraft.world.level.ClipContext.Block.VISUAL,
				net.minecraft.world.level.ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
			if (!hit.getBlockPos().equals(p) && hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
				continue;
			}
			if (!trial) {
				int level0 = Travel.effectAmp("minecraft:bad_omen") + 1;
				Avatar.send("effect clear " + m.getUUID() + " minecraft:bad_omen");
				give(m, "trial_omen", 18000 * level0, 0, false);
				Events.add("the trial spawner sees your Bad Omen: it's Trial Omen now, and the spawner turns ominous", null);
			}
			Avatar.send("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " "
				+ net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(s.setValue(net.minecraft.world.level.block.TrialSpawnerBlock.OMINOUS, true)));
			Avatar.send(String.format(Locale.ROOT, "playsound minecraft:block.trial_spawner.ominous_activate block @a %d %d %d", p.getX(), p.getY(), p.getZ()));
			return;
		}
		if (bad) {
			Village.refresh(level, m);
		}
		if (bad && Village.isVillage(level, m.blockPosition())) {
			int amp = Travel.effectAmp("minecraft:bad_omen");
			Avatar.send("effect clear " + m.getUUID() + " minecraft:bad_omen");
			give(m, "raid_omen", 600, amp, false);
			Events.add("your Bad Omen turned into Raid Omen here in the village (a raid only comes for a player, so it ends without one)", null);
		}
	}

	/** BeaconBlockEntity.applyEffects for one beacon. */
	private static void beacon(ClientLevel level, Mannequin m, BlockPos p, BeaconBlockEntity beacon) {
		int levels = level.canSeeSky(p.above()) ? Wither.levels(level, p) : 0;
		var tag = beacon.saveCustomOnly(level.registryAccess());
		String primary = tag.getStringOr("primary_effect", "").replace("minecraft:", ""), secondary = tag.getStringOr("secondary_effect", "").replace("minecraft:", "");
		if (levels == 0 || primary.isEmpty()) {
			return;
		}
		double range = levels * 10 + 10;
		if (!new AABB(p).inflate(range).expandTowards(0, level.getHeight(), 0).intersects(m.getBoundingBox())) {
			return;
		}
		int ticks = (9 + levels * 2) * 20;
		give(m, primary, ticks, levels >= 4 && primary.equals(secondary) ? 1 : 0, false);
		if (levels >= 4 && !secondary.isEmpty() && !primary.equals(secondary)) {
			give(m, secondary, ticks, 0, false);
		}
		tell("beacon " + p.toShortString(), "the beacon's power reaches you (" + primary.replace('_', ' ') + ")");
	}

	/** The block entities in loaded chunks within so many chunks of here. */
	static java.util.List<net.minecraft.world.level.block.entity.BlockEntity> blockEntitiesNear(ClientLevel level, BlockPos c, int chunks) {
		java.util.List<net.minecraft.world.level.block.entity.BlockEntity> out = new java.util.ArrayList<>();
		int cx = c.getX() >> 4, cz = c.getZ() >> 4;
		for (int x = cx - chunks; x <= cx + chunks; x++) {
			for (int z = cz - chunks; z <= cz + chunks; z++) {
				var chunk = level.getChunkSource().getChunk(x, z, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
				if (chunk != null) {
					out.addAll(chunk.getBlockEntities().values());
				}
			}
		}
		return out;
	}

	/**
	 * Body.creditKills: the mannequin dealt the last damage to a mob that died. Axolotl.onStopAttacking: an axolotl
	 * that was fighting it gives whoever finished it off regeneration (100 ticks more, up to 2400, unless 2400 or more
	 * are left) and takes away mining fatigue, if they're within 20 blocks of the axolotl. The client can't see an
	 * axolotl's attack target, so it counts an axolotl within the attackables sensor's 8 blocks of a mob it hunts or
	 * always attacks (EntityTypeTags.AXOLOTL_HUNT_TARGETS, AXOLOTL_ALWAYS_HOSTILES).
	 */
	static void killed(LivingEntity dead) {
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		if (m == null || level == null || !(dead.typeHolder().is(EntityTypeTags.AXOLOTL_HUNT_TARGETS) || dead.typeHolder().is(EntityTypeTags.AXOLOTL_ALWAYS_HOSTILES))) {
			return;
		}
		for (Entity e : level.getEntities(dead, dead.getBoundingBox().inflate(8), x -> x instanceof Axolotl a && a.isAlive() && !a.isPlayingDead())) {
			if (e.getBoundingBox().inflate(20).intersects(m.getBoundingBox())) {
				int left = Travel.effectTicks("minecraft:regeneration");
				if (left <= 2399) {
					give(m, "regeneration", Math.min(2400, 100 + left), 0, false);
				}
				Avatar.send("effect clear " + m.getUUID() + " minecraft:mining_fatigue");
				Events.add("the axolotl you fought beside heals you (regeneration)", null);
				Advancements.effectsChangedBy(e);
				return;
			}
		}
	}
}
