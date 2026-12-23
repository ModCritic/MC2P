package mc2p;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Exact jumps (2026-12-22): [jumpTo] x y z lands on top of that block, [stepTo] x z sneaks to the middle of a
 * block beside it, and [neo] jumps around the side of a pillar to the block behind it.
 *
 * A jump is worked out before it's made: the blocks around are copied, then key presses a player could make (where to
 * stand on the block, the facing, walk or sprint, the run-up, when to jump, turn and let go of W) are tried with the
 * vanilla player's movement until one lands well. It's played back a tick at a time as the position before the tick's move
 * and the whole Motion for it, in one /data merge (Entity.load reads both, Entity.java:2212). The server still makes
 * the move, collisions included. Over the internet two ticks' commands can arrive in one tick, or none: the position puts
 * the body back on the plan each time, so nothing adds up (Motion alone lost or doubled a tick's travel).
 */
final class Parkour {
	private Parkour() {}

	private static final String N = "\\s*(-?\\d+)(?:\\.\\d+)?";
	private static final Pattern JUMP_TO = Pattern.compile("(?i)\\[\\s*jump\\s*to\\s*]" + N + "\\s" + N + "\\s" + N + "\\s*");
	private static final Pattern STEP_TO = Pattern.compile("(?i)\\[\\s*step\\s*to\\s*]" + N + "\\s" + N + "(?:\\s" + N + ")?\\s*");
	private static final Pattern NEO = Pattern.compile("(?i)\\[\\s*neo\\s*(left|right)?\\s*]\\s*(left|right)?\\s*");

	static boolean matches(String part) {
		return JUMP_TO.matcher(part).matches() || STEP_TO.matcher(part).matches() || NEO.matcher(part).matches();
	}

	private static final double HALF = 0.3, TALL = 1.8, STEP_UP = 0.6, JUMP_UP = 1.25;
	/** The least room a plan may leave: around a pillar's corner, and of the feet on the block at take-off and landing. */
	private static final double MIN_MARGIN = 0.03;

	/** True while a plan plays: Motor leaves the mannequin's movement to it. */
	static boolean playing;

	/** One tick: the position before its move, the Motion for the move, and the facing. */
	record Frame(double x, double y, double z, double mx, double my, double mz, float yaw) {}

	/** A jump that works in the simulation. margin: the smallest of its clearances; miss: how far from the middle it stops. */
	record Jump(double startX, double startZ, List<Frame> frames, Vec3 end, double margin, double miss, boolean sprint, double cost) {}

	/** What the search needs, copied on the game thread. */
	private record Scene(List<AABB> boxes, Vec3 from, Vec3 target, double speed, double jumpPower, boolean canSprint, int side) {}

	static final class Run {
		private final String raw;
		private int phase, ticks, wait, retries;
		private Vec3 target; // the middle of the block's top, where the feet should end up
		private BlockPos onto;
		private int side; // [neo]: -1 left, 1 right, 0 either
		private boolean neo;
		private CompletableFuture<@Nullable Jump> search;
		private Jump jump;
		private int frame, off;
		private String landed = "";

		/** Which side of the pillar the jump went round, by where it swung out furthest from the straight line. */
		private String sideTaken() {
			double ux = target.x - jump.startX, uz = target.z - jump.startZ, most = 0;
			for (Frame f : jump.frames) {
				double right = (f.z - jump.startZ) * ux - (f.x - jump.startX) * uz;
				most = Math.abs(right) > Math.abs(most) ? right : most;
			}
			return most > 0 ? "right" : "left";
		}

		Run(String raw) {
			this.raw = raw;
		}

		/** One client tick; the result once it's over, else null. */
		@Nullable String tick(Mannequin m, ClientLevel level) {
			String done = step(m, level);
			if (done != null) {
				stop();
			}
			return done;
		}

		void stop() {
			playing = false;
			Motor.creepTo = null;
		}

		private @Nullable String step(Mannequin m, ClientLevel level) {
			ticks++;
			Vec3 at = Motor.serverPos(m);
			switch (phase) {
				case 0 -> {
					if (!m.onGround() && ++wait < Motor.latencyTicks + 12) {
						return null; // the client hears a step's landing late: a step right after another isn't in the air
					}
					wait = 0;
					String no = plan(m, level, at);
					if (no != null) {
						return no;
					}
				}
				case 1 -> { // the search runs in the background
					if (!search.isDone()) {
						return ticks > 200 ? "couldn't work out the jump in time" : null;
					}
					jump = search.getNow(null);
					if (jump == null) {
						return neo ? "no way around it that lands: " + reach(at) : "no jump from here lands on " + str(onto) + ": " + reach(at);
					}
					Motor.creepTo = new Vec3(jump.startX, 0, jump.startZ);
					Motor.turnTo(jump.frames.getFirst().yaw, Motor.pitch());
					phase = 2;
					wait = 0;
				}
				case 2 -> { // sneak to the take-off spot, face the way, stand still there
					if (Motor.creepBlocked != null) {
						return "couldn't get to the take-off spot: " + Motor.creepBlocked;
					}
					boolean there = Math.hypot(at.x - jump.startX, at.z - jump.startZ) < 0.01 && Math.abs(at.y - jump.frames.getFirst().y) < 0.01;
					if (Motor.creepTo == null && !there && ++retries > 60) {
						return "couldn't stand still at the take-off spot (pushed?)";
					}
					wait = Motor.creepTo == null && there && Motor.turnDone() && m.onGround() ? wait + 1 : 0;
					if (wait > Motor.latencyTicks + 2) {
						phase = 3;
						frame = 0;
						playing = true;
						return play(m, at);
					}
					if (ticks > 400) {
						return "couldn't get to the take-off spot";
					}
				}
				case 3 -> {
					return play(m, at);
				}
				case 4 -> { // the last moves are still on their way back
					wait++;
					if (at.y < target.y - 0.7) {
						return String.format(Locale.ROOT, "missed: fell to y %.1f", at.y);
					}
					if (wait > Motor.latencyTicks + 3 && m.onGround() && Math.abs(at.y - target.y) < 0.1) {
						double miss = Math.hypot(at.x - target.x, at.z - target.z);
						landed = String.format(Locale.ROOT, "%slanded on %s, %.2f from its middle", neo ? "went round the " + sideTaken() + " side, " : "", str(onto), miss);
						if (miss < 0.12) {
							return landed;
						}
						Motor.creepTo = target;
						phase = 5;
					} else if (wait > 40) {
						return String.format(Locale.ROOT, "missed: standing at %.1f %.1f %.1f", at.x, at.y, at.z);
					}
				}
				default -> { // sneak to the middle
					if (Motor.creepBlocked != null) {
						return (landed.isEmpty() ? "stopped" : landed + ", then stopped") + ": " + Motor.creepBlocked;
					}
					if (Motor.creepTo == null && ++wait > Motor.latencyTicks + 1) {
						return landed.isEmpty() ? "in the middle of " + str(onto) : landed + ", then stepped to it";
					}
					if (ticks > 500) {
						return "couldn't reach the middle of " + str(onto);
					}
				}
			}
			return null;
		}

		private @Nullable String play(Mannequin m, Vec3 at) {
			// Where the server had it lately, against the plan: a mob or a block that changed can knock it off.
			double near = Double.MAX_VALUE;
			for (int i = Math.max(0, frame - (int) Math.ceil(Motor.latencyTicks) - 6); i <= Math.min(frame, jump.frames.size() - 1); i++) {
				Frame f = jump.frames.get(i);
				near = Math.min(near, at.distanceTo(new Vec3(f.x, f.y, f.z)));
			}
			off = near > 0.7 ? off + 1 : 0;
			if (off > 3) {
				return String.format(Locale.ROOT, "knocked off course in the jump, at %.1f %.1f %.1f", at.x, at.y, at.z);
			}
			if (frame >= jump.frames.size()) {
				playing = false;
				phase = 4;
				wait = 0;
				return null;
			}
			Frame f = jump.frames.get(frame++);
			Motor.setYaw(f.yaw);
			Avatar.send(String.format(Locale.ROOT, "data merge entity %s {Pos:[%.5fd,%.5fd,%.5fd],Motion:[%.5fd,%.5fd,%.5fd]}",
				m.getUUID(), f.x, f.y, f.z, f.mx, f.my, f.mz));
			if (f.my > 0.3 && frame > 0) {
				Hunger.exhaust(jump.sprint ? 0.2f : 0.05f);
			} else if (jump.sprint) {
				Hunger.exhaust(0.1f * (float) Math.hypot(f.mx, f.mz));
			}
			return null;
		}

		private String reach(Vec3 at) {
			return String.format(Locale.ROOT, "%.1f blocks across and %s up from where you stand%s", Math.hypot(target.x - at.x, target.z - at.z),
				Vision.num(Math.round((target.y - at.y) * 10) / 10.0), neo ? " (a block to land on and an open side, 2 high, are needed)" : ", with what's in the way");
		}

		/** Reads what was asked, checks it, and starts the search. The reason when it can't be done. */
		private @Nullable String plan(Mannequin m, ClientLevel level, Vec3 at) {
			String no = unfit(m, level, at);
			if (no != null) {
				return no;
			}
			Matcher j = JUMP_TO.matcher(raw), s = STEP_TO.matcher(raw), n = NEO.matcher(raw);
			if (j.matches()) {
				onto = new BlockPos(Integer.parseInt(j.group(1)), Integer.parseInt(j.group(2)), Integer.parseInt(j.group(3)));
				double top = top(level, onto);
				if (Double.isNaN(top)) {
					return str(onto) + " has no top to stand on (" + Vision.stateString(level.getBlockState(onto)) + ")";
				}
				double over = top(level, onto.above());
				if (!Double.isNaN(over) && over - top <= STEP_UP) {
					top = over; // snow layers or a carpet on it: the feet go on those
				}
				target = new Vec3(onto.getX() + 0.5, top, onto.getZ() + 0.5);
			} else if (s.matches()) {
				int x = Integer.parseInt(s.group(1)), z = Integer.parseInt(s.group(3) != null ? s.group(3) : s.group(2));
				int dx = x - Mth.floor(at.x), dz = z - Mth.floor(at.z);
				if (Math.max(Math.abs(dx), Math.abs(dz)) > 1) {
					return String.format(Locale.ROOT, "%d %d isn't beside you (you're on %d %d); [stepTo] goes one block, diagonals included", x, z, Mth.floor(at.x), Mth.floor(at.z));
				}
				double top = standAt(level, x, z, at.y);
				if (Double.isNaN(top) || top < at.y - 1.01) {
					return "no floor there: it drops " + drop(level, x, z, at.y);
				}
				if (top > at.y + JUMP_UP) {
					return "a wall is there, higher than you can jump";
				}
				onto = BlockPos.containing(x + 0.5, top - 1e-3, z + 0.5);
				target = new Vec3(x + 0.5, top, z + 0.5);
				if (Math.abs(top - at.y) <= STEP_UP) {
					if (!level.noCollision(m, box(target.x, top + 1e-3, target.z))) {
						return "no room to stand there";
					}
					Motor.creepTo = target;
					phase = 5;
					return null;
				}
			} else if (n.matches()) {
				neo = true;
				String way = n.group(1) != null ? n.group(1) : n.group(2);
				side = way == null ? 0 : way.equalsIgnoreCase("left") ? -1 : 1;
				Direction dir = Direction.fromYRot(Motor.yaw());
				BlockPos feet = BlockPos.containing(at.x, at.y + 1e-3, at.z);
				int k = 1;
				while (k <= 4 && !level.noCollision(m, new AABB(feet.relative(dir, k)).deflate(0.05)) && !level.noCollision(m, new AABB(feet.relative(dir, k).above()).deflate(0.05))) {
					k++;
				}
				if (k == 1) {
					return "no pillar right in front of you, 2 high (face it first: [face north] and so on)";
				}
				BlockPos b = feet.relative(dir, k);
				double top = standAt(level, b.getX(), b.getZ(), at.y);
				if (k > 4 || Double.isNaN(top) || Math.abs(top - at.y) > STEP_UP) {
					return "no block to land on behind it at your level";
				}
				onto = BlockPos.containing(b.getX() + 0.5, top - 1e-3, b.getZ() + 0.5);
				target = new Vec3(b.getX() + 0.5, top, b.getZ() + 0.5);
			} else {
				return "can't read '" + raw + "'";
			}
			if (slippery(level, onto)) {
				return str(onto) + " is " + Vision.stateString(level.getBlockState(onto)) + ": too slippery, bouncy or sticky to land on exactly";
			}
			if (!level.noCollision(m, box(target.x, target.y + 1e-3, target.z))) {
				return "no room to stand on " + str(onto);
			}
			double flat = Math.hypot(target.x - at.x, target.z - at.z);
			if (flat > 7 || target.y - at.y > JUMP_UP || target.y - at.y < -8) {
				return String.format(Locale.ROOT, "%s is out of a jump's reach (%.1f blocks across, %.1f up)", str(onto), flat, target.y - at.y);
			}
			AABB area = new AABB(at, target).inflate(4, 3, 4);
			List<AABB> boxes = new ArrayList<>();
			level.getBlockCollisions(m, area).forEach(v -> boxes.addAll(v.toAabbs()));
			Scene scene = new Scene(boxes, at, target, Stats.value(Attributes.MOVEMENT_SPEED), Motor.jumpPower(m), Hunger.food > 6, side);
			boolean around = neo;
			search = CompletableFuture.supplyAsync(() -> find(scene, around), Util.backgroundExecutor());
			phase = 1;
			return null;
		}

		private static @Nullable String unfit(Mannequin m, ClientLevel level, Vec3 at) {
			if (m.isPassenger()) {
				return "you're riding";
			}
			if (Motor.flying() || m.isFallFlying()) {
				return "you're flying";
			}
			if (m.isInWater() || m.isInLava()) {
				return "not from in " + (m.isInWater() ? "water" : "lava") + ": climb out first ([forwardWalk] 2 + [jump] 3, facing the edge)";
			}
			if (!m.onGround()) {
				return "you're not on the ground";
			}
			for (String e : List.of("slow_falling", "levitation")) {
				if (Travel.hasEffect("minecraft:" + e)) {
					return e.replace('_', ' ') + " would throw the jump off";
				}
			}
			BlockPos under = BlockPos.containing(at.x, at.y - 0.1, at.z);
			return slippery(level, under) ? "you're standing on " + Vision.stateString(level.getBlockState(under)) + ": no exact jump from there" : null;
		}
	}

	private static String str(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	private static AABB box(double x, double y, double z) {
		return new AABB(x - HALF, y, z - HALF, x + HALF, y + TALL, z + HALF);
	}

	private static boolean slippery(ClientLevel level, BlockPos p) {
		BlockState s = level.getBlockState(p);
		var b = s.getBlock();
		return !s.isAir() && (b.getFriction() != 0.6f || b.getSpeedFactor() != 1f || b.getJumpFactor() != 1f);
	}

	private static double top(ClientLevel level, BlockPos p) {
		var shape = level.getBlockState(p).getCollisionShape(level, p);
		return shape.isEmpty() ? Double.NaN : p.getY() + shape.max(Direction.Axis.Y);
	}

	/** The height a body stands at in a column, from a jump above y down; NaN when there's nothing within 3 blocks. */
	static double standAt(ClientLevel level, int x, int z, double y) {
		for (int cy = Mth.floor(y + JUMP_UP); cy >= Mth.floor(y) - 3; cy--) {
			double t = top(level, new BlockPos(x, cy, z));
			if (!Double.isNaN(t)) {
				return t;
			}
		}
		return Double.NaN;
	}

	private static String drop(ClientLevel level, int x, int z, double y) {
		for (int cy = Mth.floor(y); cy >= Math.max(level.getMinY(), Mth.floor(y) - 64); cy--) {
			double t = top(level, new BlockPos(x, cy, z));
			if (!Double.isNaN(t)) {
				return String.format(Locale.ROOT, "%.0f blocks", y - t);
			}
		}
		return "over 64 blocks";
	}

	// ---- the search ----

	/** The keys for one try. Yaws are absolute; the turn from yaw1 to yaw2 starts at turnAt, 18 degrees a tick. */
	private record Keys(boolean sprint, int jumpAt, float yaw1, float yaw2, int turnAt, int letGo, int strafeAt, int strafe, boolean brake) {}

	static @Nullable Jump find(Scene sc, boolean around) {
		Jump best = around ? null : straight(sc);
		return best != null ? best : bent(sc);
	}

	/** Straight at the target: a run-up along the line, then W held for some of the jump. */
	private static @Nullable Jump straight(Scene sc) {
		double dx = sc.target.x - sc.from.x, dz = sc.target.z - sc.from.z, flat = Math.hypot(dx, dz);
		if (flat < 1e-3) {
			return null;
		}
		double ux = dx / flat, uz = dz / flat;
		double cx = Math.floor(sc.from.x) + 0.5, cz = Math.floor(sc.from.z) + 0.5;
		Jump best = null;
		for (double back : new double[] {Double.NaN, -0.5, -0.25, 0, 0.3, 0.6, 1.1, 1.8, 2.6, 3.5}) {
			double sx = Double.isNaN(back) ? sc.from.x : cx - ux * back, sz = Double.isNaN(back) ? sc.from.z : cz - uz * back;
			if (!standable(sc, sx, sz)) {
				continue;
			}
			float yaw = (float) Math.toDegrees(Math.atan2(-(sc.target.x - sx), sc.target.z - sz));
			for (int sprint = 0; sprint < (sc.canSprint ? 2 : 1); sprint++) {
				for (int jumpAt = sc.target.y < sc.from.y - 0.5 ? -1 : 0; jumpAt <= 16; jumpAt++) {
					for (int letGo = Math.max(1, jumpAt); letGo <= Math.max(0, jumpAt) + 16; letGo++) {
						for (int brake = 0; brake < 2; brake++) {
							Jump t = simulate(sc, sx, sz, new Keys(sprint == 1, jumpAt, yaw, yaw, 0, letGo, 99, 0, brake == 1), best);
							best = better(best, t);
						}
					}
				}
			}
		}
		return best;
	}

	/** Out past one side of what's in the way and back in: the neo. */
	private static @Nullable Jump bent(Scene sc) {
		double cx = Math.floor(sc.from.x) + 0.5, cz = Math.floor(sc.from.z) + 0.5;
		double tx = sc.target.x - cx, tz = sc.target.z - cz, flat = Math.hypot(tx, tz);
		if (flat < 1e-3) {
			return null;
		}
		double ux = tx / flat, uz = tz / flat; // ahead; to the right of it is (-uz, ux)
		float ahead = (float) Math.toDegrees(Math.atan2(-ux, uz));
		Jump best = null;
		for (int side : sc.side != 0 ? new int[] {sc.side} : new int[] {1, -1}) {
			double rx = -uz * side, rz = ux * side;
			for (double out : new double[] {0.76, 0.72, 0.66, 0.55, 0.35}) {
				for (double fwd : new double[] {0.19, 0, -0.2, -0.45, -0.7}) {
					double sx = cx + rx * out + ux * fwd, sz = cz + rz * out + uz * fwd;
					if (!standable(sc, sx, sz)) {
						continue;
					}
					for (int sprint = sc.canSprint ? 1 : 0; sprint >= 0; sprint--) {
						for (int jumpAt = 0; jumpAt <= 4; jumpAt++) {
							for (float a : new float[] {0, 9, 18, 30, 45, 60}) {
								for (float b : new float[] {0, 15, 30, 45, 60}) {
									for (int turnAt = 1; turnAt <= jumpAt + 7; turnAt += 1) {
										for (int strafeAt : new int[] {99, jumpAt + 3, jumpAt + 5, jumpAt + 6, jumpAt + 8}) {
											Jump t = simulate(sc, sx, sz, new Keys(sprint == 1, jumpAt, ahead + side * a, ahead - side * b, turnAt, 99, strafeAt, -side, false), best);
											best = better(best, t);
										}
									}
								}
							}
						}
					}
				}
			}
		}
		return best;
	}

	private static @Nullable Jump better(@Nullable Jump a, @Nullable Jump b) {
		return b == null || a != null && a.cost <= b.cost ? a : b;
	}

	/** Feet on something at the current height there, with room for the body, and a way to it along the floor. */
	private static boolean standable(Scene sc, double x, double z) {
		double d = Math.hypot(x - sc.from.x, z - sc.from.z);
		int n = Math.max(1, (int) Math.ceil(d / 0.1));
		for (int i = 0; i <= n; i++) {
			double px = Mth.lerp(i / (double) n, sc.from.x, x), pz = Mth.lerp(i / (double) n, sc.from.z, z);
			if (support(sc, px, sc.from.y, pz) < (i == n ? MIN_MARGIN : 1e-3)) {
				return false;
			}
			AABB b = box(px, sc.from.y + 1e-4, pz);
			for (AABB o : sc.boxes) {
				if (b.intersects(o)) {
					return false;
				}
			}
		}
		return true;
	}

	/** How far the feet reach onto the top they stand on (the smaller of the two overlaps), 0 with nothing under them. */
	private static double support(Scene sc, double x, double y, double z) {
		double best = 0;
		for (AABB o : sc.boxes) {
			if (Math.abs(o.maxY - y) < 1e-3) {
				double ox = Math.min(x + HALF, o.maxX) - Math.max(x - HALF, o.minX), oz = Math.min(z + HALF, o.maxZ) - Math.max(z - HALF, o.minZ);
				best = Math.max(best, Math.min(ox, oz));
			}
		}
		return best;
	}

	private static final int MAX_TICKS = 60;

	/**
	 * Plays the keys with the vanilla player's movement (the numbers are Motor's; the order is LivingEntity.aiStep and
	 * Entity.move: input, then the move with Y first and the longer of X and Z last, then gravity and friction). Null when
	 * it hits something sideways, falls past the target, or lands elsewhere.
	 */
	private static @Nullable Jump simulate(Scene sc, double sx, double sz, Keys k, @Nullable Jump best) {
		double x = sx, y = sc.from.y, z = sz, vx = 0, vy = -0.0784, vz = 0;
		float yaw = k.yaw1;
		boolean ground = true, jumped = false, left = false;
		double held = support(sc, x, y, z), margin = Math.min(0.2, held);
		List<Frame> frames = new ArrayList<>(24);
		for (int t = 0; t < MAX_TICKS; t++) {
			if (t >= k.turnAt && yaw != k.yaw2) {
				yaw += Math.clamp(k.yaw2 - yaw, -Motor.turnSpeed, Motor.turnSpeed);
			}
			boolean over = left && ground; // landed: stop as a player does, with the key against the slide
			double fric = ground ? 0.6 : 1.0;
			double ax = 0, az = 0;
			if (over) {
				double v = Math.hypot(vx, vz), most = sc.speed * 0.98;
				if (v < 0.02) {
					break;
				}
				double c = Math.min(v, most) / v;
				ax = -vx * c;
				az = -vz * c;
			} else {
				double f = t < k.letGo ? 0.98 : k.brake && left ? -0.98 : 0, s = t >= k.strafeAt ? k.strafe * 0.98 : 0;
				double len = Math.hypot(f, s);
				if (len > 0) {
					boolean sprinting = k.sprint && f > 0;
					double sp = ground ? sc.speed * (sprinting ? 1.3 : 1.0) * (0.21600002 / (fric * fric * fric)) : sprinting ? 0.025999999 : 0.02;
					double c = sp / Math.max(1, len);
					double r = Math.toRadians(yaw), sin = Math.sin(r), cos = Math.cos(r);
					// strafe is positive to the right here; vanilla's xxa is positive to the left
					ax = c * (-s * cos - f * sin);
					az = c * (f * cos - s * sin);
				}
			}
			vx += ax;
			vz += az;
			if (t == k.jumpAt) {
				if (!ground) {
					return null; // ran off the block before the jump
				}
				// The feet settle before the sideways move (Entity.collideBoundingBox), so the tick after running past the edge
				// still counts as on the ground: what has to hold is the floor under the last tick's start.
				margin = Math.min(margin, held);
				vy = sc.jumpPower;
				if (k.sprint) {
					double r = Math.toRadians(yaw);
					vx -= Math.sin(r) * 0.2;
					vz += Math.cos(r) * 0.2;
				}
				jumped = true;
			}
			if (Math.abs(vx) < 0.003) vx = 0;
			if (Math.abs(vz) < 0.003) vz = 0;
			frames.add(new Frame(x, y, z, vx, vy, vz, yaw));

			// Y first. The feet's hold on a landing is judged here, before this tick's sideways move.
			double my = vy;
			for (AABB o : sc.boxes) {
				if (x + HALF > o.minX + 1e-7 && x - HALF < o.maxX - 1e-7 && z + HALF > o.minZ + 1e-7 && z - HALF < o.maxZ - 1e-7) {
					if (my < 0 && y >= o.maxY - 1e-7) {
						my = Math.max(my, o.maxY - y);
					} else if (my > 0 && y + TALL <= o.minY + 1e-7) {
						my = Math.min(my, o.minY - y - TALL);
					}
				}
			}
			boolean down = my != vy && vy < 0;
			y += my;
			if (down) {
				held = support(sc, x, y, z);
			}
			if (!left && !down) {
				left = true;
				if (!jumped && k.jumpAt >= 0) {
					return null;
				}
			} else if (left && down && !ground) {
				double most = 0.5 + HALF - MIN_MARGIN;
				if (Math.abs(y - sc.target.y) > 0.01 || Math.abs(x - sc.target.x) > most || Math.abs(z - sc.target.z) > most) {
					return null; // came down on something else
				}
				margin = Math.min(margin, support(sc, x, y, z));
			}
			if (y < sc.target.y - 0.01 && y < sc.from.y - 0.01 || over && !down) {
				return null; // below it, or slid off after landing
			}
			// Sideways: nothing may be touched, and the closest pass counts as a margin.
			double nx = x + vx, nz = z + vz;
			for (AABB o : sc.boxes) {
				if (y + TALL > o.minY + 1e-6 && y < o.maxY - 1e-6) {
					double gx = Math.max(o.minX - (nx + HALF), (nx - HALF) - o.maxX), gz = Math.max(o.minZ - (nz + HALF), (nz - HALF) - o.maxZ);
					double gap = Math.max(gx, gz);
					if (gap < 1e-4) {
						return null;
					}
					margin = Math.min(margin, gap);
					// The longer axis moves first (Direction.axisStepOrder), so a corner can be hit between the two.
					double ox = Math.max(o.minX - (x + HALF), (x - HALF) - o.maxX);
					double oz = Math.max(o.minZ - (z + HALF), (z - HALF) - o.maxZ);
					if (Math.abs(vx) < Math.abs(vz) ? ox < 0 && gz < 0 : gx < 0 && oz < 0) {
						return null;
					}
				}
			}
			x = nx;
			z = nz;
			if (margin < MIN_MARGIN) {
				return null;
			}
			vy = (down || my != vy ? 0 : vy);
			vy = (vy - 0.08) * 0.98;
			vx *= fric * 0.91;
			vz *= fric * 0.91;
			ground = down;
			if (best != null && t * 0.004 > best.cost) {
				return null;
			}
		}
		if (!(left && ground) || support(sc, x, y, z) < MIN_MARGIN) {
			return null;
		}
		double miss = Math.hypot(x - sc.target.x, z - sc.target.z);
		double cost = frames.size() * 0.004 + miss * 0.3 + Math.max(0, 0.15 - margin) * 6 + Math.hypot(sx - sc.from.x, sz - sc.from.z) * 0.03 + (k.sprint ? 0.01 : 0);
		return new Jump(sx, sz, frames, new Vec3(x, y, z), margin, miss, k.sprint, cost);
	}
}
