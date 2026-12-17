package mc2p;

import java.util.Locale;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;

/**
 * The mannequin's ears. Listens to the same sound events the subtitle display uses
 * (SoundManager.addListener, like SubtitleOverlay) and keeps those the mannequin is within range of,
 * as subtitle text plus a direction and distance band. Exact positions would let Claude pinpoint
 * mobs through walls, so it gets what headphones give instead.
 *
 * The server only sends a sound to players within its range of it (16 blocks at normal volume,
 * SoundEvent.getRange), so mobs near the mannequin are silent here once your player is that far
 * away; SoundSim works out their sounds and passes them to hear.
 */
public final class Hearing implements SoundEventListener {
	public static final Hearing INSTANCE = new Hearing();
	private static final String[] DIRECTIONS = {"ahead", "ahead-right", "right", "behind-right", "behind", "behind-left", "left", "ahead-left"};

	private static final java.util.Map<String, Long> LAST_URGENT = new java.util.HashMap<>();

	/** A sound being folded: when it was first and last heard, and how many repeats haven't been reported yet. */
	private static final class Fold {
		long last, reported;
		int count;
		Fold(long now) {
			last = now;
			reported = now;
		}
	}

	private static final java.util.Map<String, Fold> FOLDS = new java.util.HashMap<>();
	/** When a creeper's fuse (or any primed sound) was last heard. */
	static volatile long lastFuseMs;

	private Hearing() {}

	@Override
	public void onPlaySound(SoundInstance sound, WeighedSoundEvents events, float range, boolean unused26_4) {
		Component subtitle = events.getSubtitle();
		if (subtitle == null || sound.isRelative()) {
			return;
		}
		hear(sound.getIdentifier(), subtitle, new Vec3(sound.getX(), sound.getY(), sound.getZ()), sound.getSource(), range);
	}

	/**
	 * One sound that may reach the mannequin: played on this client (onPlaySound), or worked out by SoundSim
	 * for a source the server never sent us. Range is how far it carries.
	 */
	static void hear(Identifier sound, Component subtitle, Vec3 src, SoundSource source, double range) {
		Mannequin m = Avatar.entity();
		if (m == null) {
			return;
		}
		Vec3 ear = m.getEyePosition();
		double dist = src.distanceTo(ear);
		if (dist > range) {
			return;
		}
		String key = subtitle.getContents() instanceof TranslatableContents tc ? tc.getKey() : "";
		Vec3 feet = m.position();
		if (key.contains("footsteps") && Math.hypot(src.x - feet.x, src.z - feet.z) < 1.0) {
			return; // its own steps
		}
		if (Hands.ownSound(src)) {
			return; // the block it just broke, placed or used: the action log already says so
		}
		if (Mobs.pokeSound(src, sound.getPath())) {
			return; // the hurt sound of Mobs' noticing poke: no such sound in vanilla
		}
		// Danger wakes Claude at once: hostile mobs (their sounds are in the HOSTILE category), explosions, fuses, shots.
		String id = sound.getPath();
		// Footsteps never wake it, even a hostile mob's (their steps are in the HOSTILE category too): its groans and hisses will.
		boolean danger = !id.contains(".step") && (source == SoundSource.HOSTILE || id.contains("explode")
			|| id.contains("primed") || id.contains("fuse") || id.contains("arrow.shoot") || id.contains("crossbow.shoot"));
		boolean urgent = danger;
		// A groan or hurt sound from a hostile mob already in view isn't news: Claude can see where it is. Without this,
		// Claude on a pillar was woken every 5-10 s by zombies parked below it (2026-11-29). Fuses, explosions and shots stay urgent
		// whoever makes them.
		boolean attackSound = id.contains("explode") || id.contains("primed") || id.contains("fuse") || id.contains("shoot");
		if (id.contains("primed") || id.contains("fuse")) {
			lastFuseMs = System.currentTimeMillis(); // for [ifFuse] reactions (Actions)
		}
		if (urgent && !attackSound && sourceInView(m, src)) {
			urgent = false;
		}
		// The same danger sound wakes Claude at most once per 10 s; a zombie groaning every few seconds isn't news each time.
		long now = System.currentTimeMillis();
		if (urgent && now - LAST_URGENT.getOrDefault(key, 0L) < 10_000) {
			urgent = false;
		} else if (urgent) {
			LAST_URGENT.put(key, now);
		}
		if (source == SoundSource.HOSTILE && !id.contains(".step")) {
			Focus.perceived(dist);
		}
		// Rain, thunder and flowing water or lava are all around, not somewhere: one line with no direction. Without this,
		// one batch during a thunderstorm held about 50 rain lines and buried a fight (2026-12-12).
		boolean ambient = id.startsWith("weather.") || id.contains("ambient") && (id.contains("water") || id.contains("lava"));
		String text = ambient ? "heard " + subtitle.getString() + " around you"
			: "heard " + subtitle.getString() + " (" + describe(src, ear, Motor.yaw(), dist) + ")";
		// Repeats fold: the same sound from the same direction and distance within 10 s (a minute for the ambient ones) adds
		// no line, only a count, reported once a minute at most. The 10 s limit above only keeps repeats from waking
		// Claude; without the fold, a zombie that couldn't reach it still filled every batch (2026-12-12). Explosions, fuses and shots
		// are news each time and never fold.
		if (!attackSound) {
			Fold f = FOLDS.get(text);
			if (f != null && now - f.last < (ambient ? 60_000 : 10_000)) {
				f.last = now;
				f.count++;
				if (now - f.reported >= 60_000) {
					Events.add(text.replaceFirst("^heard ", "still hearing ") + ": " + f.count + " more times in the last "
						+ (now - f.reported) / 1000 + " s", null);
					f.reported = now;
					f.count = 0;
				}
				return;
			}
			FOLDS.put(text, new Fold(now));
			if (FOLDS.size() > 200) {
				FOLDS.values().removeIf(x -> now - x.last > 300_000);
			}
		}
		if (!danger && Focus.hold(text)) {
			return; // a fight is on: this waits for the summary afterwards
		}
		Events.addMerging(text, urgent);
	}

	/** True when a hostile mob at the sound's spot is in the mannequin's view and not behind a block. */
	private static boolean sourceInView(Mannequin m, Vec3 src) {
		var level = net.minecraft.client.Minecraft.getInstance().level;
		if (level == null) {
			return false;
		}
		for (var e : level.getEntities(m, new net.minecraft.world.phys.AABB(src, src).inflate(1.5), Mobs::hostile)) {
			if (Hands.inView(e) && level.clip(new net.minecraft.world.level.ClipContext(m.getEyePosition(), e.getBoundingBox().getCenter(),
					net.minecraft.world.level.ClipContext.Block.VISUAL, net.minecraft.world.level.ClipContext.Fluid.NONE, m)).getType()
					== net.minecraft.world.phys.HitResult.Type.MISS) {
				return true;
			}
		}
		return false;
	}

	/** One of 8 directions ("behind-left") from where the mannequin faces. */
	static String direction(Vec3 src, Vec3 ear, float yaw) {
		double dx = src.x - ear.x, dz = src.z - ear.z;
		// Bearing measured the way Minecraft measures yaw: 0 is south (+z), 90 is west (-x).
		double bearing = Math.toDegrees(Math.atan2(-dx, dz));
		// Yaw grows clockwise seen from above, so a positive relative angle is to the right.
		double rel = Mth.wrapDegrees(bearing - yaw);
		return DIRECTIONS[Math.floorMod((int) Math.round(rel / 45.0), 8)];
	}

	/** "behind-left, near, above": one of 8 directions from where it faces, a distance band, and height. */
	static String describe(Vec3 src, Vec3 ear, float yaw, double dist) {
		double dx = src.x - ear.x, dz = src.z - ear.z;
		String dir = direction(src, ear, yaw);
		String band = dist < 4 ? "close" : dist < 8 ? "near" : dist < 16 ? "mid" : "far";
		double dy = src.y - ear.y;
		String height = dy > 4 ? ", above" : dy < -4 ? ", below" : "";
		if (Math.hypot(dx, dz) < 1.0) {
			dir = dy >= 0 ? "right here" : "right below";
		}
		return String.format(Locale.ROOT, "%s, %s%s", dir, band, height);
	}
}
