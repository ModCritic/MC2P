package mc2p;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Plan tools (since 2026-11-30): one movement, building or breaking plan per chain step, carried
 * out with the same inputs a chain has (turn, walk, aim, mine, place), at their normal speed. A plan only picks the
 * next block and where to stand; Claude still decides what to build and chains the plans together.
 *
 * They copy how a player plays, measured from Recorder recordings (2026-11-30): the walk key stays
 * held through aims and mines instead of stopping to center on each cell, no sneaking except to bridge, blocks in
 * reach are placed from where Claude stands, walls are worked from about 3 back with strafes.
 *
 * Offsets are fixed when the plan starts, in the frame of the cardinal direction Claude faces then:
 * f forward, r right, u up from the feet. "Floor" is the layer Claude stands on (u-1).
 */
final class Plans {
	private Plans() {}

	/**
	 * "[breakFloor] 8x9 f4 r-4": W cells forward per row, H rows to the right, starting at f r (default f1 r0). The
	 * letters may be left out ("8x9 4 -4"), since Claude writes it that way from the description (seen 2026-12-09).
	 */
	static final Pattern REGION = Pattern.compile(
		"(?i)\\[\\s*(break\\s*floor|build\\s*floor|build\\s*wall|break\\s*wall)\\s*]\\s*(\\d+)\\s*x\\s*(\\d+)(?:\\s+f?\\s*(-?\\d+))?(?:\\s+r?\\s*(-?\\d+))?\\s*");
	/** "[tunnel] 10", "[bridge] 6", "[speedBridge] 6", "[upStairs]" (up to 32 blocks without a number). */
	static final Pattern COUNTED = Pattern.compile("(?i)\\[\\s*(up\\s*stairs|stairs\\s*up|tunnel|speed\\s*bridge|bridge)\\s*](?:\\s*(\\d+))?\\s*");

	static boolean matches(String step) {
		return REGION.matcher(step).matches() || COUNTED.matcher(step).matches();
	}

	/** One thing to do before the next child step: returns null to go on, or why the plan stops. */
	private interface Check {
		@Nullable String run(Mannequin m, ClientLevel level);
	}

	static Plan create(String raw, Mannequin m) {
		Matcher g = REGION.matcher(raw.trim());
		if (g.matches()) {
			String kind = g.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
			int w = Math.max(1, Integer.parseInt(g.group(2))), h = Math.max(1, Integer.parseInt(g.group(3)));
			int f = g.group(4) != null ? Integer.parseInt(g.group(4)) : 1, r = g.group(5) != null ? Integer.parseInt(g.group(5)) : 0;
			if (w * h > 400) {
				throw new IllegalArgumentException(raw.trim() + ": at most 400 cells in one plan");
			}
			return new Plan(kind, w, h, f, r, 0, m);
		}
		Matcher c = COUNTED.matcher(raw.trim());
		if (!c.matches()) {
			throw new IllegalArgumentException("can't read '" + raw + "'");
		}
		String kind = c.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
		if (kind.equals("stairsup")) {
			kind = "upstairs";
		}
		int n = c.group(2) != null ? Math.max(1, Integer.parseInt(c.group(2))) : kind.equals("upstairs") ? 32 : 1;
		return new Plan(kind, 0, 0, 0, 0, Math.min(n, 200), m);
	}

	static final class Plan {
		final String kind;
		final int w, h, f0, r0, n;
		final BlockPos origin;
		final float frameYaw;
		final int fx, fz, rx, rz; // the frame's forward and right as world x/z steps
		private final Deque<Object> todo = new ArrayDeque<>();
		private @Nullable String stop, lastNote;
		private boolean finishedWell;
		private int done, skipped, steps;
		/** [breakFloor]: cells left alone because a block sits on them, as "f1 r0 (stone)". */
		private final List<String> inTheWay = new ArrayList<>();
		private boolean steppedDown;
		private final List<int[]> deferred = new ArrayList<>();
		private int retries;

		Plan(String kind, int w, int h, int f0, int r0, int n, Mannequin m) {
			this.kind = kind;
			this.w = w;
			this.h = h;
			this.f0 = f0;
			this.r0 = r0;
			this.n = n;
			Vec3 p = Motor.serverPos(m);
			this.origin = BlockPos.containing(p.x, p.y + 1e-4, p.z);
			this.frameYaw = 90f * Math.round(Motor.yaw() / 90f);
			float rad = frameYaw * Mth.DEG_TO_RAD;
			this.fx = Math.round(-Mth.sin(rad));
			this.fz = Math.round(Mth.cos(rad));
			this.rx = Math.round(-Mth.cos(rad));
			this.rz = Math.round(-Mth.sin(rad));
			todo.add(turn(frameYaw));
			switch (kind) {
				case "breakfloor" -> planBreakFloor();
				case "buildfloor" -> planBuildFloor();
				case "buildwall" -> planBuildWall();
				case "breakwall" -> planBreakWall();
				case "tunnel" -> planTunnel();
				case "bridge", "speedbridge" -> todo.add(new Actions.Spec(kind.equals("bridge") ? "[bridge]" : "[speedBridge]", Actions.Kind.BRIDGE,
					null, null, 0, 0, n, kind.equals("bridge") ? 'n' : 'f'));
				default -> planUpStairs();
			}
		}

		// ---- what the executor in Actions calls ----

		/** The next child step, or null when the plan is over (summary() says how it went). */
		Actions.@Nullable Spec next(Mannequin m, ClientLevel level) {
			while (stop == null) {
				Object o = todo.pollFirst();
				if (o == null) {
					finishedWell = true;
					return null;
				}
				if (o instanceof Actions.Spec s) {
					return s;
				}
				String why = ((Check) o).run(m, level);
				if (why != null) {
					stop = why;
				}
			}
			return null;
		}

		/** A child step ended: anything but its success note stops the plan with that note. */
		void result(Actions.Spec s, @Nullable String note) {
			String n = note == null ? "" : note;
			lastNote = n;
			boolean ok = switch (s.kind()) {
				case TURN -> n.startsWith("now facing");
				case MOVE -> n.startsWith("reached") || s.raw().equals(MAY_STOP) && (n.startsWith("blocked") || n.startsWith("gave up"));
				case AIM_BLOCK -> n.startsWith("aiming at block") && !n.contains("out of reach");
				case AIM_POINT -> n.equals("aimed");
				case MINE -> n.startsWith("broke");
				case USE, JUMP_PLACE -> n.startsWith("placed");
				case BRIDGE -> n.startsWith("bridged") && !n.contains("stopped");
				default -> true;
			};
			if (ok && (s.kind() == Actions.Kind.USE || s.kind() == Actions.Kind.JUMP_PLACE || s.kind() == Actions.Kind.MINE)) {
				done++;
			}
			if (!ok) {
				stop = (n.isEmpty() ? "a step failed" : n) + " (at " + s.raw() + ")";
			}
		}

		String summary(Mannequin m) {
			String what = switch (kind) {
				case "breakfloor" -> String.format(Locale.ROOT, "broke %d blocks digging out the %dx%d floor at f%d r%d%s%s", done, w, h, f0, r0,
					inTheWay.isEmpty() ? "" : "; left " + inTheWay.size() + " cell" + (inTheWay.size() == 1 ? "" : "s") + " with a block on top, in the way: "
						+ String.join(", ", inTheWay),
					Motor.serverPos(m).y < origin.getY() - 0.5 ? "; you're 1 lower now" : "");
				case "buildfloor" -> String.format(Locale.ROOT, "placed %d floor blocks of the %dx%d at f%d r%d (%d were already there)", done, w, h, f0, r0, skipped);
				case "buildwall" -> String.format(Locale.ROOT, "placed %d blocks of the %dx%d wall at f%d r%d (%d were already there)", done, w, h, f0, r0, skipped);
				case "breakwall" -> String.format(Locale.ROOT, "broke %d blocks of the %dx%d wall at f%d r%d (%d cells were already empty)", done, w, h, f0, r0, skipped);
				case "tunnel" -> String.format(Locale.ROOT, "tunneled %d of %d blocks (broke %d)", steps, n, done);
				case "bridge", "speedbridge" -> lastNote != null ? lastNote : "bridged nothing";
				default -> {
					Vec3 p = Motor.serverPos(m);
					yield String.format(Locale.ROOT, "climbed %d blocks over %d forward", Math.max(0, Math.round(p.y - origin.getY())),
						Math.max(0, Math.round((p.x - origin.getX() - 0.5) * fx + (p.z - origin.getZ() - 0.5) * fz)));
				}
			};
			return what + (stop != null && !what.contains("stopped") ? "; stopped: " + stop : finishedWell || stop != null ? "" : "; stopped");
		}

		// ---- frame ----

		BlockPos cell(int f, int r, int u) {
			return origin.offset(f * fx + r * rx, u, f * fz + r * rz);
		}

		private String at(Mannequin m, BlockPos p) {
			return Uses.offset(m, Vec3.atBottomCenterOf(p));
		}

		private static boolean solid(ClientLevel level, BlockPos p) {
			BlockState st = level.getBlockState(p);
			return !st.isAir() && !st.canBeReplaced() && !st.getCollisionShape(level, p).isEmpty();
		}

		private static boolean open(ClientLevel level, BlockPos p) {
			BlockState st = level.getBlockState(p);
			return st.getCollisionShape(level, p).isEmpty() && st.getFluidState().isEmpty();
		}

		/** Lava or water in or next to the cell: a player would see it and stop. */
		private static @Nullable String fluidNear(ClientLevel level, BlockPos p) {
			for (BlockPos q : List.of(p, p.above(), p.below(), p.north(), p.south(), p.east(), p.west())) {
				var fs = level.getFluidState(q);
				if (fs.typeHolder().is(FluidTags.LAVA)) {
					return "lava";
				}
				if (fs.typeHolder().is(FluidTags.WATER)) {
					return "water";
				}
			}
			return null;
		}

		// ---- child steps ----

		private static Actions.Spec turn(float yaw) {
			return new Actions.Spec("[face] " + Vision.num(Mth.wrapDegrees(yaw)), Actions.Kind.TURN, null, null, yaw, Float.NaN, 0, 'a');
		}

		private static Actions.Spec move(Actions.Dir dir, Actions.Gait gait, double blocks) {
			return new Actions.Spec("[plan move]", Actions.Kind.MOVE, dir, gait, 0, 0, blocks, 'b');
		}

		/** A move that may be cut short: blocked, the plan carries on from where it stopped (result()). */
		private static final String MAY_STOP = "[plan move, may stop short]";

		private static Actions.Spec moveMayStop(Actions.Dir dir, Actions.Gait gait, double blocks) {
			return new Actions.Spec(MAY_STOP, Actions.Kind.MOVE, dir, gait, 0, 0, blocks, 'b');
		}

		/** Aim at a block; with walk, the walk key stays held meanwhile (a player's W + attack rhythm). */
		private static Actions.Spec aimBlock(BlockPos p, boolean walk) {
			return new Actions.Spec("[aimAtBlock] " + p.getX() + " " + p.getY() + " " + p.getZ(), Actions.Kind.AIM_BLOCK,
				walk ? Actions.Dir.FORWARD : null, walk ? Actions.Gait.WALK : null, p.getX(), p.getZ(), p.getY(), 'n');
		}

		private static Actions.Spec mine(boolean walk) {
			return new Actions.Spec("[mine]", Actions.Kind.MINE, walk ? Actions.Dir.FORWARD : null, walk ? Actions.Gait.WALK : null, 0, 0, 0, 's');
		}

		/** Keep walking forward for a few ticks (into the cell just opened). */
		private static Actions.Spec walkFor(int ticks) {
			return new Actions.Spec("[walk on]", Actions.Kind.WAIT, Actions.Dir.FORWARD, Actions.Gait.WALK, 0, 0, ticks, 't');
		}

		private static Actions.Spec use() {
			return new Actions.Spec("[use]", Actions.Kind.USE, null, null, 0, 0, 0, 's');
		}

		private static Actions.Spec aimPoint(Vec3 p) {
			return new Actions.Spec("[plan aim]", Actions.Kind.AIM_POINT, null, null, (float) p.x, (float) p.z, p.y, 'n');
		}

		/** The client hears about a placed or broken block a tick or two later; checks after that wait for it. */
		private static Actions.Spec settle(boolean walk) {
			return new Actions.Spec("[wait] 4t", Actions.Kind.WAIT, walk ? Actions.Dir.FORWARD : null, walk ? Actions.Gait.WALK : null, 0, 0, 4, 't');
		}

		private static Actions.Spec jumpPlace(Vec3 p) {
			return new Actions.Spec("[plan jump-place]", Actions.Kind.JUMP_PLACE, null, null, (float) p.x, (float) p.z, p.y, 'n');
		}

		/** Puts these at the front of the queue, in order. */
		private void front(Object... items) {
			for (int i = items.length - 1; i >= 0; i--) {
				todo.addFirst(items[i]);
			}
		}

		/**
		 * Walk to the center of frame cell (f, r), facing yaw. Measured from where it is now; with recenter, checked
		 * again at a sneak (only for squeezing into a 1-wide gap); without, one plain walk, as a player moves.
		 */
		private Check walkTo(int f, int r, float yaw, boolean recenter) {
			return walkTo(f, r, yaw, recenter ? 0 : 2);
		}

		private Check walkTo(int f, int r, float yaw, int pass) {
			return walkTo(f, r, yaw, pass, false);
		}

		/** mayStop: a blocked walk leaves the mannequin where it got to, and the plan goes on from there. */
		private Check walkTo(int f, int r, float yaw, int pass, boolean mayStop) {
			return (m, level) -> {
				BlockPos target = cell(f, r, 0);
				Vec3 p = Motor.serverPos(m);
				double dx = target.getX() + 0.5 - p.x, dz = target.getZ() + 0.5 - p.z;
				float rad = yaw * Mth.DEG_TO_RAD;
				double along = dx * -Mth.sin(rad) + dz * Mth.cos(rad);
				double side = dx * -Mth.cos(rad) + dz * -Mth.sin(rad);
				List<Object> steps = new ArrayList<>();
				if (Math.abs(Mth.wrapDegrees(yaw - Motor.yaw())) > 0.5f) {
					steps.add(turn(yaw));
				}
				Actions.Gait g = pass == 1 ? Actions.Gait.SNEAK : Actions.Gait.WALK;
				if (Math.abs(along) > (pass >= 2 ? 0.3 : 0.08)) {
					Actions.Dir d = along > 0 ? Actions.Dir.FORWARD : Actions.Dir.BACK;
					steps.add(mayStop ? moveMayStop(d, g, Math.abs(along)) : move(d, g, Math.abs(along)));
				}
				if (Math.abs(side) > (pass >= 2 ? 0.3 : 0.08)) {
					Actions.Dir d = side > 0 ? Actions.Dir.RIGHT : Actions.Dir.LEFT;
					steps.add(mayStop ? moveMayStop(d, g, Math.abs(side)) : move(d, g, Math.abs(side)));
				}
				if (!steps.isEmpty() && pass < 1) {
					steps.add(walkTo(f, r, yaw, pass + 1));
				}
				front(steps.toArray());
				return null;
			};
		}

		/** Mine the block (walk key held if walk), then stop if that let lava or water show. Sand falling back in is mined again. */
		private Check mineCell(BlockPos p, int tries, boolean walk) {
			return (m, level) -> {
				if (open(level, p)) {
					return null;
				}
				var fs = level.getFluidState(p);
				if (!fs.isEmpty()) {
					return (fs.typeHolder().is(FluidTags.LAVA) ? "lava" : "water") + " at " + at(m, p);
				}
				if (tries > 6) {
					return "the block at " + at(m, p) + " keeps falling back in";
				}
				front(aimBlock(p, walk), mine(walk), settle(walk), (Check) (m2, l2) -> {
					String fluid = fluidNear(l2, p);
					return fluid != null ? fluid + " next to " + at(m2, p) : null;
				}, mineCell(p, tries + 1, walk));
				return null;
			};
		}

		/**
		 * The face to click to put the held block into cell t: a solid neighbor's face that looks at t, that the eyes
		 * see within reach, as a player would. Null when none is in sight from here.
		 */
		private static @Nullable Vec3 faceToClick(Mannequin m, ClientLevel level, BlockPos t) {
			Vec3 eye = m.getEyePosition();
			Vec3 best = null;
			double bestDist = Double.MAX_VALUE;
			for (Direction d : Direction.values()) {
				BlockPos nb = t.relative(d);
				if (!solid(level, nb)) {
					continue;
				}
				Direction face = d.getOpposite();
				Vec3 p = Vec3.atCenterOf(nb).add(face.getStepX() * 0.49, face.getStepY() * 0.49, face.getStepZ() * 0.49);
				double dist = eye.distanceTo(p);
				if (dist > Hands.BLOCK_REACH - 0.05 || dist >= bestDist) {
					continue;
				}
				BlockHitResult hit = level.clip(new ClipContext(eye, p.add(p.subtract(eye).normalize().scale(0.05)),
					ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, m));
				if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(nb) && hit.getDirection() == face) {
					best = p;
					bestDist = dist;
				}
			}
			return best;
		}

		private static boolean holdingBlock() {
			return Inventory.held().getItem() instanceof BlockItem;
		}

		private static final String NO_BLOCKS = "out of blocks to place (hold them first: [slot] n)";

		// ---- the plans ----

		/** Rows of w cells forward from (f0, r0), h rows to the right, zigzag: every other row runs back. */
		private List<int[]> zigzag() {
			List<int[]> cells = new ArrayList<>();
			for (int i = 0; i < h; i++) {
				for (int j = 0; j < w; j++) {
					cells.add(new int[] {i % 2 == 0 ? f0 + j : f0 + w - 1 - j, r0 + i, i});
				}
			}
			return cells;
		}

		/**
		 * Dig the floor layer out as a player does: the first block from above, step down into it, then W + attack
		 * held, mining the next floor block ahead and walking on as it breaks; at a row's end the next row's first
		 * block is beside, then the row runs back. Claude ends 1 lower.
		 */
		private void planBreakFloor() {
			List<int[]> cells = zigzag();
			todo.add(walkTo(f0 - 1, r0, frameYaw, false));
			for (int k = 0; k < cells.size(); k++) {
				int[] c = cells.get(k);
				BlockPos floor = cell(c[0], c[1], -1), above = cell(c[0], c[1], 0);
				todo.add((Check) (m, level) -> {
					// Checked before mining, not after: mining first opened a hole into the drop under a 1-block floor (2026-12-09).
					if (!solid(level, floor.below())) {
						return "a drop under " + at(m, floor) + " (more than 1 deep)";
					}
					// Only cells with nothing on them: a block on a floor cell is left, and so is the cell, and the summary
					// says where (since 2026-12-15). It used to mine the block on top first, which couldn't dig
					// down through rock anyway (a second block above hid the floor cell).
					if (!open(level, above)) {
						// In the plan's own frame, like "the 2x2 floor at f1 r0": Claude may have stepped down since it started.
						inTheWay.add("f" + c[0] + " r" + c[1] + " (" + Vision.blockId(level.getBlockState(above)) + " on it)");
						return null;
					}
					if (open(level, floor)) {
						skipped++;
						return null;
					}
					boolean first = !steppedDown;
					List<Object> s = new ArrayList<>();
					s.add(mineCell(floor, 0, !first));
					if (first) {
						steppedDown = true;
						s.add(walkFor(8)); // step down into the first hole
					}
					front(s.toArray());
					return null;
				});
			}
			todo.add(walkFor(6));
		}

		/**
		 * Fill the empty floor cells like a player: from where Claude stands, every cell it can click a face for, nearest
		 * first; only when none is in reach, walk next to the nearest one left.
		 */
		private void planBuildFloor() {
			todo.add(walkTo(f0 - 1, r0, frameYaw, false));
			todo.add(fillPass(0));
		}

		private Check fillPass(int walks) {
			return (m, level) -> {
				List<BlockPos> left = new ArrayList<>();
				for (int[] c : zigzag()) {
					BlockPos t = cell(c[0], c[1], -1);
					if (!solid(level, t)) {
						left.add(t);
					}
				}
				if (left.isEmpty()) {
					skipped = w * h - done;
					return null;
				}
				if (!holdingBlock()) {
					return NO_BLOCKS;
				}
				Vec3 eye = m.getEyePosition();
				left.sort(Comparator.comparingDouble(t -> Vec3.atCenterOf(t).distanceToSqr(eye)));
				for (BlockPos t : left) {
					Vec3 face = faceToClick(m, level, t);
					if (face != null) {
						front(aimPoint(face), use(), settle(false), fillPass(walks));
						return null;
					}
				}
				if (walks > 2 * w * h) {
					return "can't see a block face to place against for " + at(m, left.get(0));
				}
				// Nothing in reach: walk to a standing spot next to the nearest empty cell (its floor solid, room above).
				BlockPos t = left.get(0);
				for (Direction d : List.of(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)) {
					BlockPos stand = t.relative(d).above();
					if (solid(level, stand.below()) && open(level, stand) && open(level, stand.above())) {
						int[] fr = frameOf(stand);
						front(walkTo(fr[0], fr[1], frameYaw, false), fillPass(walks + 1));
						return null;
					}
				}
				return "no place to stand within reach of " + at(m, t) + " ([bridge] out to it first)";
			};
		}

		private int[] frameOf(BlockPos p) {
			int dx = p.getX() - origin.getX(), dz = p.getZ() - origin.getZ();
			return new int[] {dx * fx + dz * fz, dx * rx + dz * rz};
		}

		/**
		 * A wall as a player builds one: the first column bottom-up from about 2 back (its third block by jump-place), then strafing along
		 * about 3 back, each next column top-down against the side of the last one.
		 */
		private void planBuildWall() {
			todo.add((Check) (m, level) -> holdingBlock() ? null : NO_BLOCKS);
			for (int i = 0; i < w; i++) {
				int r = r0 + i;
				int back = i == 0 ? 2 : 3;
				// Walk to the column's spot, 2 or 3 back: from in line with the column, the side faces of the cells beside it can
				// be seen to place against (skipping this walk on open ground left two cells of a 3x3 wall unplaceable,
				// test_plans 2026-12-16). Where the walk is blocked (a 3x3 room with a table, where it used to stop the plan after
				// 0.06-0.52 blocks, 2026-12-11), it builds from where it got to, with the room's walls to place against.
				todo.add(walkTo(f0 - back, r, frameYaw, 2, true));
				for (int k = 0; k < h; k++) {
					todo.add(wallCell(r, i == 0 ? k : h - 1 - k));
				}
			}
			todo.add((Check) (m, level) -> retryDeferred());
		}

		private Check wallCell(int r, int u) {
			BlockPos t = cell(f0, r, u);
			return (m, level) -> {
				if (solid(level, t)) {
					skipped++;
					return null;
				}
				if (!holdingBlock()) {
					return NO_BLOCKS;
				}
				Vec3 face = faceToClick(m, level, t);
				if (face != null) {
					front(aimPoint(face), use(), settle(false));
					return null;
				}
				// The top of the block below is above eye level but below a jump's: jump and place at the top.
				BlockPos below = t.below();
				if (solid(level, below) && below.getY() + 1 - Motor.serverPos(m).y <= 2.6) {
					front(jumpPlace(new Vec3(below.getX() + 0.5, below.getY() + 0.99, below.getZ() + 0.5)), settle(false));
					return null;
				}
				deferred.add(new int[] {r, u});
				return null;
			};
		}

		private @Nullable String retryDeferred() {
			if (deferred.isEmpty()) {
				return null;
			}
			if (retries++ > 0) {
				return deferred.size() + " cells too high to reach with nothing beside them (stand higher to place them)";
			}
			List<int[]> again = new ArrayList<>(deferred);
			deferred.clear();
			for (int[] c : again) {
				todo.add(walkTo(f0 - 3, c[0], frameYaw, false));
				todo.add(wallCell(c[0], c[1]));
			}
			todo.add((Check) (m, level) -> retryDeferred());
			return null;
		}

		/** A player's way: row by row from the top, sweeping across and back, about 3 back, strafing only when out of reach. */
		private void planBreakWall() {
			// A player works a wall from about 3 back; when every cell is in reach already, it stays put, since the room to
			// back up may not be there (glass 1 behind stops the walk back, and the plan with it).
			todo.add((Check) (m, level) -> {
				for (int u = 0; u < h; u++) {
					for (int i = 0; i < w; i++) {
						if (m.getEyePosition().distanceTo(Vec3.atCenterOf(cell(f0, r0 + i, u))) > Hands.BLOCK_REACH - 0.4) {
							front(walkTo(f0 - 3, r0 + (w - 1) / 2, frameYaw, false));
							return null;
						}
					}
				}
				return null;
			});
			for (int u = h - 1; u >= 0; u--) {
				boolean back = (h - 1 - u) % 2 == 1;
				for (int i = 0; i < w; i++) {
					int r = back ? r0 + w - 1 - i : r0 + i;
					BlockPos t = cell(f0, r, u);
					todo.add((Check) (m, level) -> {
						if (open(level, t)) {
							skipped++;
							return null;
						}
						if (m.getEyePosition().distanceTo(Vec3.atCenterOf(t)) > Hands.BLOCK_REACH - 0.4) {
							front(walkTo(f0 - 3, r, frameYaw, false), mineCell(t, 0, false));
						} else {
							front(mineCell(t, 0, false));
						}
						return null;
					});
				}
			}
		}

		/** A 1-wide, 2-high tunnel: head block, feet block, walk key held all along so the body follows the face in. */
		private void planTunnel() {
			todo.add(walkTo(0, 0, frameYaw, true)); // centered once, to fit the 1-wide hole
			for (int i = 1; i <= n; i++) {
				BlockPos feet = cell(i, 0, 0), head = cell(i, 0, 1), floor = cell(i, 0, -1);
				int ii = i;
				todo.add((Check) (m, level) -> {
					if (!solid(level, floor)) {
						return "no floor under " + at(m, feet);
					}
					front(mineCell(head, 0, true), mineCell(feet, 0, true), (Check) (m2, l2) -> {
						steps = ii;
						return null;
					});
					return null;
				});
			}
			todo.add(walkFor(6));
		}

		/**
		 * Up 1-high steps in one go, W and jump held (a player jumps about every 8 ticks), to the first block that is 2
		 * high (where a player stops), a drop, no headroom, or n blocks.
		 */
		private void planUpStairs() {
			todo.add(upStairsLeg(TRIES));
		}

		/**
		 * One go up the stairs from where Claude stands. A jump can fall short (the last one can, on stairs that start
		 * with a flat block; seen 2026-12-09), so after the walk it checks the height reached and goes again from there, up to
		 * {@code tries} more times. The steps it reports are the height gained, not the plan.
		 */
		private static final double STEP_UP = 0.6, JUMP_UP = 1.25; // a player's step height, and the top of a jump
		private static final int TRIES = 4; // goes at the stairs; a delay that just got shorter lets go of the keys too early

		/** The height a body stands at in a column, from a jump above y down to about a block below; NaN for nothing there. */
		private static double standAt(ClientLevel level, int x, int z, double y) {
			for (int cy = Mth.floor(y + JUMP_UP); cy >= Mth.floor(y) - 2; cy--) {
				BlockPos c = new BlockPos(x, cy, z);
				var shape = level.getBlockState(c).getCollisionShape(level, c);
				if (!shape.isEmpty()) {
					return cy + shape.max(Direction.Axis.Y);
				}
			}
			return Double.NaN;
		}

		/** Room for a standing body in the middle of a column, from one height up to standing at another. */
		private static boolean room(ClientLevel level, int x, int z, double from, double to) {
			return level.noCollision(new net.minecraft.world.phys.AABB(x + 0.2, from + 1e-3, z + 0.2, x + 0.8, to + 1.8 - 1e-3, z + 0.8));
		}

		/** After the walk: on from here if it fell short of the top, else the reason it stops (null: done). */
		private Check upStairsTop(double end, int tries, String reason) {
			return (m, level) -> {
				if (Motor.serverPos(m).y < end - 0.5 && tries > 0) {
					front(upStairsLeg(tries - 1));
					return null;
				}
				return reason;
			};
		}

		private Check upStairsLeg(int tries) {
			return (m, level) -> {
				Vec3 p = Motor.serverPos(m);
				int x = Mth.floor(p.x), z = Mth.floor(p.z);
				double y = p.y;
				int k = 0, ups = 0, lastStep = 0;
				boolean drop = false;
				String why = null;
				while (k < n) {
					// By the height a body stands at in the next column, so snow layers, slabs and paths count for what they
					// are: every snow layer used to read as open air, and a snowy slope as a drop (2026-12-18).
					BlockPos ahead = BlockPos.containing(x + fx + 0.5, y + 1e-4, z + fz + 0.5);
					double top = standAt(level, x + fx, z + fz, y);
					double rise = top - y;
					if (rise > JUMP_UP) {
						if (k == 0) {
							why = "the block ahead at " + at(m, ahead) + " is 2 high: face the low end of the stairs";
						} else if (ups == 0 && tries == TRIES) {
							why = "no steps up ahead, only a 2-high block at " + at(m, ahead) + ": face the low end of the stairs";
						}
						break; // a wall 2 high: the stairs are done
					}
					if (Double.isNaN(top) || rise < -0.99) {
						why = "the floor drops away after the last block you could walk on";
						drop = true;
						break;
					}
					boolean step = rise > STEP_UP; // more than legs lift by themselves: it takes a jump
					if (!room(level, x + fx, z + fz, top, top) || step && !room(level, x, z, y, top)) {
						why = "no room to step up at " + at(m, BlockPos.containing(x + fx + 0.5, top + 1e-4, z + fz + 0.5));
						break;
					}
					String fluid = fluidNear(level, BlockPos.containing(x + fx + 0.5, top + 1e-4, z + fz + 0.5));
					if (fluid != null) {
						why = fluid + " ahead";
						break;
					}
					x += fx;
					z += fz;
					y = top;
					ups += step ? 1 : 0;
					k++;
					lastStep = step ? k : lastStep;
				}
				if (k > 0) {
					// Climb first, then stop with the reason. Returning it here ends the plan before the walk runs, and
					// the result still says "climbed 3 steps" for stairs that end at a drop (seen 2026-12-09).
					String reason = why;
					// To the middle of the last block, and with jump let go once the steps are done: k whole blocks from wherever
					// it stood, jumping all the way, went off the far end (2026-12-23).
					int first = ups > 0 ? lastStep : k;
					double shy = drop ? 0.2 : 0;
					double startX = Mth.floor(p.x) + 0.5, startZ = Mth.floor(p.z) + 0.5, last = k, end = y;
					double off = (startX - p.x) * fx + (startZ - p.z) * fz; // to the middle of the block it stands in
					front(move(Actions.Dir.FORWARD, ups > 0 ? Actions.Gait.JUMP_WALK : Actions.Gait.WALK, first + off - (first == k ? shy : 0)), (Check) (m2, l2) -> {
						Vec3 q = Motor.serverPos(m2);
						double left = last - shy - (q.x - startX) * fx - (q.z - startZ) * fz;
						if (left > 0.4 && first < last) {
							front(move(Actions.Dir.FORWARD, Actions.Gait.WALK, left), upStairsTop(end, tries, reason));
							return null;
						}
						return upStairsTop(end, tries, reason).run(m2, l2);
					});
					return null;
				}
				return why;
			};
		}
	}
}
