package mc2p;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * The blocks the mannequin placed, the way a player remembers what they built: by position and
 * block state, per world, across restarts. It learns of changes only from Claude's own breaking
 * and from what a look actually shows (see {@link #seen}), never by reading the world otherwise.
 * Command fills bigger than {@link #MAX_CELLS} are kept as boxes.
 */
public final class Memory {
	static final int RANGE = 20, MAX_CELLS = 4096;

	record Box(BlockPos from, BlockPos to, String state) {}

	private static String loadedFor;
	private static final Map<BlockPos, String> CELLS = new LinkedHashMap<>();
	private static final List<Box> BOXES = new ArrayList<>();

	private Memory() {}

	// ---- recording ----

	/** A block the mannequin placed and that's still remembered (not a structure's own). */
	static boolean placedByUs(BlockPos p) {
		return CELLS.containsKey(p);
	}

	static void placed(BlockPos p, BlockState s) {
		if (!ensure()) {
			return;
		}
		CELLS.put(p.immutable(), Vision.stateString(s));
		save();
	}

	static void removed(BlockPos p) {
		if (ensure() && CELLS.remove(p) != null) {
			save();
		}
	}

	/** A confirmed /fill or /setblock: cells when small, one box when big. Air fills just forget what was there. */
	static void filled(BlockPos a, BlockPos b, BlockState s) {
		if (!ensure()) {
			return;
		}
		BlockPos lo = BlockPos.min(a, b), hi = BlockPos.max(a, b);
		long n = (long) (hi.getX() - lo.getX() + 1) * (hi.getY() - lo.getY() + 1) * (hi.getZ() - lo.getZ() + 1);
		String id = Vision.stateString(s);
		if (s.isAir() || n <= MAX_CELLS) {
			for (BlockPos p : BlockPos.betweenClosed(lo, hi)) {
				if (s.isAir()) {
					CELLS.remove(p);
				} else {
					CELLS.put(p.immutable(), id);
				}
			}
		} else {
			BOXES.add(new Box(lo, hi, id));
		}
		save();
	}

	/**
	 * After a look: a remembered block the look's picture shows takes the state the picture shows,
	 * and one the view clearly passes through (the depth behind it is farther) is gone. Blocks
	 * hidden behind something else stay as remembered.
	 */
	static void seen(Capture c, ClientLevel level) {
		if (!ensure() || CELLS.isEmpty()) {
			return;
		}
		boolean changed = false;
		for (Map.Entry<BlockPos, String> e : new ArrayList<>(CELLS.entrySet())) {
			BlockPos p = e.getKey();
			Vec3 center = Vec3.atCenterOf(p);
			if (center.distanceTo(c.camPos) > RANGE * 2) {
				continue;
			}
			double[] px = c.project(center);
			if (px == null) {
				continue;
			}
			Vec3 hit = c.pointAt(Math.clamp((int) px[0], 0, c.width - 1), Math.clamp((int) px[1], 0, c.height - 1));
			double toCell = center.distanceTo(c.camPos);
			if (hit == null || hit.distanceTo(c.camPos) > toCell + 0.9) {
				CELLS.remove(p); // the view goes right through where it was
				changed = true;
			} else if (Math.abs(hit.distanceTo(c.camPos) - toCell) < 0.9) {
				String now = Vision.stateString(level.getBlockState(p));
				if (!now.equals(e.getValue()) && !level.getBlockState(p).isAir()) {
					CELLS.put(p, now);
					changed = true;
				}
			}
		}
		if (changed) {
			save();
		}
	}

	// ---- telling Claude ----

	/** One line for a look: how many remembered blocks are near. */
	static String countLine(Mannequin m) {
		if (!ensure()) {
			return "";
		}
		long n = CELLS.keySet().stream().filter(p -> near(m, p)).count();
		long boxes = BOXES.stream().filter(b -> near(m, b.from()) || near(m, b.to())).count();
		if (n == 0 && boxes == 0) {
			return "";
		}
		return "you placed " + n + " block" + (n == 1 ? "" : "s") + (boxes > 0 ? " and " + boxes + " big fill" + (boxes == 1 ? "" : "s") : "")
			+ " within " + RANGE + "; mc2p_built shows them\n";
	}

	/**
	 * Everything placed within 20 blocks, one grid per height, in the look's frame snapped to the
	 * nearest compass direction so rows and columns are whole blocks: rows are f (far first), columns r.
	 */
	static String built(Mannequin m) {
		if (!ensure()) {
			return "not in a world";
		}
		float yaw = 90f * Math.round(Motor.yaw() / 90f);
		double sin = Mth.sin(yaw * Mth.DEG_TO_RAD), cos = Mth.cos(yaw * Mth.DEG_TO_RAD);
		BlockPos feet = BlockPos.containing(m.position().add(0, 1e-4, 0));
		Map<String, Character> legend = new LinkedHashMap<>();
		Map<Long, Character> grid = new HashMap<>();
		int fMin = Integer.MAX_VALUE, fMax = Integer.MIN_VALUE, rMin = Integer.MAX_VALUE, rMax = Integer.MIN_VALUE;
		java.util.TreeSet<Integer> heights = new java.util.TreeSet<>();
		for (Map.Entry<BlockPos, String> e : CELLS.entrySet()) {
			BlockPos p = e.getKey();
			if (!near(m, p)) {
				continue;
			}
			int dx = p.getX() - feet.getX(), dz = p.getZ() - feet.getZ();
			int f = (int) Math.round(dx * -sin + dz * cos), r = (int) Math.round(dx * -cos + dz * -sin), u = p.getY() - feet.getY();
			char ch = legend.computeIfAbsent(e.getValue().replaceFirst("\\[.*", ""), k -> letter(k, legend));
			grid.put(key(f, r, u), ch);
			fMin = Math.min(fMin, f);
			fMax = Math.max(fMax, f);
			rMin = Math.min(rMin, r);
			rMax = Math.max(rMax, r);
			heights.add(u);
		}
		StringBuilder out = new StringBuilder();
		long n = grid.size();
		out.append(String.format(Locale.ROOT, "Placed by you within %d blocks: %d. Facing %s; rows f (forward, far first), columns r (right), per height u, from your feet.%n",
			RANGE, n, Bridge.facing(yaw)));
		if (n > 0) {
			legend.forEach((k, v) -> out.append(v).append(' ').append(k).append("  "));
			out.append(". nothing placed\n");
			for (int u : heights.descendingSet()) {
				out.append(String.format(Locale.ROOT, "%nu%d%s", u, " ".repeat(6)));
				for (int r = rMin; r <= rMax; r++) {
					out.append(String.format(Locale.ROOT, "%4s", "r" + r));
				}
				out.append('\n');
				for (int f = fMax; f >= fMin; f--) {
					out.append(String.format(Locale.ROOT, "   %-6s", "f" + f));
					for (int r = rMin; r <= rMax; r++) {
						out.append(String.format(Locale.ROOT, "%4s", grid.getOrDefault(key(f, r, u), '.')));
					}
					out.append('\n');
				}
			}
		}
		for (Box b : BOXES) {
			if (near(m, b.from()) || near(m, b.to())) {
				out.append(String.format(Locale.ROOT, "%nbig fill: %s from %d %d %d to %d %d %d (not shown cell by cell)", b.state(),
					b.from().getX(), b.from().getY(), b.from().getZ(), b.to().getX(), b.to().getY(), b.to().getZ()));
			}
		}
		return out.toString();
	}

	private static char letter(String id, Map<String, Character> used) {
		String name = id.replaceFirst(".*:", "").toUpperCase(Locale.ROOT);
		for (char ch : (name.replace("_", "") + "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789").toCharArray()) {
			if (Character.isLetterOrDigit(ch) && !used.containsValue(ch)) {
				return ch;
			}
		}
		return '?';
	}

	private static long key(int f, int r, int u) {
		return ((long) (f + 512) << 40) | ((long) (r + 512) << 20) | (u + 512);
	}

	private static boolean near(Mannequin m, BlockPos p) {
		return Vec3.atCenterOf(p).distanceTo(m.position()) <= RANGE + 0.5;
	}

	// ---- storage ----

	private static boolean ensure() {
		String key = Avatar.worldKey();
		if (key == null) {
			return false;
		}
		if (!key.equals(loadedFor)) {
			CELLS.clear();
			BOXES.clear();
			loadedFor = key;
			try {
				Path f = file(key);
				if (Files.exists(f)) {
					JsonObject o = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
					for (var e : o.getAsJsonArray("cells")) {
						JsonArray a = e.getAsJsonArray();
						CELLS.put(new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()), a.get(3).getAsString());
					}
					for (var e : o.getAsJsonArray("boxes")) {
						JsonArray a = e.getAsJsonArray();
						BOXES.add(new Box(new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()),
							new BlockPos(a.get(3).getAsInt(), a.get(4).getAsInt(), a.get(5).getAsInt()), a.get(6).getAsString()));
					}
				}
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p could not read the placed-block memory", e);
			}
		}
		return true;
	}

	private static void save() {
		if (loadedFor == null) {
			return;
		}
		JsonObject o = new JsonObject();
		JsonArray cells = new JsonArray(), boxes = new JsonArray();
		CELLS.forEach((p, s) -> {
			JsonArray a = new JsonArray();
			a.add(p.getX());
			a.add(p.getY());
			a.add(p.getZ());
			a.add(s);
			cells.add(a);
		});
		for (Box b : BOXES) {
			JsonArray a = new JsonArray();
			for (int v : new int[] {b.from().getX(), b.from().getY(), b.from().getZ(), b.to().getX(), b.to().getY(), b.to().getZ()}) {
				a.add(v);
			}
			a.add(b.state());
			boxes.add(a);
		}
		o.add("cells", cells);
		o.add("boxes", boxes);
		try {
			Path f = file(loadedFor);
			Files.createDirectories(f.getParent());
			Files.writeString(f, new Gson().toJson(o), StandardCharsets.UTF_8);
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p could not save the placed-block memory", e);
		}
	}

	/** The same world under a new key: its blocks come along, unless the new key has some of its own. */
	static void adopt(String oldKey, String newKey) {
		try {
			if (Files.isRegularFile(file(oldKey)) && !Files.exists(file(newKey))) {
				Files.copy(file(oldKey), file(newKey));
				if (newKey.equals(loadedFor)) {
					loadedFor = null; // read again
				}
			}
		} catch (java.io.IOException e) {
			Mc2pClient.LOG.warn("mc2p could not carry the placed-block memory over", e);
		}
	}

	private static Path file(String key) {
		return Bridge.infoFile().resolveSibling("placed").resolve(key.replaceAll("[^A-Za-z0-9._-]", "_") + ".json");
	}
}
