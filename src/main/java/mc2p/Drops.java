package mc2p;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * The look's "drops ahead" line (2026-12-23): where the floor falls away by more than 3 blocks, the height a fall
 * starts to hurt at, within 6 blocks ahead. It goes only by the picture. A line of sight that goes down through a column of
 * blocks shows it's open that far, and the block one ends on shows a floor; a column nothing was seen of is never named.
 * A level look at a cliff sees less than 3 blocks down that close, so an opening over 2 deep is named too when its bottom
 * isn't in view, along with the open columns before it.
 */
final class Drops {
	private Drops() {}

	private static final double AHEAD = 6.5, SIDE = 1.5, SAFE = 3, UNSEEN = 2;
	/** Columns kept on each side of the feet, and the heights kept of each: from 1.5 above the feet down, in tenths. */
	private static final int REACH = 8, DEPTH = 640;
	private static final double ABOVE = 1.5;

	private static final class Column {
		final BitSet open = new BitSet(DEPTH);
		/** Heights of the blocks already read: hundreds of lines of sight end on the same one. */
		final java.util.Set<Integer> read = new java.util.HashSet<>();
		/** Tops and bottoms of the blocks seen in it. */
		final List<double[]> solid = new ArrayList<>();
		double fluidTop = Double.NaN;
		String fluid = "";
	}

	/** depth: from the edge down, NaN when no line of sight reached the bottom; open: how far down it was seen open. */
	private record Pit(double depth, double open, String fluid) {}

	private record At(int x, int z, double edge) {}

	/** The line with its newline, or "" when there's no drop to name. Client thread: it reads block states. */
	static String line(Capture c, ClientLevel level) {
		Mannequin m = Avatar.entity();
		if (m == null || Motor.flying() || m.isFallFlying() || m.isPassenger() || m.isInWater()) {
			return "";
		}
		return text(find(c, level));
	}

	private static Map<Integer, Map<Integer, Pit>> find(Capture c, ClientLevel level) {
		int fx = Mth.floor(c.feet.x), fz = Mth.floor(c.feet.z);
		Column[][] cols = new Column[2 * REACH + 1][2 * REACH + 1];
		int gw = 160, gh = 180; // half as many rows missed the thin strips that show of a staircase going down
		for (int gy = 0; gy < gh; gy++) {
			for (int gx = 0; gx < gw; gx++) {
				trace(c, level, cols, fx, fz, (int) ((gx + 0.5) * c.width / gw), (int) ((gy + 0.5) * c.height / gh));
			}
		}
		// Outward from the feet, each column judged from the height one would step into it from: a staircase down isn't a drop.
		float sin = Mth.sin(c.yaw * Mth.DEG_TO_RAD), cos = Mth.cos(c.yaw * Mth.DEG_TO_RAD);
		// Off the cardinals an offset can land in a column whose middle is up to half a block farther out.
		double more = 0.5 * Math.abs(Mth.sin(2 * c.yaw * Mth.DEG_TO_RAD));
		int n = 2 * REACH + 1;
		Pit[][] pits = new Pit[n][n];
		double[][] steps = new double[n][n]; // how far a floor in view is below the one before it
		boolean[][] been = new boolean[n][n];
		ArrayDeque<At> todo = new ArrayDeque<>();
		been[REACH][REACH] = true;
		todo.add(new At(0, 0, c.feet.y));
		while (!todo.isEmpty()) {
			At a = todo.poll();
			for (Direction d : Direction.Plane.HORIZONTAL) {
				int x = a.x + d.getStepX(), z = a.z + d.getStepZ();
				double f = -x * sin + z * cos, r = -x * cos - z * sin;
				if (Math.abs(x) > REACH || Math.abs(z) > REACH || been[x + REACH][z + REACH] || f < -0.5 - more || f > AHEAD + more || Math.abs(r) > SIDE + more) {
					continue;
				}
				been[x + REACH][z + REACH] = true;
				Column col = cols[x + REACH][z + REACH];
				double edge = a.edge;
				if (col != null) {
					if (wall(col, edge)) {
						continue;
					}
					double bottom = bottom(col, c.feet.y, edge), floor = floor(col, edge, bottom);
					boolean wet = !Double.isNaN(col.fluidTop) && col.fluidTop >= bottom - 0.35 && !(floor > col.fluidTop);
					if (wet) {
						floor = col.fluidTop;
					}
					if (floor >= edge - SAFE) {
						steps[x + REACH][z + REACH] = edge - floor;
						edge = floor;
					} else if (!Double.isNaN(floor) || edge - bottom > 0.15) {
						pits[x + REACH][z + REACH] = new Pit(edge - floor, edge - bottom, wet ? col.fluid : "");
					}
				}
				todo.add(new At(x, z, edge));
			}
		}
		// An opening counts when it was seen going down too far, or over 2 deep with no floor in view next to it (looking down
		// a step of 3, its edge hides the near part of the floor below).
		boolean[][] done = new boolean[n][n], named = new boolean[n][n];
		for (int i = 0; i < n * n; i++) {
			List<int[]> group = new ArrayList<>();
			if (pits[i / n][i % n] != null && !done[i / n][i % n]) {
				done[i / n][i % n] = true;
				group.add(new int[] {i / n, i % n});
			}
			boolean deep = false, over2 = false, low = false;
			for (int k = 0; k < group.size(); k++) {
				int gx = group.get(k)[0], gz = group.get(k)[1];
				Pit p = pits[gx][gz];
				deep |= !Double.isNaN(p.depth) || p.open > SAFE + 0.15;
				over2 |= p.open > UNSEEN;
				for (Direction d : Direction.Plane.HORIZONTAL) {
					int x = gx + d.getStepX(), z = gz + d.getStepZ();
					if (x < 0 || z < 0 || x >= n || z >= n) {
						continue;
					}
					low |= steps[x][z] > 0.6;
					if (pits[x][z] != null && !done[x][z]) {
						done[x][z] = true;
						group.add(new int[] {x, z});
					}
				}
			}
			if (deep || over2 && !low) {
				group.forEach(g -> named[g[0]][g[1]] = true);
			}
		}
		Map<Integer, Map<Integer, Pit>> out = new TreeMap<>(); // by r, then f
		for (int r = -(int) SIDE; r <= (int) SIDE; r++) {
			for (int f = 1; f <= (int) AHEAD; f++) {
				int x = Mth.floor(0.5 - f * sin - r * cos) + REACH, z = Mth.floor(0.5 + f * cos - r * sin) + REACH;
				if (named[x][z]) {
					out.computeIfAbsent(r, k -> new TreeMap<>()).put(f, pits[x][z]);
				}
			}
		}
		return out;
	}

	/** Follows one line of sight down through the columns it crosses, to the block it ends on. */
	private static void trace(Capture c, ClientLevel level, Column[][] cols, int fx, int fz, int px, int py) {
		Vec3 p = c.pointAt(px, py);
		Vec3 ray = p != null ? p.subtract(c.camPos) : c.dirAt(px, py).scale(100);
		if (ray.y >= 0) {
			return;
		}
		double flat = ray.horizontalDistance();
		int x = Mth.floor(c.camPos.x), z = Mth.floor(c.camPos.z), sx = ray.x > 0 ? 1 : -1, sz = ray.z > 0 ? 1 : -1;
		double t = 0;
		while (t < 1 && Math.abs(x - fx) <= REACH && Math.abs(z - fz) <= REACH) {
			double tx = ray.x == 0 ? 2 : ((ray.x > 0 ? x + 1 : x) - c.camPos.x) / ray.x, tz = ray.z == 0 ? 2 : ((ray.z > 0 ? z + 1 : z) - c.camPos.z) / ray.z;
			double end = Math.min(1, Math.min(tx, tz));
			// A sliver of a column at its corner says little: a rounded depth can put one in the wrong column.
			if ((end - t) * flat > 0.04 || t == 0 && end == 1) {
				int from = Math.max(0, bin(c.feet.y, c.camPos.y + ray.y * t)), to = Math.min(DEPTH, bin(c.feet.y, c.camPos.y + ray.y * end) + 1);
				if (from < to) {
					column(cols, x - fx, z - fz).open.set(from, to);
				}
			}
			if (tx < tz) {
				x += sx;
			} else {
				z += sz;
			}
			t = end;
		}
		if (p == null) {
			return;
		}
		BlockPos pos = BlockPos.containing(p.add(ray.scale(0.002 / ray.length())));
		if (Math.abs(pos.getX() - fx) > REACH || Math.abs(pos.getZ() - fz) > REACH) {
			return;
		}
		Column col = column(cols, pos.getX() - fx, pos.getZ() - fz);
		if (!col.read.add(pos.getY())) {
			return;
		}
		BlockState s = level.getBlockState(pos);
		var shape = s.getCollisionShape(level, pos);
		if (!shape.isEmpty()) {
			double top = pos.getY() + shape.max(Direction.Axis.Y);
			col.solid.add(new double[] {top, pos.getY() + shape.min(Direction.Axis.Y)});
		}
		// Water and lava: the surface itself, or the bottom seen through clear water.
		for (BlockPos q = shape.isEmpty() ? pos : pos.above(); !level.getFluidState(q).isEmpty(); q = q.above()) {
			var fluid = level.getFluidState(q);
			double top = q.getY() + fluid.getHeight(level, q);
			if (Double.isNaN(col.fluidTop) || top > col.fluidTop) {
				col.fluidTop = top;
				col.fluid = fluid.typeHolder().is(FluidTags.LAVA) ? "lava" : "water";
			}
		}
	}

	private static Column column(Column[][] cols, int x, int z) {
		Column c = cols[x + REACH][z + REACH];
		return c != null ? c : (cols[x + REACH][z + REACH] = new Column());
	}

	private static int bin(double feetY, double y) {
		return (int) Math.floor((feetY + ABOVE - y) * 10);
	}

	/** How far down the column was seen open from this height without a break (a tenth or two can go unseen). */
	private static double bottom(Column col, double feetY, double edge) {
		int last = -1;
		for (int b = Math.max(0, bin(feetY, edge + 0.1)), gap = 0; b < DEPTH && gap <= 3; b++) {
			if (col.open.get(b)) {
				last = b;
				gap = 0;
			} else {
				gap++;
			}
		}
		return last < 0 ? edge : feetY + ABOVE - (last + 1) / 10.0;
	}

	/** The top of the highest block seen in the column that the open part reaches down to, or a step up; NaN for none. */
	private static double floor(Column col, double edge, double bottom) {
		double best = Double.NaN;
		for (double[] s : col.solid) {
			if (s[0] <= edge + 1.25 && s[0] >= bottom - 0.35 && !(best >= s[0])) {
				best = s[0];
			}
		}
		return best;
	}

	/** Something too high to jump onto and too low to walk under. */
	private static boolean wall(Column col, double edge) {
		return col.solid.stream().anyMatch(s -> s[0] > edge + 1.25 && s[1] < edge + 1.8);
	}

	/** "drops ahead: f2-f5 r0 (23 down), f3 r1 (bottom not in view)": runs of columns, the same run side by side as one. */
	private static String text(Map<Integer, Map<Integer, Pit>> pits) {
		Map<String, List<Integer>> runs = new java.util.LinkedHashMap<>();
		pits.forEach((r, row) -> {
			List<Integer> fs = new ArrayList<>(row.keySet());
			for (int i = 0; i < fs.size(); i++) {
				int j = i;
				while (j + 1 < fs.size() && fs.get(j + 1) == fs.get(j) + 1 && Double.isNaN(row.get(fs.get(j + 1)).depth) == Double.isNaN(row.get(fs.get(j)).depth)) {
					j++;
				}
				String key = "f" + fs.get(i) + (j > i ? "-f" + fs.get(j) : "") + "|" + say(fs.subList(i, j + 1).stream().map(row::get).toList());
				runs.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
				i = j;
			}
		});
		List<String> out = new ArrayList<>();
		runs.forEach((key, rs) -> {
			int cut = key.indexOf('|');
			for (int i = 0; i < rs.size(); i++) {
				int j = i;
				while (j + 1 < rs.size() && rs.get(j + 1) == rs.get(j) + 1) {
					j++;
				}
				out.add(key.substring(0, cut) + " r" + rs.get(i) + (j > i ? " to r" + rs.get(j) : "") + " (" + key.substring(cut + 1) + ")");
				i = j;
			}
		});
		return out.isEmpty() ? "" : "drops ahead: " + String.join(", ", out) + "\n";
	}

	private static String say(List<Pit> run) {
		if (Double.isNaN(run.getFirst().depth)) {
			return "bottom not in view"; // a run is all seen or all unseen
		}
		String lo = Vision.num(run.stream().mapToDouble(Pit::depth).min().orElseThrow()), hi = Vision.num(run.stream().mapToDouble(Pit::depth).max().orElseThrow());
		String fluid = run.stream().map(Pit::fluid).filter(f -> !f.isEmpty()).distinct().reduce((a, b) -> a + " and " + b).orElse("");
		return (lo.equals(hi) ? hi : lo + "-" + hi) + " down" + (fluid.isEmpty() ? "" : " to " + fluid);
	}
}
