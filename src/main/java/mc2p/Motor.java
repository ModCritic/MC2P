package mc2p;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;

/**
 * Turns "keys held" into per-tick vanilla commands for the mannequin.
 *
 * The server does the physics: a non-immovable Mannequin runs LivingEntity.travel(), which moves
 * the entity by its current deltaMovement and only then applies gravity and friction
 * (LivingEntity.travelInAir). So each tick we write the horizontal velocity a player would
 * have after adding its input acceleration, and the server handles collision, step-up, gravity,
 * water and knockback. Only X and Z are written, as separate list elements, so the server's own
 * vertical velocity (gravity, jumps) is never overwritten.
 *
 * The formulas are the vanilla player's: sprint x1.3, input x0.98, ground acceleration speed * 0.216 / friction^3,
 * air acceleration 0.02 (0.026 sprinting), sprint-jump boost 0.2. The values a player's attributes would hold
 * (movement_speed 0.1, sneaking_speed 0.3, jump_strength 0.42, water_movement_efficiency 0, with whatever the
 * mannequin's enchantments and effects change) come from {@link Stats}.
 * In water and lava the server's own slowdown (LivingEntity.travelInWater 0.8, travelInLava 0.5) is what the
 * estimate keeps; the air's 0.91 there would overwrite the server's, and the mannequin would swim about twice as
 * fast as a player (fixed 2026-12-02).
 */
public final class Motor {
	public static boolean forward, back, left, right, sprint, sneak;
	/**
	 * Sneak switched on ([sneakOn]), as with vanilla's "Sneak: Toggle" setting: it stays down through turns, waits and
	 * whole chains until it's switched off, the mannequin takes off, or it's a new body (2026-12-22).
	 */
	public static boolean sneakLocked;
	/** The jump key held: rising while flying (a one-tick press is jumpRequested). */
	public static boolean up;
	/** While right click is held on an item: vanilla scales movement by the item's USE_EFFECTS speed (0.2 for most) and stops sprinting. */
	public static float useSpeed = 1f;
	public static boolean useCanSprint = true;
	private static boolean jumpRequested;

	private static float yaw, pitch;          // where the mannequin is told to look now
	private static float targetYaw, targetPitch;
	private static float sentYaw = Float.NaN, sentPitch = Float.NaN;
	private static double vx, vz;             // our estimate of the server's stored horizontal velocity
	private static double movedX, movedZ;     // the last tick's move (movement())
	private static String sentPose = "";
	/** The Invulnerable tag last sent: on in creative. Null after a reset, so it's sent again. */
	private static Boolean sentInvulnerable;
	/** Swimming (Player.isSwimming), and the estimate of the server's vertical speed it steers. */
	private static boolean swimming;
	private static double vy, lastServerY = Double.NaN;
	/** Jump was held in water or lava last tick: it rises, and hops out at a rim (LivingEntity.aiStep, jumpOutOfFluid). */
	public static boolean fluidJump;
	/** vy is this body's speed as worked out here since its last rise by jump, through the air too. */
	private static boolean vyKnown;

	/** How deep the feet are in a fluid with the body at the server's position (EntityFluidInteraction's height). */
	private static double depthAt(Mannequin m, net.minecraft.world.phys.AABB body, net.minecraft.tags.TagKey<net.minecraft.world.level.material.Fluid> tag) {
		double top = body.minY;
		net.minecraft.world.phys.AABB b = body.deflate(0.001);
		for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(b.minX, b.minY, b.minZ), BlockPos.containing(b.maxX, b.maxY, b.maxZ))) {
			var fluid = m.level().getFluidState(p);
			if (fluid.typeHolder().is(tag)) {
				top = Math.max(top, p.getY() + fluid.getHeight(m.level(), p));
			}
		}
		return top - body.minY;
	}
	private static long jumpCooldownUntilTick;
	/**
	 * A jump was sent and hasn't been seen to land. The client's onGround stays true until the server's answer comes back,
	 * and a quiet sneak step in that time (/tp to the old height; TeleportCommand.java:259 zeroes the vertical motion)
	 * cancelled the jump: sneak and jump together never left the ground (2026-12-18).
	 */
	private static boolean jumping, jumpSeen;
	/** The last tick's sneak was held back by an edge. */
	static boolean atEdge;
	private static long jumpedAt;
	private static long tick;

	/**
	 * Ticks between sending a command and seeing its effect in a position packet. Starts at the
	 * singleplayer value and recalibrates itself after every move that ends normally (see
	 * Actions.calibrate), so it adapts to a remote server's real round trip.
	 */
	public static double latencyTicks = 1.0;

	/** Degrees per tick a turn moves. 18 deg/tick is 360 deg/s, a quick but human mouse flick. */
	public static float turnSpeed = 18f;

	private Motor() {}

	public static void reset(float newYaw, float newPitch) {
		forward = back = left = right = sprint = sneak = sneakLocked = false;
		jumpRequested = false;
		yaw = targetYaw = newYaw;
		pitch = targetPitch = newPitch;
		sentYaw = sentPitch = Float.NaN;
		vx = vz = 0;
		movedX = movedZ = 0;
		sentPose = "";
		creepTo = null;
		jumping = false;
		sentInvulnerable = null;
		swimming = false;
		fluidJump = false;
		vyKnown = false;
		flying = false;
		up = false;
	}

	public static void releaseAll() {
		forward = back = left = right = sprint = up = false;
		sneak = sneakLocked;
		jumpRequested = false;
	}

	/** Our estimate of the horizontal velocity left after ground friction: the Motion the mannequin keeps between ticks. */
	public static Vec3 velocity() {
		return new Vec3(vx, 0, vz);
	}

	/**
	 * How far the mannequin moved across in its last tick: a player's getKnownMovement and getKnownSpeed
	 * (ServerPlayer.java:2233, lastKnownClientMovement), which thrown things inherit and a spear charge measures. At a
	 * steady sprint this is 0.29 a tick (5.7 blocks a second) where velocity() says 0.16: friction comes after the move.
	 */
	public static Vec3 movement() {
		return new Vec3(movedX, 0, movedZ);
	}

	/** Quiet sneaking: where the last /tp step put the mannequin (null while it walks by Motion). */
	private static @org.jspecify.annotations.Nullable Vec3 quietPos;
	private static double quietDist, quietNextStep;

	/**
	 * Sneaking on the ground. A sneaking player's steps make no vibration a sculk sensor or warden acts on
	 * (VibrationSystem.User.isValidVibration ignores IGNORE_VIBRATIONS_SNEAKING events from an entity that's stepping
	 * carefully, i.e. holding shift), but the mannequin's sneak is only a pose: no command sets the shift flag, so its
	 * steps by Motion (Entity.move's STEP event) set sensors off. So a sneak moves it by /tp instead, which makes no
	 * game event (TeleportCommand), the same distance a tick and stopped by the same blocks (Entity.collideBoundingBox
	 * on the client). Each block walked is a step: Quiet.step does what the listeners would.
	 */
	private static Vec3 quietStep(Mannequin m, String target, double mx, double mz) {
		Vec3 server = serverPos(m);
		if (quietPos == null || quietPos.distanceTo(server) > 1.0 && tick % 10 == 0) {
			if (quietPos == null) {
				// From here the server mustn't move it across by itself: whatever Motion it had would step it.
				Avatar.send("data modify entity " + target + " Motion[0] set value 0d");
				Avatar.send("data modify entity " + target + " Motion[2] set value 0d");
			}
			quietPos = server; // starting, or pushed away from where it was sent (a mob, water): from where it is
		}
		var level = m.level();
		net.minecraft.world.phys.AABB box = m.getBoundingBox().move(quietPos.subtract(m.position()));
		Vec3 allowed = net.minecraft.world.entity.Entity.collideBoundingBox(m, new Vec3(mx, 0, mz), box, level, java.util.List.of());
		if (allowed.horizontalDistanceSqr() < 1.0E-8) {
			return Vec3.ZERO;
		}
		quietPos = quietPos.add(allowed.x, 0, allowed.z);
		Avatar.send(String.format(java.util.Locale.ROOT, "tp %s %.4f %.4f %.4f", target, quietPos.x, quietPos.y, quietPos.z));
		quietDist += allowed.horizontalDistance();
		if (quietDist > quietNextStep) {
			quietNextStep = (int) quietDist + 1; // Entity.nextStep
			Quiet.step(m, quietPos);
		}
		return allowed;
	}

	/** Where Parkour wants the feet: sneaked to exactly, one careful step a tick; null once there. */
	static @org.jspecify.annotations.Nullable Vec3 creepTo;
	/** Why it can't get there. */
	static @org.jspecify.annotations.Nullable String creepBlocked;

	/** A plan's facing for this tick (its turns are within turnSpeed already). */
	static void setYaw(float y) {
		yaw = targetYaw = y;
	}

	/**
	 * One sneaking step toward creepTo, by /tp like quietStep, but following the floor: up to 0.6 up or down, as legs do
	 * (Entity.maxUpStep). It never goes where there's no floor within that.
	 */
	private static void creep(Mannequin m, String target) {
		Vec3 at = quietPos != null ? quietPos : serverPos(m);
		if (quietPos == null) {
			Avatar.send("data modify entity " + target + " Motion[0] set value 0d");
			Avatar.send("data modify entity " + target + " Motion[2] set value 0d");
		}
		double dx = creepTo.x - at.x, dz = creepTo.z - at.z, left = Math.hypot(dx, dz);
		double most = Stats.value(Attributes.MOVEMENT_SPEED) * Stats.value(Attributes.SNEAKING_SPEED) * 0.98 / (1 - 0.6 * 0.91);
		if (left > most) {
			dx *= most / left;
			dz *= most / left;
		}
		double x = at.x + dx, z = at.z + dz, w = 0.3 - 1.0E-5;
		var level = m.level();
		double floor = Double.NEGATIVE_INFINITY;
		for (var shape : level.getBlockCollisions(m, new net.minecraft.world.phys.AABB(x - w, at.y - 0.6 - 1.0E-5, z - w, x + w, at.y + 0.6 + 1.0E-5, z + w))) {
			double t = shape.max(net.minecraft.core.Direction.Axis.Y);
			if (t <= at.y + 0.6 + 1.0E-5) {
				floor = Math.max(floor, t);
			}
		}
		if (floor == Double.NEGATIVE_INFINITY) {
			creepBlocked = "no floor on the way";
		} else if (!level.noCollision(m, new net.minecraft.world.phys.AABB(x - w, floor + 1.0E-4, z - w, x + w, floor + 1.5, z + w))) {
			creepBlocked = "something is in the way";
		}
		if (creepBlocked != null) {
			creepTo = null;
			return;
		}
		quietPos = new Vec3(x, floor, z);
		Avatar.send(String.format(java.util.Locale.ROOT, "tp %s %.5f %.5f %.5f", target, x, floor, z));
		double moved = Math.hypot(dx, dz);
		movedX = dx;
		movedZ = dz;
		quietDist += moved;
		if (quietDist > quietNextStep) {
			quietNextStep = (int) quietDist + 1;
			Quiet.step(m, quietPos);
		}
		if (left <= most) {
			creepTo = null;
		}
	}

	/** Riding: the boat turned under the mannequin, which turns with it (AbstractBoat.positionRider). */
	public static void shiftYaw(float d) {
		yaw += d;
		targetYaw += d;
	}

	/** After a teleport (an ender pearl) the old velocity estimate means nothing. */
	public static void zeroVelocity() {
		vx = vz = 0;
		movedX = movedZ = 0;
	}

	/** Stops a turn where it is, like letting go of the mouse. */
	public static void holdStill() {
		targetYaw = yaw;
		targetPitch = pitch;
	}

	public static void turn(float dYaw, float dPitch) {
		targetYaw += dYaw;
		targetPitch = Math.clamp(targetPitch + dPitch, -90f, 90f);
	}

	/** Turns toward an absolute yaw/pitch by the shortest way round. */
	public static void turnTo(float yawTo, float pitchTo) {
		targetYaw = yawTo + 360f * Math.round((yaw - yawTo) / 360f);
		targetPitch = Math.clamp(pitchTo, -90f, 90f);
	}

	/** One axis of turnTo, leaving the other's target alone, so "[face east] + [pitch] 60" can run together. */
	public static void turnToYaw(float yawTo) {
		targetYaw = yawTo + 360f * Math.round((yaw - yawTo) / 360f);
	}

	public static void turnToPitch(float pitchTo) {
		targetPitch = Math.clamp(pitchTo, -90f, 90f);
	}

	/** Sprinting on the last tick: what Player.attack's isSprinting() checks for a sprint hit. */
	public static boolean sprintingNow;

	/** Player.causeExtraKnockback: a sprint hit slows the attacker to 0.6 and ends the sprint (held, it starts again). */
	/**
	 * A push (vanilla addDeltaMovement, as Lunge's apply_impulse or Riptide's push does): added to the velocity estimate
	 * and sent at once, so walking carries it on and the estimate's friction wears it off as the server's does.
	 * A vertical part is set as it is: the client doesn't know the server's vertical speed.
	 */
	public static void push(double dx, double dy, double dz) {
		UUID id = Avatar.uuid();
		if (id == null) {
			return;
		}
		vx += dx;
		vz += dz;
		Avatar.send("data modify entity " + id + " Motion[0] set value " + Avatar.fmt(vx) + "d");
		Avatar.send("data modify entity " + id + " Motion[2] set value " + Avatar.fmt(vz) + "d");
		if (dy != 0) {
			Avatar.send("data modify entity " + id + " Motion[1] set value " + Avatar.fmt(dy) + "d");
		}
	}

	/** The velocity estimate scaled, and sent (a Riptide spin turning around at 0.2 when it hits something). */
	public static void scaleVelocity(double f) {
		push(vx * (f - 1), 0, vz * (f - 1));
	}

	public static void knockbackHitSlowdown() {
		vx *= 0.6;
		vz *= 0.6;
		sprintingNow = false;
	}

	/** Player.maybeBackOffFromEdge (Player.java:869-917): shorten the move in 0.05 steps until there is ground below. */
	private static double[] backOffFromEdge(Mannequin m, double dx, double dz) {
		double down = m.maxUpStep();
		// The client sees the server's position latencyTicks late, and moves already sent land meanwhile: check the box
		// where it will be by then, plus a little, or it walks off before the check sees the edge (tested 2026-11-30).
		double ahead = latencyTicks + 2.5; // plus the glide after it (about 1.2 ticks of movement on ground friction)
		Vec3 from = quietPos != null ? quietPos : serverPos(m);
		if (quietPos != null) {
			ahead = 1.2; // quiet steps go exactly where they're sent: only the glide after
		}
		net.minecraft.world.phys.AABB box = m.getBoundingBox().move(from.subtract(m.position()))
			.move(dx * ahead + Math.signum(dx) * 0.03, 0, dz * ahead + Math.signum(dz) * 0.03);
		double sx = Math.signum(dx) * 0.05, sz = Math.signum(dz) * 0.05;
		while (dx != 0 && canFall(m, box, dx, 0, down)) {
			if (Math.abs(dx) <= 0.05) { dx = 0; break; }
			dx -= sx;
		}
		while (dz != 0 && canFall(m, box, 0, dz, down)) {
			if (Math.abs(dz) <= 0.05) { dz = 0; break; }
			dz -= sz;
		}
		while (dx != 0 && dz != 0 && canFall(m, box, dx, dz, down)) {
			dx = Math.abs(dx) <= 0.05 ? 0 : dx - sx;
			dz = Math.abs(dz) <= 0.05 ? 0 : dz - sz;
		}
		return new double[] {dx, dz};
	}

	/** Player.canFallAtLeast: nothing to stand on within that height under the moved box. */
	private static boolean canFall(Mannequin m, net.minecraft.world.phys.AABB b, double dx, double dz, double h) {
		return m.level().noCollision(m, new net.minecraft.world.phys.AABB(b.minX + 1.0E-7 + dx, b.minY - h - 1.0E-7, b.minZ + 1.0E-7 + dz,
			b.maxX - 1.0E-7 + dx, b.minY, b.maxZ - 1.0E-7 + dz));
	}

	public static boolean turnDone() {
		return Math.abs(targetYaw - yaw) < 0.01f && Math.abs(targetPitch - pitch) < 0.01f;
	}

	public static void requestJump() {
		jumpRequested = true;
	}

	public static boolean jumpPending() {
		return jumpRequested;
	}

	public static float yaw() {
		return yaw;
	}

	public static float pitch() {
		return pitch;
	}

	public static double horizontalSpeed() {
		return Math.sqrt(vx * vx + vz * vz);
	}

	/**
	 * Where the server last said the mannequin is. The rendered client position lags ~3 ticks behind,
	 * and the interpolation target adds predicted movement on top, so neither is right. Every
	 * move/sync packet sets the position codec's base to the exact server position, and
	 * delta(p) is p - base.
	 */
	public static Vec3 serverPos(Mannequin m) {
		Vec3 p = m.position();
		if (m.isPassenger()) {
			// A rider gets no move packets of its own (its position codec stays where it got on): the vehicle's exact
			// position, plus where the seat puts the mannequin.
			net.minecraft.world.entity.Entity v = m.getRootVehicle();
			Vec3 vp = v.position();
			return vp.subtract(v.getPositionCodec().delta(vp)).add(p.subtract(vp));
		}
		return p.subtract(m.getPositionCodec().delta(p));
	}

	/**
	 * The pose sent to the server (a mannequin's NBT pose sets its hitbox and eye height there), checked as
	 * Player.updatePlayerPose does: one that doesn't fit where it is falls back to crouching, then swimming (a crawl),
	 * so standing up under a low ceiling doesn't put the body into the blocks.
	 */
	private static void setPose(Mannequin m, String target, net.minecraft.world.entity.Pose want) {
		net.minecraft.world.entity.Pose pose = fits(m, want) ? want
			: fits(m, net.minecraft.world.entity.Pose.CROUCHING) ? net.minecraft.world.entity.Pose.CROUCHING : net.minecraft.world.entity.Pose.SWIMMING;
		String name = pose.getSerializedName();
		if (!name.equals(sentPose)) {
			Avatar.send("data merge entity " + target + " {pose:\"" + name + "\"}");
			sentPose = name;
		}
	}

	private static boolean fits(Mannequin m, net.minecraft.world.entity.Pose pose) {
		var box = m.getDimensions(pose).makeBoundingBox(serverPos(m)).deflate(1.0E-7);
		return m.level().noCollision(m, box);
	}

	/** travelInWater's water_movement_efficiency for a body off the ground (halved): Depth Strider. */
	private static float waterWalker(Mannequin m) {
		return (float) Stats.value(Attributes.WATER_MOVEMENT_EFFICIENCY) * 0.5f;
	}

	/** Whether it swims now (sprinting in water with the swim pose). */
	public static boolean swimming() {
		return swimming;
	}

	/**
	 * LivingEntity.getJumpPower: jump_strength times the block's jump factor (honey halves it; Entity.getBlockJumpFactor
	 * reads the block at the feet, then the one below), plus Jump Boost's 0.1 a level (getJumpBoostPower).
	 */
	static double jumpPower(Mannequin m) {
		Vec3 p = serverPos(m);
		var level = m.level();
		float here = level.getBlockState(BlockPos.containing(p)).getBlock().getJumpFactor();
		float below = level.getBlockState(BlockPos.containing(p.x, p.y - 0.500001, p.z)).getBlock().getJumpFactor();
		return Stats.value(Attributes.JUMP_STRENGTH) * (here == 1.0f ? below : here) + 0.1 * Stats.effectLevel("minecraft:jump_boost");
	}

	/**
	 * LivingEntity.getBlockSpeedFactor: the block at the feet's speed factor (in water or a bubble column that one
	 * whatever it is, else the block 0.5 below when the one here is 1), moved toward 1 by movement_efficiency
	 * (Soul Speed's +1 makes soul sand as fast as stone).
	 */
	static float speedFactor(Mannequin m) {
		Vec3 p = serverPos(m);
		var level = m.level();
		var here = level.getBlockState(BlockPos.containing(p));
		float f = here.getBlock().getSpeedFactor();
		if (!here.is(net.minecraft.world.level.block.Blocks.WATER) && !here.is(net.minecraft.world.level.block.Blocks.BUBBLE_COLUMN) && f == 1.0f) {
			f = level.getBlockState(BlockPos.containing(p.x, p.y - 0.500001, p.z)).getBlock().getSpeedFactor();
		}
		return Mth.lerp((float) Stats.value(Attributes.MOVEMENT_EFFICIENCY), f, 1.0f);
	}

	public static float groundFriction(Mannequin m) {
		Vec3 p = serverPos(m);
		BlockPos below = BlockPos.containing(p.x, p.y - 0.5000001, p.z);
		return m.level().getBlockState(below).getBlock().getFriction();
	}

	static void tick() {
		tick++;
		Mannequin m = Avatar.entity();
		UUID id = Avatar.uuid();
		if (m == null || id == null) {
			return;
		}
		String target = id.toString();

		// Creative is invulnerable, as for a player (since 2026-12-08): the Invulnerable tag blocks every damage
		// but the void, /kill (#bypasses_invulnerability) and a creative player's own hits (Entity.isInvulnerableToBase;
		// Mc2pClient and Body.onDamageEvent handle those). The client can't read the tag, so in creative it's sent again
		// every 5 s in case a command cleared it; out of creative only on the change, since tests set it themselves.
		boolean creativeNow = Actions.creative();
		if (sentInvulnerable == null || sentInvulnerable != creativeNow || creativeNow && m.tickCount % 100 == 0) {
			Avatar.send("data merge entity " + target + " {Invulnerable:" + (creativeNow ? "1b" : "0b") + "}");
			sentInvulnerable = creativeNow;
		}

		// Turning: ease toward the target like a mouse moving at a capped speed.
		yaw += Math.clamp(targetYaw - yaw, -turnSpeed, turnSpeed);
		pitch += Math.clamp(targetPitch - pitch, -turnSpeed, turnSpeed);
		if (Float.isNaN(sentYaw) || Math.abs(yaw - sentYaw) > 0.01f || Math.abs(pitch - sentPitch) > 0.01f) {
			Avatar.send("rotate " + target + " " + Avatar.fmt(yaw) + " " + Avatar.fmt(pitch));
			sentYaw = yaw;
			sentPitch = pitch;
		}

		Stats.tick(m);
		Sight.tick(m);
		Riptide.tick(m, (net.minecraft.client.multiplayer.ClientLevel) m.level());
		if (flying && m.isPassenger()) {
			stopFlying(m);
		}
		if (Riding.tick(m)) {
			vx = vz = movedX = movedZ = 0; // the vehicle moves it; its own walking waits until it gets off
			return;
		}
		if (flying) {
			flyTick(m, target);
			return;
		}
		if (Glide.tick(m, (net.minecraft.client.multiplayer.ClientLevel) m.level())) {
			vx = vz = movedX = movedZ = 0; // the server glides it (travelFallFlying); keys do nothing in a glide
			lastServerY = serverPos(m).y;
			return;
		}

		if (Parkour.playing || creepTo != null) {
			// An exact jump, or the careful steps to and from one: Parkour sends the jump's moves itself.
			vx = vz = 0;
			lastServerY = serverPos(m).y;
			setPose(m, target, Parkour.playing ? net.minecraft.world.entity.Pose.STANDING : net.minecraft.world.entity.Pose.CROUCHING);
			if (Parkour.playing) {
				quietPos = null;
			} else {
				creepBlocked = null;
				creep(m, target);
			}
			return;
		}

		boolean onGround = m.onGround();
		float blockFriction = onGround ? groundFriction(m) : 1.0f;
		boolean inWater = m.isInWater(), inLava = !inWater && m.isInLava();
		// Swimming (Player.updateSwimming): sprinting with the eyes under water starts it, and it lasts while the sprint
		// goes on in water. In water without it there's no sprint (LocalPlayer ends one there).
		boolean sprintKeys = sprint && forward && !sneak && useCanSprint;
		swimming = sprintKeys && inWater && !m.isPassenger() && (swimming || m.isEyeInFluid(net.minecraft.tags.FluidTags.WATER));
		setPose(m, target, swimming ? net.minecraft.world.entity.Pose.SWIMMING : sneak ? net.minecraft.world.entity.Pose.CROUCHING : net.minecraft.world.entity.Pose.STANDING);

		float zza = (forward ? 1f : 0f) - (back ? 1f : 0f);
		float xxa = (left ? 1f : 0f) - (right ? 1f : 0f);
		if (sneak) {
			float sneakSpeed = (float) Stats.value(Attributes.SNEAKING_SPEED); // LocalPlayer.modifyInput; Swift Sneak raises it
			zza *= sneakSpeed;
			xxa *= sneakSpeed;
		}
		zza *= 0.98f * useSpeed; // LocalPlayer.modifyInput
		xxa *= 0.98f * useSpeed;
		// Sprinting in water is the swim (Effects counts it for Dolphin's Grace): travelInWater's 0.9 slowdown in
		// place of 0.8, and the vertical steering below.
		boolean sprinting = sprintKeys && (!inWater || swimming);
		sprintingNow = sprinting; // needs forward held, as LocalPlayer's sprint does
		boolean hasInput = zza != 0f || xxa != 0f;

		double mx = vx;
		double mz = vz;
		double moveSpeed = Stats.value(Attributes.MOVEMENT_SPEED) * (sprinting ? 1.3 : 1.0); // LivingEntity.getSpeed
		float waterWalker = 0f;
		if (inWater) {
			// LivingEntity.travelInWater: Depth Strider's water_movement_efficiency, halved off the ground, moves both the
			// acceleration and the slowdown toward the land's.
			waterWalker = (float) Stats.value(Attributes.WATER_MOVEMENT_EFFICIENCY) * (onGround ? 1f : 0.5f);
		}
		if (hasInput) {
			double speed = inWater ? 0.02 + (moveSpeed - 0.02) * waterWalker
				: inLava ? 0.02
				: onGround
				? moveSpeed * (0.21600002 / (blockFriction * blockFriction * blockFriction))
				: (sprinting ? 0.025999999 : 0.02);
			double ix = xxa;
			double iz = zza;
			double lenSq = ix * ix + iz * iz;
			if (lenSq > 1.0) {
				double len = Math.sqrt(lenSq);
				ix /= len;
				iz /= len;
			}
			ix *= speed;
			iz *= speed;
			float sin = Mth.sin(yaw * Mth.DEG_TO_RAD);
			float cos = Mth.cos(yaw * Mth.DEG_TO_RAD);
			mx += ix * cos - iz * sin;
			mz += iz * cos + ix * sin;
		}

		// LivingEntity.aiStep: in water or lava over the feet (0.4 deep when standing on something) jump is 0.04 of rise a
		// tick while it's held, and no jump off the ground. Until 2026-12-23 it did nothing off the ground, so the mannequin
		// couldn't get out of a pool and drowned.
		net.minecraft.world.phys.AABB body = m.getBoundingBox().move(serverPos(m).subtract(m.position()));
		// By the server's position alone: the client's own inWater comes a few ticks late, and a fall back in sank deep.
		double water = depthAt(m, body, net.minecraft.tags.FluidTags.WATER);
		double depth = water > 0 ? water : depthAt(m, body, net.minecraft.tags.FluidTags.LAVA);
		boolean drag = water > 0; // which of the two slows it
		boolean wasFluidJump = fluidJump;
		fluidJump = jumpRequested && depth > (onGround ? m.getFluidJumpThreshold() : 0);
		if (fluidJump) {
			jumpRequested = false; // held for this tick only: whoever holds it asks again
		}
		boolean jumpNow = jumpRequested && onGround && tick >= jumpCooldownUntilTick;
		if (jumpNow) {
			if (sprinting) {
				mx += -Mth.sin(yaw * Mth.DEG_TO_RAD) * 0.2;
				mz += Mth.cos(yaw * Mth.DEG_TO_RAD) * 0.2;
			}
			Avatar.send("data modify entity " + target + " Motion[1] set value " + Avatar.fmt(jumpPower(m)) + "d");
			Hunger.exhaust(sprinting ? 0.2f : 0.05f);
			jumpRequested = false;
			jumpCooldownUntilTick = tick + 10; // vanilla noJumpDelay
			jumping = true;
			jumpSeen = false;
			jumpedAt = tick;
		}

		Vec3 sp = serverPos(m);
		double rose = Double.isNaN(lastServerY) ? 0 : sp.y - lastServerY; // what the server moved it last tick
		if (fluidJump && !wasFluidJump && !swimming && !vyKnown) {
			vy = Math.max(-0.2, drag ? rose * 0.8 - 0.005 : rose * 0.5 - 0.02); // where the rise starts from
		}
		vyKnown = fluidJump || vyKnown && !onGround && !swimming;
		if (fluidJump) {
			vy += 0.04;
		}
		// LivingEntity.jumpOutOfFluid: against something, with room 0.6 higher up and no water there, it hops out.
		if ((fluidJump || swimming) && hasInput && depth > 0) {
			net.minecraft.world.phys.AABB over = body.move(mx, 0.6 + vy - rose, mz);
			if (!m.level().noCollision(m, body.move(mx, 0, mz)) && m.level().noCollision(m, over) && !m.level().containsAnyLiquid(over)) {
				vy = 0.3;
				Avatar.send("data modify entity " + target + " Motion[1] set value 0.3d");
			}
		}
		if (fluidJump && !swimming) {
			Avatar.send("data modify entity " + target + " Motion[1] set value " + Avatar.fmt(vy) + "d");
			vy = drag ? vy * 0.8 - 0.005 : vy * 0.5 - 0.02; // travelInWater, travelInLava
		} else if (swimming) {
			// Player.travel while swimming: the vertical motion moves toward the look's y, by 0.06 a tick (0.085 looking
			// down past -0.2), when looking level or down or with water above the head; travelInWater then keeps 0.8 of
			// it and takes gravity/16 for an entity the server doesn't know is sprinting (getFluidFallingAdjustedMovement).
			double lookY = Hands.look().y;
			if (lookY <= 0 || !m.level().getFluidState(BlockPos.containing(sp.x, sp.y + 1.0 - 0.1, sp.z)).isEmpty()) {
				vy += (lookY - vy) * (lookY < -0.2 ? 0.085 : 0.06);
				Avatar.send("data modify entity " + target + " Motion[1] set value " + Avatar.fmt(vy) + "d");
			}
			vy = vy * 0.8 - 0.005;
		} else if (!Double.isNaN(lastServerY)) {
			vy = vyKnown ? (vy - 0.08) * 0.98 : rose; // travelInAir; else where a swim starts from
		}
		lastServerY = sp.y;

		if (hasInput && sprinting && onGround) {
			Hunger.exhaust(0.1f * (float) Math.sqrt(mx * mx + mz * mz));
		}
		if (jumping) {
			jumpSeen |= !onGround;
			if (jumpSeen && onGround || !jumpSeen && tick - jumpedAt > latencyTicks + 6 || tick - jumpedAt > 60) {
				jumping = false; // landed, or it never left the ground (a ceiling)
			}
		}
		// The ground is judged under where the steps put it, or where the server had it last: the client's onGround for the
		// mannequin comes with its teleport packets, late, and could drop for a tick. One tick by Motion is a heard step,
		// and at an edge a step off it (2026-12-22).
		net.minecraft.world.phys.AABB stand = m.getBoundingBox().move((quietPos != null ? quietPos : sp).subtract(m.position()));
		boolean grounded = onGround || (quietPos != null || sneak && !inWater && !inLava) && !m.level().noCollision(m, stand.move(0, -0.05, 0));
		// Sneaking on the ground stops at edges: vanilla does it in Player.maybeBackOffFromEdge, which a mannequin
		// doesn't run, so the same trimming happens here, glide included (since 2026-11-30). It has to go by the same ground
		// as the step below: by the client's onGround alone, a tick with that false walked off the edge (2026-12-18).
		// Player.isAboveGround: on the way down a small step still counts.
		boolean trimmed = false;
		if (sneak && !jumpNow && !jumping && (mx != 0 || mz != 0) && (grounded || !canFall(m, stand, 0, 0, m.maxUpStep()))) {
			double[] c = backOffFromEdge(m, mx, mz);
			trimmed = c[0] != mx || c[1] != mz;
			mx = c[0];
			mz = c[1];
		}
		atEdge = trimmed;
		if (sneak && hasInput && Boolean.getBoolean("mc2p.dev") && !(grounded && !jumpNow)) {
			Mc2pClient.LOG.info("quiet: a sneak tick by Motion (client onGround {}, quiet {})", onGround, quietPos != null);
		}
		if (sneak && grounded && !jumpNow && !jumping && (mx != 0 || mz != 0)) {
			Vec3 moved = quietStep(m, target, mx, mz);
			mx = moved.x;
			mz = moved.z;
		} else if (quietPos != null && sneak && hasInput && grounded && !jumpNow && !jumping) {
			// Held back by an edge: it stands where the last step put it, and the next step goes on from there.
		} else {
			if (quietPos != null) {
				quietPos = null; // walking again: the server moves it, and its steps are heard
			}
			if (hasInput || jumpNow || trimmed) {
				Avatar.send("data modify entity " + target + " Motion[0] set value " + Avatar.fmt(mx) + "d");
				Avatar.send("data modify entity " + target + " Motion[2] set value " + Avatar.fmt(mz) + "d");
			}
		}

		movedX = mx;
		movedZ = mz;
		// Mirror the friction the server applies after moving, so the next tick's estimate matches. The block's speed
		// factor comes first (Entity.move, Entity.java:828): soul sand and honey keep 0.4 of the motion. Left
		// out, the estimate overwrites the server's and soul sand doesn't slow the mannequin (fixed 2026-12-02).
		float friction = blockFriction * 0.91f;
		if (inWater) {
			float slowDown = sprinting ? 0.9f : 0.8f;
			friction = Travel.hasEffect("minecraft:dolphins_grace") ? 0.96f : slowDown + (0.54600006f - slowDown) * waterWalker;
		} else if (inLava) {
			friction = 0.5f;
		}
		friction *= speedFactor(m);
		vx = mx * friction;
		vz = mz * friction;
		if (Math.abs(vx) < 0.003) vx = 0;
		if (Math.abs(vz) < 0.003) vz = 0;
	}

	// ---- creative flight ----

	/** Flying (Player abilities.flying), as the server should move the mannequin; see flyTick. */
	private static boolean flying;
	/** After a take-off: whether it has left the ground yet, and how many ticks it may still take to. */
	private static boolean flyAirborne;
	private static int flyTakeoffTicks;
	/** The estimate of the vertical speed flight keeps between ticks. */
	private static double flyVy;
	/** Whether the last tick sent any motion; once it's all near 0 one last stop goes out, then nothing. */
	private static boolean flySent;

	public static boolean flying() {
		return flying;
	}

	/** The vertical moves flight has sent, summed, and what's still to come from the speed it keeps (v / (1 - 0.6)). */
	private static double flySentY;

	public static double flySentY() {
		return flySentY;
	}

	public static double flyGlideY() {
		return flyVy / 0.4;
	}

	/**
	 * Takes off: LocalPlayer.aiStep's two jump presses within 7 ticks, in creative (abilities.mayfly). Pressed on the
	 * ground, the second one also jumps (Player.jumpFromGround), and flight starts with that upward speed. The server
	 * doesn't know the mannequin flies: NoGravity holds it up and flyTick moves it, every tick.
	 */
	static void startFlying(Mannequin m) {
		if (flying) {
			return;
		}
		flying = true;
		flySent = true;
		swimming = false;
		fluidJump = false;
		vyKnown = false;
		quietPos = null;
		Vec3 sp = serverPos(m);
		flyVy = !Double.isNaN(lastServerY) ? sp.y - lastServerY : 0; // flight keeps the speed it had
		flyAirborne = !m.onGround();
		flyTakeoffTicks = 10 + (int) Math.ceil(latencyTicks * 1.5);
		if (m.onGround()) {
			flyVy = Math.max(jumpPower(m), flyVy);
		}
		Avatar.send("data merge entity " + m.getUUID() + " {NoGravity:1b,fall_distance:0d}");
	}

	/** Flight ends: double-tapping jump again, landing, riding, or the local player leaving creative. Gravity comes back. */
	static void stopFlying(Mannequin m) {
		if (!flying) {
			return;
		}
		flying = false;
		up = false;
		vy = flyVy;
		Avatar.send("data merge entity " + m.getUUID() + " {NoGravity:0b,fall_distance:0d}");
	}

	/** Whether something solid is right above the body, or right below it, where the server has it. */
	static boolean against(Mannequin m, boolean above) {
		return !m.level().noCollision(m, m.getBoundingBox().move(serverPos(m).subtract(m.position())).move(0, above ? 0.1 : -0.1, 0));
	}

	/**
	 * A flying tick, copied from the player's (since 2026-12-07):
	 * - LocalPlayer.aiStep: sneak adds -0.15 to the vertical motion, jump +0.15 (flying speed 0.05 x 3); flight ends on
	 *   touching the ground (once it's been off it after a take-off) and without creative;
	 * - Player.getFlyingSpeed: the horizontal acceleration is 0.05, 0.1 sprinting; the input is the walk's, without
	 *   sneak's slowdown (a flying player doesn't crouch: Player.updatePlayerPose stands it up);
	 * - Player.travel: after the move the vertical motion keeps 0.6 of itself, the horizontal 0.91 (air);
	 * - Player.tick resets the fall distance while flying.
	 * The server's own travelInAir would keep 0.98 of the vertical motion with NoGravity, so the whole Motion goes out
	 * every tick that anything moves, with fall_distance 0 in the same command. Top speeds: 0.545 a tick across (10.9
	 * blocks/s), 1.09 sprinting, and 0.375 up or down (7.5 blocks/s).
	 */
	private static void flyTick(Mannequin m, String target) {
		// Ground under the feet where the server has them, and not rising: the landing. The client's onGround flag won't
		// do: it can read true for a moment around a teleport (4 blocks up, flight ended in mid-air), and a body resting
		// on the floor gets no more position packets, so it can stay false under a [land] (both seen 2026-12-08).
		Vec3 feet = serverPos(m);
		boolean touching = !m.level().noCollision(m, m.getBoundingBox().move(feet.subtract(m.position())).move(0, -0.05, 0));
		boolean onGround = touching && flyVy <= 0;
		if (!touching) {
			flyAirborne = true;
		} else if (!flyAirborne && --flyTakeoffTicks <= 0) {
			flyAirborne = true; // the take-off didn't leave the ground (a ceiling): the next check lands it
		}
		if (!Actions.creative() || flyAirborne && onGround) {
			if (Boolean.getBoolean("mc2p.dev")) {
				Mc2pClient.LOG.info("flight ends: creative {}, onGround {}, airborne {}, y {}", Actions.creative(), onGround, flyAirborne, serverPos(m).y);
			}
			stopFlying(m);
			vx = vz = movedX = movedZ = 0;
			return;
		}
		setPose(m, target, net.minecraft.world.entity.Pose.STANDING);
		boolean inWater = m.isInWater(), inLava = !inWater && m.isInLava();

		float zza = ((forward ? 1f : 0f) - (back ? 1f : 0f)) * 0.98f * useSpeed;
		float xxa = ((left ? 1f : 0f) - (right ? 1f : 0f)) * 0.98f * useSpeed;
		boolean sprinting = sprint && forward && useCanSprint && !inWater;
		sprintingNow = sprinting;
		double mx = vx, mz = vz;
		if (zza != 0f || xxa != 0f) {
			// In water and lava the flight's horizontal part is the swim's (Player.travel runs super.travel inside it):
			// travelInWater's 0.02, moved toward the walk's speed by Depth Strider (halved off the ground, which a flyer is).
			double speed = inWater ? 0.02 + (Stats.value(Attributes.MOVEMENT_SPEED) - 0.02) * waterWalker(m) : inLava ? 0.02 : sprinting ? 0.1 : 0.05;
			double ix = xxa, iz = zza, lenSq = ix * ix + iz * iz;
			if (lenSq > 1.0) {
				double len = Math.sqrt(lenSq);
				ix /= len;
				iz /= len;
			}
			ix *= speed;
			iz *= speed;
			float sin = Mth.sin(yaw * Mth.DEG_TO_RAD), cos = Mth.cos(yaw * Mth.DEG_TO_RAD);
			mx += ix * cos - iz * sin;
			mz += iz * cos + ix * sin;
		}
		int ya = (up || jumpRequested ? 1 : 0) - (sneak ? 1 : 0);
		jumpRequested = false;
		double my = flyVy + ya * 0.15;
		boolean moving = Math.abs(mx) > 1.0E-3 || Math.abs(my) > 1.0E-3 || Math.abs(mz) > 1.0E-3;
		flySentY += my; // what flight has sent up or down, for [up] and [down] (Actions)
		if (moving || flySent) {
			Avatar.send("data merge entity " + target + " {Motion:[" + Avatar.fmt(moving ? mx : 0) + "d," + Avatar.fmt(moving ? my : 0) + "d,"
				+ Avatar.fmt(moving ? mz : 0) + "d],fall_distance:0d}");
			flySent = moving;
		}
		movedX = mx;
		movedZ = mz;
		float friction = inWater ? (Travel.hasEffect("minecraft:dolphins_grace") ? 0.96f : 0.8f + (0.54600006f - 0.8f) * waterWalker(m))
			: inLava ? 0.5f : 0.91f;
		friction *= speedFactor(m);
		vx = Math.abs(mx * friction) < 0.003 ? 0 : mx * friction;
		vz = Math.abs(mz * friction) < 0.003 ? 0 : mz * friction;
		flyVy = Math.abs(my * 0.6) < 0.003 ? 0 : my * 0.6;
		lastServerY = serverPos(m).y;
	}
}
