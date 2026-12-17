package mc2p;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Fight focus. While the mannequin has perceived a foe (a hostile mob, or a player who hit it first)
 * within {@link #range} blocks (seen it in view, heard it, or been hit by it, in the last 5 s),
 * sounds and view changes that have nothing to do with the fight are held back instead of reaching
 * Claude, and action results carry a short look. When the fight is over, the held events come back as one summary line. Never in creative,
 * where mobs leave the mannequin alone.
 *
 * Still delivered during a fight: damage, hostile mobs' sounds (not their footsteps), explosions,
 * fuses and shots, hostile mobs or players coming into or leaving view, chat and instructions.
 */
public final class Focus {
	/** Blocks. /dev/focus sets it (and enabled) for tests. */
	public static volatile double range = 8;
	public static volatile boolean enabled = true;
	private static final long HOLD_MS = 5000;

	private static long lastPerceivedMs;
	private static long startedMs;
	private static boolean active;
	private static final List<String> HELD = new ArrayList<>();

	private Focus() {}

	public static synchronized boolean active() {
		return active;
	}

	/** A hostile mob was seen, heard or felt this far away. */
	static synchronized void perceived(double dist) {
		if (!enabled || dist > range || Actions.creative()) {
			return;
		}
		long now = System.currentTimeMillis();
		if (!active) {
			active = true;
			startedMs = now;
		}
		lastPerceivedMs = now;
	}

	/** Takes an event that doesn't matter to the fight. False when no fight is on and it should go out as usual. */
	static synchronized boolean hold(String text) {
		if (!active) {
			return false;
		}
		HELD.add(text);
		return true;
	}

	/** Every 5 ticks: a hostile mob in view counts as perceived; 5 s with none ends the fight. */
	static void tick(Minecraft mc) {
		Mannequin m = Avatar.entity();
		ClientLevel level = mc.level;
		if (m == null || level == null || m.isDeadOrDying() || Actions.creative()) {
			end();
			return;
		}
		if (m.tickCount % 5 == 0) {
			Vec3 eye = m.getEyePosition();
			for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(range), Body::foe)) {
				double d = e.distanceTo(m);
				if (d <= range && Hands.inView(e) && level.clip(new ClipContext(eye, e.getBoundingBox().getCenter(), ClipContext.Block.VISUAL,
						ClipContext.Fluid.NONE, m)).getType() == HitResult.Type.MISS) {
					perceived(d);
				}
			}
		}
		synchronized (Focus.class) {
			if (active && System.currentTimeMillis() - lastPerceivedMs > HOLD_MS) {
				end();
			}
		}
	}

	private static synchronized void end() {
		if (!active) {
			return;
		}
		active = false;
		long secs = (System.currentTimeMillis() - startedMs) / 1000;
		if (HELD.isEmpty()) {
			return;
		}
		// "heard Chicken clucks (left, near) x2" counts as 2 of "heard Chicken clucks"; view changes are only counted.
		Map<String, Integer> heard = new LinkedHashMap<>();
		int views = 0;
		List<String> cameIntoView = new ArrayList<>();
		for (String t : HELD) {
			if (t.startsWith("heard ")) {
				int n = t.matches(".* x\\d+$") ? Integer.parseInt(t.replaceFirst(".* x", "")) : 1;
				heard.merge(t.substring(6).replaceFirst(" \\(.*", ""), n, Integer::sum);
			} else if (t.startsWith("saw ")) {
				views++;
				int i = t.indexOf("came into view: ");
				if (i >= 0) {
					String rest = t.substring(i + 16).replaceFirst(";.*", "");
					for (String mob : rest.split(", (?=[a-z_]+ )")) {
						cameIntoView.add(mob.replaceFirst(" \\(.*", ""));
					}
				}
			}
		}
		HELD.clear();
		StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "while you fought (%d s), held back:", secs));
		if (!heard.isEmpty()) {
			s.append(" heard ");
			heard.forEach((what, n) -> s.append(what).append(n > 1 ? " x" + n : "").append(", "));
			s.setLength(s.length() - 2);
			s.append(';');
		}
		if (views > 0) {
			s.append(String.format(Locale.ROOT, " %d view change%s", views, views == 1 ? "" : "s"));
			if (!cameIntoView.isEmpty()) {
				s.append(" (came into view: ").append(String.join(", ", cameIntoView)).append(')');
			}
			s.append(';');
		}
		s.setLength(s.length() - 1);
		Events.add(s.toString(), null);
	}
}
