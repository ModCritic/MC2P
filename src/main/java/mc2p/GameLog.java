package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * The mod's own diagnostic lines about the game, kept in memory for the bridge's /gamelog, so a bug seen in someone's
 * real game (a look that came back nearly empty in a dark tunnel, 2026-12-12) can be read back through the bridge
 * instead of guessed at. Off until a /gamelog call turns it on. Only what the mod saw and decided goes in: never
 * Minecraft's own log (which names the OS, the GPU, Java and folders), and anything that looks like a file path is
 * blanked. The last 2000 lines are kept.
 */
final class GameLog {
	private GameLog() {}

	static volatile boolean on;
	private record Line(long seq, long timeMs, String text) {}
	private static final ArrayDeque<Line> LINES = new ArrayDeque<>();
	private static long seq;

	static synchronized void add(String text) {
		if (!on) {
			return;
		}
		LINES.add(new Line(++seq, System.currentTimeMillis(), redact(text)));
		while (LINES.size() > 2000) {
			LINES.removeFirst();
		}
	}

	/** Paths (home folders, Windows user folders, ~/...) become "<path>". */
	static String redact(String s) {
		return s.replaceAll("(/home/|/Users/|/root/|[A-Za-z]:\\\\Users\\\\|~/)[^\\s)\"',;]*", "<path>");
	}

	static synchronized JsonObject read(long since) {
		JsonObject out = new JsonObject();
		JsonArray arr = new JsonArray();
		long now = System.currentTimeMillis();
		for (Line l : LINES) {
			if (l.seq() > since) {
				JsonObject o = new JsonObject();
				o.addProperty("seq", l.seq());
				o.addProperty("secondsAgo", (now - l.timeMs()) / 1000);
				o.addProperty("text", l.text());
				arr.add(o);
			}
		}
		out.addProperty("on", on);
		out.addProperty("cursor", seq);
		out.add("lines", arr);
		return out;
	}

	/** How many chunk sections the last render drew (LevelRenderer.visibleSections, private in 26.4), or -1. */
	static int drawnSections(Minecraft mc) {
		try {
			var f = net.minecraft.client.renderer.LevelRenderer.class.getDeclaredField("visibleSections");
			f.setAccessible(true);
			return ((java.util.Collection<?>) f.get(mc.levelRenderer)).size();
		} catch (ReflectiveOperationException | RuntimeException e) {
			return -1;
		}
	}

	/**
	 * One capture: its size, how much of it had anything drawn (depth > 0), the sections drawn, the frames it took, its
	 * longest section-graph build (on a background thread, CaptureCull) and its longest frame on the render thread, where,
	 * and the light.
	 */
	static void capture(int w, int h, float[] depth, Vec3 cam, int sections, int frames, double buildMs, double frameMs) {
		if (!on) {
			return;
		}
		int drawn = 0;
		for (float d : depth) {
			if (d > 0) {
				drawn++;
			}
		}
		var level = Minecraft.getInstance().level;
		int light = level == null ? -1 : level.getMaxLocalRawBrightness(BlockPos.containing(cam));
		add(String.format(Locale.ROOT, "capture %dx%d: %.1f%% of pixels drawn, %d sections drawn, %d frames, graph built in %.2f ms "
			+ "(background), longest frame %.1f ms (render thread), eyes at %.1f %.1f %.1f, light %d", w, h,
			100.0 * drawn / Math.max(1, depth.length), sections, frames, buildMs, frameMs, cam.x, cam.y, cam.z, light));
	}
}
