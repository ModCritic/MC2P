package mc2p;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import mc2p.mixin.AbstractArrowAccessor;
import mc2p.mixin.LivingEntityAccessor;
import mc2p.mixin.MobAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.animal.turtle.Turtle;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.CrossbowAttackMob;
import net.minecraft.world.entity.monster.Endermite;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.Silverfish;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.entity.monster.illager.Illusioner;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sounds the server never sends this client. It sends a sound only to players within the sound's range
 * of it (PlayerList.broadcast, 16 blocks at normal volume), so once your player is that far from a mob
 * near the mannequin, the mob is silent here. Each tick this works out the sounds vanilla mobs near the
 * mannequin make, by vanilla's own rules: idle sounds, footsteps, hurt and death, a creeper's fuse and
 * shots. It hands them to Hearing as if heard, but only for sources within range of the mannequin and
 * out of range of your player, so a real sound and a worked-out one never both arrive. Nothing is played.
 */
public final class SoundSim {
	/** The farthest any of these sounds carries: a warden's footstep (volume 10, 160 blocks). */
	private static final double REACH = 160;
	private static final RandomSource RANDOM = RandomSource.create();
	/** Each mob's sound state, by entity id. */
	private static final Map<Integer, Voice> VOICES = new HashMap<>();
	/** Damage events waiting to see whether the hit killed. */
	private static final Map<Integer, Hurt> HURTS = new HashMap<>();
	/** Arrows already looked at, by entity id. */
	private static final Set<Integer> ARROWS = new HashSet<>();
	private static long tick;

	private SoundSim() {}

	/** What vanilla keeps per mob for its sounds; the server's own copy never reaches clients. */
	private static final class Voice {
		/** Mob.ambientSoundTime. */
		int ambient;
		/** Entity.moveDist and nextStep. */
		float moveDist, nextStep = 1f;
		@Nullable Vec3 last;
		/** The mob's tickCount when last looked at: a mob that didn't tick (a paused game) makes no sound. */
		int ticked = Integer.MIN_VALUE;
		long seen;

		Voice(Mob mob) {
			// Somewhere in the countdown, so mobs met together don't all speak at once.
			ambient = -RANDOM.nextInt(mob.getAmbientSoundInterval() + 1);
		}
	}

	private record Hurt(LivingEntity entity, DamageSource source, Vec3 at, long tick) {}

	/**
	 * Body.onDamageEvent: the server's damage event, which every client tracking the entity gets. Its hurt or
	 * death sound only goes to players nearby, so this keeps the event and picks the sound a little later.
	 */
	public static void onDamageEvent(LivingEntity e, DamageSource source) {
		Mannequin m = Avatar.entity();
		if (m == null || e == m || e == Minecraft.getInstance().player) {
			return;
		}
		// Mobs' zero-damage "notice me" poke: noticing makes no sound in vanilla.
		if (source.getEntity() == m && source.typeHolder().unwrapKey().map(k -> k.identifier().getPath().equals(Mobs.damageType)).orElse(false)) {
			return;
		}
		HURTS.put(e.getId(), new Hurt(e, source, e.position(), tick));
	}

	/** Each client tick, after the entities have ticked. */
	static void tick(Minecraft mc) {
		tick++;
		Mannequin m = Avatar.entity();
		ClientLevel level = mc.level;
		if (m == null || level == null || mc.player == null) {
			VOICES.clear();
			HURTS.clear();
			ARROWS.clear();
			return;
		}
		Vec3 at = m.position();
		for (Entity e : level.entitiesForRendering()) {
			if (e instanceof AbstractArrow a) {
				shot(a);
			} else if (e instanceof Mob mob && e.distanceToSqr(at) <= REACH * REACH) {
				Voice v = VOICES.computeIfAbsent(e.getId(), id -> new Voice(mob));
				v.seen = tick;
				if (v.ticked != e.tickCount) {
					v.ticked = e.tickCount;
					ambient(mob, v);
					steps(mob, v, level);
					if (mob instanceof Creeper c) {
						fuse(c);
					}
				}
			}
		}
		VOICES.values().removeIf(v -> v.seen != tick);
		if (tick % 20 == 0) {
			ARROWS.removeIf(id -> level.getEntity(id) == null);
		}
		HURTS.values().removeIf(SoundSim::hurt);
	}

	/** Mob.baseTick: each tick a living mob speaks with chance count/1000, its count rising from minus its interval. */
	private static void ambient(Mob mob, Voice v) {
		if (!mob.isAlive() || RANDOM.nextInt(1000) >= v.ambient++) {
			return;
		}
		v.ambient = -mob.getAmbientSoundInterval();
		// The playAmbientSound overrides: a breeze's is played on this client already (playLocalSound), a closed
		// shulker and an axolotl playing dead keep quiet, and a fox's screech is louder.
		if (mob instanceof Breeze || mob instanceof Shulker s && s.getClientPeekAmount(1f) == 0f || mob instanceof Axolotl a && a.isPlayingDead()) {
			return;
		}
		SoundEvent sound = ((MobAccessor) mob).mc2p$ambientSound();
		emit(mob, sound, sound == SoundEvents.FOX_SCREECH ? 2f : ((LivingEntityAccessor) mob).mc2p$soundVolume(), mob.position());
	}

	/**
	 * Entity.move: moveDist grows by 0.6 x the distance walked (climbing counts height too), and when it passes
	 * nextStep with something underfoot, the mob makes a step sound. Distances come from the positions this
	 * client sees, which trail the server's by a tick or two.
	 */
	private static void steps(Mob mob, Voice v, ClientLevel level) {
		Vec3 pos = mob.position(), last = v.last;
		v.last = pos;
		// Riders and the dying make no steps, nor mobs whose getMovementEmission has no sounds.
		if (last == null || mob.isPassenger() || mob.isDeadOrDying() || mob instanceof Silverfish || mob instanceof Endermite
				|| mob instanceof Guardian || mob instanceof Shulker || mob instanceof Breeze || mob instanceof Squid || mob instanceof Bat) {
			return;
		}
		Vec3 moved = pos.subtract(last);
		if (moved.horizontalDistanceSqr() > 16) {
			return; // a teleport, which never goes through move()
		}
		BlockPos supportPos = mob.getOnPos();
		BlockState support = level.getBlockState(supportPos);
		v.moveDist += (float) ((climbable(support) ? moved.length() : moved.horizontalDistance()) * 0.6F);
		if (!(v.moveDist > v.nextStep) || support.isAir()) {
			return;
		}
		// Entity.vibrationAndSoundEffectsFromBlock: the sound comes from the block at the legacy "on" position; footing on
		// it or on the supporting block moves the next step on, and so does water.
		BlockPos effectPos = mob.getOnPosLegacy();
		BlockState effect = level.getBlockState(effectPos);
		boolean sound = footing(mob, effect, moved);
		if (sound) {
			emit(mob, stepSound(mob, effect), mob instanceof Warden ? 10f : 0.15f, pos);
		}
		if (sound || !supportPos.equals(effectPos) && footing(mob, support, moved) || mob.isInWater()) {
			// Entity.nextStep and the overrides that change it.
			v.nextStep = mob instanceof Warden ? v.moveDist + 0.55f : mob instanceof Strider ? v.moveDist + 0.6f
				: mob instanceof Turtle ? v.moveDist + 0.15f : (int) v.moveDist + 1;
		}
	}

	private static boolean climbable(BlockState s) {
		return s.is(BlockTags.CLIMBABLE) || s.is(Blocks.POWDER_SNOW);
	}

	/** On the ground, climbing or crouching on the block, and not swimming. */
	private static boolean footing(Mob mob, BlockState s, Vec3 moved) {
		return !s.isAir() && (mob.onGround() || climbable(s) || mob.isCrouching() && moved.y == 0 || mob.isOnRails()) && !mob.isSwimming();
	}

	/**
	 * The mob's own step sound where one is named for it (entity.zombie.step), else the block's, as
	 * Entity.playStepSound plays. The mobs' playStepSound overrides use those names; nearly every step sound
	 * has the subtitle "Footsteps" either way.
	 */
	private static SoundEvent stepSound(Mob mob, BlockState s) {
		String type = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).getPath();
		SoundEvent own = BuiltInRegistries.SOUND_EVENT.getValue(Identifier.withDefaultNamespace("entity." + type + ".step"));
		return own != null ? own : s.getSounds(Minecraft.getInstance().level).stepSound().map(net.minecraft.core.Holder::value).orElse(null);
	}

	/**
	 * Creeper.tick plays the fuse when the swell direction is positive with the swell at 0. This client runs the
	 * same counter from the synced direction, so a swell that left 0 in the tick just run is the fuse.
	 */
	private static void fuse(Creeper c) {
		if (c.getSwelling(0f) == 0f && c.getSwelling(1f) > 0f) {
			emit(c, SoundEvents.CREEPER_PRIMED, 1f, c.position());
		}
	}

	/**
	 * A mob's shot plays at the shooter as the projectile spawns (AbstractSkeleton and Illusioner
	 * performRangedAttack, Drowned's trident, CrossbowItem.shootProjectile), so a new arrow next to a shooter is
	 * a shot. One first seen far from its owner (it flew into tracking range) or stuck in a block isn't.
	 */
	private static void shot(AbstractArrow a) {
		if (!ARROWS.add(a.getId())) {
			return;
		}
		Entity owner = a.getOwner();
		if (owner == null || owner.distanceToSqr(a) > 36 || ((AbstractArrowAccessor) a).mc2p$isInGround()) {
			return;
		}
		SoundEvent sound = owner instanceof AbstractSkeleton || owner instanceof Illusioner ? SoundEvents.SKELETON_SHOOT
			: owner instanceof Drowned && a instanceof ThrownTrident ? SoundEvents.DROWNED_SHOOT
			: owner instanceof CrossbowAttackMob ? SoundEvents.CROSSBOW_SHOOT : null;
		emit(owner, sound, 1f, owner.position());
	}

	/**
	 * LivingEntity.hurtServer: a hit that kills plays the death sound, any other the hurt sound, and
	 * Mob.playHurtSound restarts the idle countdown. The death event follows its damage event at once, so this
	 * waits 2 ticks to see which it was. True once done.
	 */
	private static boolean hurt(Hurt h) {
		if (tick - h.tick() < 2) {
			return false;
		}
		LivingEntity e = h.entity();
		LivingEntityAccessor voice = (LivingEntityAccessor) e;
		if (e.isDeadOrDying()) {
			emit(e, voice.mc2p$deathSound(), voice.mc2p$soundVolume(), h.at());
			return true;
		}
		Voice v = VOICES.get(e.getId());
		if (v != null && e instanceof Mob mob) {
			v.ambient = -mob.getAmbientSoundInterval();
		}
		if (h.source().is(net.minecraft.tags.DamageTypeTags.NO_HURT_SOUND)) {
			return true; // 26.4: LivingEntity.getHurtSoundForDamage plays nothing for these (the tag is empty in vanilla)
		}
		emit(e, voice.mc2p$hurtSound(h.source()), voice.mc2p$soundVolume(), h.at());
		return true;
	}

	/**
	 * Hands a sound to Hearing when the mannequin is within its range and your player isn't. Within range the
	 * server sends your player the real one, measured from the feet and strictly less (PlayerList.broadcast).
	 */
	private static void emit(Entity e, @Nullable SoundEvent sound, float volume, Vec3 src) {
		Mannequin m = Avatar.entity();
		Minecraft mc = Minecraft.getInstance();
		if (sound == null || m == null || mc.player == null || e.isSilent()) {
			return;
		}
		double range = sound.getRange(volume);
		if (src.distanceToSqr(m.position()) >= range * range || src.distanceToSqr(mc.player.position()) < range * range) {
			return;
		}
		// Without a subtitle the listener skips a sound too.
		WeighedSoundEvents events = mc.getSoundManager().getSoundEvent(sound.location());
		Component subtitle = events == null ? null : events.getSubtitle();
		if (subtitle != null) {
			Hearing.hear(sound.location(), subtitle, src, e.getSoundSource(), range);
		}
	}
}
