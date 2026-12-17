package mc2p;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;

/**
 * Every 2 seconds, renders a check frame from the mannequin's eyes and compares its edge-and-depth
 * image with the last one Claude was given. Over 0.5% of pixels changed, or a mob entering or leaving
 * view, becomes an event with the new 640x360 image. Comparing edges and depth (not colors) ignores
 * animated water, fire and lava, and daylight; only things within 100 blocks show up at all.
 *
 * Pauses while an action chain runs and for 2 seconds after: the chain returns its own picture, and
 * that picture becomes the new baseline.
 */
public final class Watcher {
	public static final int W = 640, H = 360;
	public static final double THRESHOLD = 0.005;
	public static volatile boolean enabled = true;

	private static byte[] baseline;
	private static Map<Integer, String> baselineMobs = Map.of();
	private static long nextCheckMs;
	private static volatile boolean checking;

	private Watcher() {}

	/** Client tick. */
	static void tick(Minecraft mc) {
		long now = System.currentTimeMillis();
		if (Actions.busy()) {
			nextCheckMs = now + 2000;
			return;
		}
		if (!enabled || checking || mc.isPaused() || Avatar.entity() == null || now < nextCheckMs) {
			return;
		}
		nextCheckMs = now + 2000;
		checking = true;
		Eyes.request(true).whenComplete((capture, err) -> {
			if (err != null) {
				checking = false;
				return;
			}
			Eyes.WORKER.execute(() -> {
				try {
					check(capture);
				} catch (Exception e) {
					Mc2pClient.LOG.warn("mc2p watcher check failed", e);
				} finally {
					checking = false;
				}
			});
		});
	}

	private static void check(Capture c) {
		byte[] gray = Vision.edgeDepth(c, W, H);
		Map<Integer, String> mobs = mobsOf(c);
		synchronized (Watcher.class) {
			if (baseline == null) {
				baseline = gray;
				baselineMobs = mobs;
				return;
			}
			double changed = Vision.changed(baseline, gray);
			List<String> entered = new ArrayList<>();
			List<String> left = new ArrayList<>();
			mobs.forEach((id, desc) -> {
				if (!baselineMobs.containsKey(id)) {
					entered.add(desc);
				}
			});
			baselineMobs.forEach((id, desc) -> {
				if (!mobs.containsKey(id)) {
					left.add(desc.replaceFirst(" \\(.*", ""));
				}
			});
			if (changed > THRESHOLD || !entered.isEmpty() || !left.isEmpty()) {
				StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "saw %.1f%% of the view change", changed * 100));
				if (!entered.isEmpty()) {
					text.append("; came into view: ").append(String.join(", ", entered));
				}
				if (!left.isEmpty()) {
					text.append("; went out of view: ").append(String.join(", ", left));
				}
				// A hostile mob or a player coming into view wakes Claude; the rest can wait for its next call.
				var level = net.minecraft.client.Minecraft.getInstance().level;
				boolean urgent = level != null && mobs.keySet().stream().filter(id -> !baselineMobs.containsKey(id)).map(level::getEntity)
					.anyMatch(e -> e instanceof net.minecraft.world.entity.monster.Enemy || e instanceof net.minecraft.world.entity.player.Player);
				// During a fight only hostile mobs and players coming or going matter; the rest waits for the summary.
				boolean fightNews = urgent || level != null && baselineMobs.keySet().stream().filter(id -> !mobs.containsKey(id))
					.map(level::getEntity).anyMatch(e -> e instanceof net.minecraft.world.entity.monster.Enemy || e instanceof net.minecraft.world.entity.player.Player);
				if (!fightNews && Focus.hold(text.toString())) {
					// held for the summary
				} else if (urgent) {
					Events.addUrgent(text.toString(), Vision.grayPng(gray, W, H));
				} else {
					Events.add(text.toString(), Vision.grayPng(gray, W, H));
				}
				baseline = gray;
				baselineMobs = mobs;
			}
		}
	}

	/** A look Claude received becomes the new baseline, so the watcher reports only what's new after it. */
	public static void rebase(Capture c) {
		Eyes.WORKER.execute(() -> {
			byte[] gray = Vision.edgeDepth(c, W, H);
			Map<Integer, String> mobs = mobsOf(c);
			synchronized (Watcher.class) {
				baseline = gray;
				baselineMobs = mobs;
			}
		});
	}

	public static synchronized void reset() {
		baseline = null;
		baselineMobs = Map.of();
	}

	private static Map<Integer, String> mobsOf(Capture c) {
		Map<Integer, String> out = new LinkedHashMap<>();
		for (Vision.Mob m : c.mobs) {
			out.put(m.id(), String.format(Locale.ROOT, "%s%s (%s, %.0f m)", m.type(), m.name() != null ? " \"" + m.name() + "\"" : "",
				Vision.offset(c, m.pos()), m.dist()));
		}
		return out;
	}
}
