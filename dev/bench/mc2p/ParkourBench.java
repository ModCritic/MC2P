package mc2p;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Runs Parkour's search without the game: which jumps it finds, their margins, and how long the search takes. See dev/bench/run.sh. */
public final class ParkourBench {
	static Object scene(List<AABB> boxes, Vec3 from, Vec3 target, int side) throws Exception {
		Class<?> c = Class.forName("mc2p.Parkour$Scene");
		Constructor<?> k = c.getDeclaredConstructors()[0];
		k.setAccessible(true);
		return k.newInstance(boxes, from, target, 0.1, 0.42, true, side);
	}

	static AABB block(int x, int y, int z) {
		return new AABB(x, y, z, x + 1, y + 1, z + 1);
	}

	static void run(String name, List<AABB> boxes, Vec3 target, boolean around, int side) throws Exception {
		Method find = Parkour.class.getDeclaredMethod("find", Class.forName("mc2p.Parkour$Scene"), boolean.class);
		find.setAccessible(true);
		long t = System.nanoTime();
		Parkour.Jump j = (Parkour.Jump) find.invoke(null, scene(boxes, new Vec3(0.5, 1, 0.5), target, side), around);
		double ms = (System.nanoTime() - t) / 1e6;
		System.out.printf("%-28s %6.0f ms  %s%n", name, ms, j == null ? "none" : String.format("%d ticks, start %.2f %.2f, margin %.3f, miss %.2f, sprint %s, cost %.3f",
			j.frames().size(), j.startX(), j.startZ(), j.margin(), j.miss(), j.sprint(), j.cost()));
		if (j != null && around && System.getProperty("trace") != null) {
			j.frames().forEach(f -> System.out.printf("   %.3f %.3f %.3f  yaw %.0f  v %.3f %.3f %.3f%n", f.x(), f.y(), f.z(), f.yaw(), f.mx(), f.my(), f.mz()));
		}
	}

	public static void main(String[] a) throws Exception {
		List<AABB> run = new ArrayList<>(List.of(block(0, 0, 3)));
		for (int z = 0; z > -4; z--) {
			run.add(block(0, 0, z));
		}
		for (int k = 1; k <= 2; k++) {
			for (int y = 0; y < 4; y++) {
				run.add(block(0, y, k));
			}
		}
		run("neo 2 thick, a run-up", run, new Vec3(0.5, 1, 3.5), true, 0);
		for (int floor = 2; floor <= 5; floor++) {
			List<AABB> b = new ArrayList<>(List.of(block(0, 0, 5)));
			for (int z = 0; z > -floor; z--) {
				b.add(block(0, 0, z));
			}
			run("gap of 4, " + floor + " blocks of floor", b, new Vec3(0.5, 1, 5.5), false, 0);
		}
		for (int gap = 1; gap <= 4; gap++) {
			run("gap of " + gap, List.of(block(0, 0, 0), block(0, 0, gap + 1)), new Vec3(0.5, 1, gap + 1.5), false, 0);
		}
		for (int floor = 1; floor <= 4; floor += 3) {
			for (int gap = 3; gap <= 5; gap++) {
				List<AABB> b = new ArrayList<>(List.of(block(0, gap == 5 ? 0 : 1, gap + 1)));
				for (int z = 0; z > -floor; z--) {
					b.add(block(0, 0, z));
				}
				run((gap == 5 ? "level, gap " : "up 1, gap ") + gap + ", floor " + floor, b, new Vec3(0.5, gap == 5 ? 1 : 2, gap + 1.5), false, 0);
			}
		}
		run("diagonal, gaps of 3", List.of(block(0, 0, 0), block(4, 0, 4)), new Vec3(4.5, 1, 4.5), false, 0);
		run("up 1, gap 2", List.of(block(0, 0, 0), block(0, 1, 3)), new Vec3(0.5, 2, 3.5), false, 0);
		run("down 3, gap 2", List.of(block(0, 0, 0), block(0, -3, 3)), new Vec3(0.5, -2, 3.5), false, 0);
		run("knight's move", List.of(block(0, 0, 0), block(1, 0, 3)), new Vec3(1.5, 1, 3.5), false, 0);
		run("beside, up 1", List.of(block(0, 0, 0), block(1, 1, 0)), new Vec3(1.5, 2, 0.5), false, 0);
		for (int thick = 1; thick <= 2; thick++) {
			for (int side : new int[] {0, -1, 1}) {
				List<AABB> b = new ArrayList<>(List.of(block(0, 0, 0), block(0, 0, thick + 1)));
				for (int k = 1; k <= thick; k++) {
					for (int y = 0; y < 4; y++) {
						b.add(block(0, y, k));
					}
				}
				run("neo " + thick + " thick, side " + side, b, new Vec3(0.5, 1, thick + 1.5), true, side);
			}
		}
	}
}
