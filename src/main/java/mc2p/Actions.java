package mc2p;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;

/**
 * Parses and runs action chains like "[forwardWalk] 3.5, [rightStrafe] 2 + [jump]".
 * A comma runs steps one after another; a plus runs actions in the same step at once, and the
 * step ends when all of its actions are done. Runs on the client tick, one tick at a time.
 *
 * Default units: movement in blocks, turns in degrees, wait/sneak in seconds, jump as a count.
 * A suffix overrides: "2s" seconds, "40t" ticks, "3b" blocks.
 */
public final class Actions {
	enum Kind { MOVE, TURN, SCAN, PLAN, AIM_POINT, JUMP_PLACE, BRIDGE, JUMP, SNEAK, WAIT, WAIT_BITE, SLOT, DROP, SWAP, ATTACK, MINE, USE, AIM, AIM_BLOCK, PILLAR, REACT,
		FLY, STOP_FLY, LAND, FLY_VERT, GLIDE, SNEAK_LOCK, PARKOUR }
	enum Dir { FORWARD, BACK, LEFT, RIGHT }
	enum Gait { WALK, RUN, SNEAK, SPRINT_JUMP, JUMP_WALK }

	record Spec(String raw, Kind kind, Dir dir, Gait gait, float dYaw, float dPitch, double amount, char unit) {}

	public record Result(boolean ok, String log, String error) {}

	private static final Pattern ACTION = Pattern.compile("\\[\\s*([A-Za-z_\\- ]+?)\\s*]\\s*(-?\\d+(?:\\.\\d+)?)?\\s*(blocks?|b|s|sec|secs|seconds?|t|ticks?|deg|°)?\\s*");

	// ---- parsing ----

	private static final Pattern AIM_BLOCK = Pattern.compile("(?i)\\[\\s*aim\\s*at\\s*block\\s*]\\s*(-?\\d+)\\s+(-?\\d+)\\s+(-?\\d+)\\s*");
	private static final Pattern AIM = Pattern.compile("(?i)\\[\\s*aim\\s*at\\s*]\\s*f?\\s*(-?\\d+(?:\\.\\d+)?)\\s+r?\\s*(-?\\d+(?:\\.\\d+)?)\\s+u?\\s*(-?\\d+(?:\\.\\d+)?)\\s*");

	/** "[ifHealthBelow 8] [turnRight] 180": the marker may carry its number inside the brackets and share a step with what follows. */
	private static final Pattern REACT_MARK = Pattern.compile("(?i)\\[\\s*if\\s*health\\s*below\\s*(-?\\d+(?:\\.\\d+)?)?\\s*]\\s*(-?\\d+(?:\\.\\d+)?)?");
	/** "[ifFuse]" (or "[ifHiss]"): a reaction set off by hearing a creeper's fuse, a sound any player reacts to. */
	private static final Pattern FUSE_MARK = Pattern.compile("(?i)\\[\\s*if\\s*(fuse|hiss)\\s*]");

	/**
	 * "[attack] 3 creeper 1 or zombie": swings, then which mobs. A target is a label from a look ("creeper 1",
	 * "player Steve", "your user") or a kind ("cow", any cow); "or" joins them, since commas split the chain.
	 */
	private static final Pattern ATTACK_AT = Pattern.compile("(?i)\\[\\s*(?:attack|leftclick|hit)\\s*]\\s*(\\d+)?\\s*([A-Za-z_][A-Za-z0-9_ ]*)");

	/** The mobs an [attack] with targets may go for; null without targets (then Body.foe decides). */
	static java.util.function.Predicate<Entity> attackTargets(String raw) {
		Matcher am = ATTACK_AT.matcher(raw.trim());
		if (!am.matches()) {
			return null;
		}
		List<String> wanted = new ArrayList<>();
		for (String t : am.group(2).trim().toLowerCase(Locale.ROOT).split("\\s+or\\s+")) {
			if (!t.isBlank()) {
				wanted.add(t.trim().replaceAll("\\s+", " "));
			}
		}
		return e -> {
			// Mobs, and the other things a click can land on (an end crystal, an item frame, a fireball to hit back).
			if (!(e instanceof LivingEntity l ? l.isAlive() : Hands.pickable(e)) || e.isSpectator() || e == Avatar.entity()) {
				return false;
			}
			String who = Body.who(e).toLowerCase(Locale.ROOT); // "zombie 2", "player steve", "your user"
			String kind = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
			for (String w : wanted) {
				if (who.equals(w) || kind.equals(w) || kind.equals(w.replace(' ', '_'))) {
					return true;
				}
			}
			return false;
		};
	}

	public static List<List<Spec>> parse(String chain) {
		Matcher rm = REACT_MARK.matcher(chain);
		if (rm.find()) {
			String n = rm.group(1) != null ? rm.group(1) : rm.group(2) != null ? rm.group(2) : "6";
			chain = chain.substring(0, rm.start()) + ", [ifHealthBelow] " + n + ", " + chain.substring(rm.end());
		}
		Matcher fm = FUSE_MARK.matcher(chain);
		if (fm.find()) {
			chain = chain.substring(0, fm.start()) + ", [ifHealthBelow] -1, " + chain.substring(fm.end()); // -1: the fuse trigger
		}
		List<List<Spec>> steps = new ArrayList<>();
		for (String stepText : chain.split(",")) {
			if (stepText.isBlank()) {
				continue;
			}
			List<Spec> step = new ArrayList<>();
			for (String part : stepText.split("\\+")) {
				String p = part.trim();
				if (p.isEmpty()) {
					continue;
				}
				Matcher ab = AIM_BLOCK.matcher(p);
				if (ab.matches()) {
					// x and z ride in dYaw and dPitch, y in amount; whole block coordinates fit a float exactly up to 16 million
					step.add(new Spec(p, Kind.AIM_BLOCK, null, null, Integer.parseInt(ab.group(1)), Integer.parseInt(ab.group(3)),
						Integer.parseInt(ab.group(2)), 'n'));
					continue;
				}
				Matcher aim = AIM.matcher(p);
				if (aim.matches()) {
					step.add(new Spec(p, Kind.AIM, null, null, Float.parseFloat(aim.group(1)), Float.parseFloat(aim.group(2)),
						Double.parseDouble(aim.group(3)), 'n'));
					continue;
				}
				if (Parkour.matches(p)) {
					step.add(new Spec(p, Kind.PARKOUR, null, null, 0, 0, 0, 'n'));
					continue;
				}
				if (Plans.matches(p)) {
					step.add(new Spec(p, Kind.PLAN, null, null, 0, 0, 0, 'n'));
					continue;
				}
				Matcher at = ATTACK_AT.matcher(p);
				if (at.matches()) {
					long n = at.group(1) == null ? 1 : Math.max(1, Long.parseLong(at.group(1)));
					step.add(new Spec(p, Kind.ATTACK, null, null, 0, 0, n, 'n'));
					continue;
				}
				Matcher m = ACTION.matcher(p);
				if (!m.matches()) {
					throw new IllegalArgumentException("can't read '" + p + "'; expected like [forwardWalk] 3.5");
				}
				step.add(spec(p, m.group(1), m.group(2), m.group(3)));
			}
			if (!step.isEmpty()) {
				steps.add(step);
			}
		}
		if (steps.isEmpty()) {
			throw new IllegalArgumentException("empty chain");
		}
		return steps;
	}

	private static Spec spec(String raw, String nameIn, String num, String unitIn) {
		String name = nameIn.toLowerCase(Locale.ROOT).replaceAll("[_\\- ]", "");
		Double n = num == null ? null : Double.parseDouble(num);
		char unit = unitIn == null ? 0 : switch (unitIn.toLowerCase(Locale.ROOT)) {
			case "b", "block", "blocks" -> 'b';
			case "t", "tick", "ticks" -> 't';
			case "deg", "°" -> 'd';
			default -> 's';
		};
		return switch (name) {
			case "forwardwalk", "forward", "walk", "walkforward", "w" -> move(raw, Dir.FORWARD, Gait.WALK, n, unit);
			case "forwardrun", "run", "sprint", "runforward", "forwardsprint" -> move(raw, Dir.FORWARD, Gait.RUN, n, unit);
			// Sprinting with jump held: each jump adds vanilla's sprint-jump boost (LivingEntity.jumpFromGround),
			// the fastest a player gets around on foot.
			case "sprintjump", "jumpsprint", "runjump", "sprintjumping" -> move(raw, Dir.FORWARD, Gait.SPRINT_JUMP, n, unit);
			case "forwardsneak", "sneakforward" -> move(raw, Dir.FORWARD, Gait.SNEAK, n, unit);
			case "backwalk", "back", "backward", "backwards", "backwardwalk", "walkback", "s" -> move(raw, Dir.BACK, Gait.WALK, n, unit);
			case "backsneak", "backwardsneak" -> move(raw, Dir.BACK, Gait.SNEAK, n, unit);
			case "leftstrafe", "strafeleft", "left", "a" -> move(raw, Dir.LEFT, Gait.WALK, n, unit);
			case "leftsneak", "sneakleft" -> move(raw, Dir.LEFT, Gait.SNEAK, n, unit);
			case "rightstrafe", "straferight", "right", "d" -> move(raw, Dir.RIGHT, Gait.WALK, n, unit);
			case "rightsneak", "sneakright" -> move(raw, Dir.RIGHT, Gait.SNEAK, n, unit);
			case "turnleft", "lookleft" -> turn(raw, -1, 0, n);
			case "turnright", "lookright" -> turn(raw, 1, 0, n);
			case "lookup", "turnup" -> turn(raw, 0, -1, n);
			case "lookdown", "turndown" -> turn(raw, 0, 1, n);
			// Absolute looks (since 2026-11-30): one mouse movement to a known facing, at the same capped turn speed, so Claude can get
			// back to a facing (a gap it means to seal) after the aim assist turned it away. Yaw as Minecraft gives it:
			// south 0, west 90, north 180, east -90. Pitch: 0 level, positive down.
			// [scan]: one full turn at the capped speed, listing what a player would have seen on the way round
			// (in the open a player flicks round in a second; four looks cost Claude a minute, 2026-11-30).
			case "scan", "lookaround", "scanaround", "turnaround" -> new Spec(raw, Kind.SCAN, null, null, 360f, 0, 360, 'd');
			case "facesouth" -> face(raw, 0f, Float.NaN);
			case "facewest" -> face(raw, 90f, Float.NaN);
			case "facenorth" -> face(raw, 180f, Float.NaN);
			case "faceeast" -> face(raw, -90f, Float.NaN);
			case "face", "faceyaw", "yaw" -> {
				if (n == null) {
					throw new IllegalArgumentException("[face] needs a yaw (south 0, west 90, north 180, east -90) or a direction: [face north]");
				}
				yield face(raw, n.floatValue(), Float.NaN);
			}
			case "pitch", "lookpitch", "facepitch" -> {
				if (n == null) {
					throw new IllegalArgumentException("[pitch] needs degrees: 0 is level, 90 straight down, -90 straight up");
				}
				yield face(raw, Float.NaN, Math.clamp(n.floatValue(), -90f, 90f));
			}
			case "jump", "space" -> new Spec(raw, Kind.JUMP, null, null, 0, 0, n == null ? 1 : Math.max(1, Math.round(n)), 'n');
			case "sneak", "crouch", "shift" -> new Spec(raw, Kind.SNEAK, null, null, 0, 0, n == null ? 1 : n, unit == 't' ? 't' : 's');
			case "sneakon", "crouchon", "startsneaking" -> new Spec(raw, Kind.SNEAK_LOCK, null, null, 0, 0, 1, 'n');
			case "sneakoff", "crouchoff", "stopsneaking", "standup" -> new Spec(raw, Kind.SNEAK_LOCK, null, null, 0, 0, 0, 'n');
			case "sneaktoggle", "togglesneak" -> new Spec(raw, Kind.SNEAK_LOCK, null, null, 0, 0, Motor.sneakLocked ? 0 : 1, 'n');
			case "wait", "idle", "pause" -> new Spec(raw, Kind.WAIT, null, null, 0, 0, n == null ? 1 : n, unit == 't' ? 't' : 's');
			case "waitbite" -> new Spec(raw, Kind.WAIT_BITE, null, null, 0, 0, n == null ? 30 : n, unit == 't' ? 't' : 's');
			case "slot", "hotbar" -> new Spec(raw, Kind.SLOT, null, null, 0, 0, n == null ? 1 : n, 'n');
			case "drop", "q" -> new Spec(raw, Kind.DROP, null, null, 0, 0, n == null ? 1 : n, 'n');
			// Creative flight (Motor.flyTick). [up] and [down] go by blocks, or by time with s or t; dYaw holds the way.
			case "fly", "startflying", "takeoff", "flyon" -> new Spec(raw, Kind.FLY, null, null, 0, 0, 0, 'n');
			case "stopflying", "flyoff" -> new Spec(raw, Kind.STOP_FLY, null, null, 0, 0, 0, 'n');
			case "land" -> new Spec(raw, Kind.LAND, null, null, 0, 0, 0, 'n');
			case "glide", "startgliding", "elytra" -> new Spec(raw, Kind.GLIDE, null, null, 0, 0, 0, 'n');
			case "up", "ascend", "flyup", "rise" -> new Spec(raw, Kind.FLY_VERT, null, null, 1f, 0, n == null ? 1 : n, unit == 's' || unit == 't' ? unit : 'b');
			case "down", "descend", "flydown", "sink" -> new Spec(raw, Kind.FLY_VERT, null, null, -1f, 0, n == null ? 1 : n, unit == 's' || unit == 't' ? unit : 'b');
			case "dropall", "dropstack" -> new Spec(raw, Kind.DROP, null, null, 0, 0, 9999, 'n');
			case "swaphands", "swap", "f" -> new Spec(raw, Kind.SWAP, null, null, 0, 0, 0, 'n');
			// "[ifHealthBelow 8] ...": the steps after it are a reaction planned ahead (see start).
			case "ifhealthbelow", "ifhealthunder", "ifhealth" -> new Spec(raw, Kind.REACT, null, null, 0, 0, n == null ? 6 : n, 'n');
			case "attack", "leftclick", "hit" -> new Spec(raw, Kind.ATTACK, null, null, 0, 0, n == null ? 1 : Math.max(1, Math.round(n)), 'n');
			case "mine", "dig", "break", "holdleftclick" -> new Spec(raw, Kind.MINE, null, null, 0, 0, n == null ? 0 : n, unit == 't' ? 't' : 's');
			// [use] 0.6s holds right click that long (a bow's draw); with no time, a held use runs to its end.
			case "pillar", "pillarup", "towerup" -> new Spec(raw, Kind.PILLAR, null, null, 0, 0, n == null ? 1 : Math.max(1, Math.round(n)), 'n');
			case "use", "rightclick", "interact", "place", "eat", "drink", "draw", "shoot", "throw" ->
				new Spec(raw, Kind.USE, null, null, 0, 0, n == null ? 0 : n, unit == 't' ? 't' : 's');
			default -> throw new IllegalArgumentException("unknown action [" + nameIn + "]");
		};
	}

	private static Spec move(String raw, Dir dir, Gait gait, Double n, char unit) {
		return new Spec(raw, Kind.MOVE, dir, gait, 0, 0, n == null ? 1 : Math.abs(n), unit == 0 || unit == 'd' ? 'b' : unit);
	}

	/** An absolute look: unit 'a', with dYaw/dPitch the facing to turn to (NaN keeps that axis). */
	private static Spec face(String raw, float yaw, float pitch) {
		return new Spec(raw, Kind.TURN, null, null, yaw, pitch, 0, 'a');
	}

	private static Spec turn(String raw, int yawSign, int pitchSign, Double n) {
		float deg = n == null ? 90f : n.floatValue();
		return new Spec(raw, Kind.TURN, null, null, yawSign * deg, pitchSign * deg, deg, 'd');
	}

	// ---- running ----

	private static final class Running {
		final Spec spec;
		int ticks;
		double traveled;
		double traveledAtCheck;
		boolean stalled;
		int releasedAt = -1;
		String outcome;
		boolean calibratable;
		double perTickAtRelease, glideAtRelease, traveledAtRelease;
		int jumpsLeft;
		Uses.Hold hold;
		int holdFor;
		boolean leftGround;
		int airTicks;
		/** Checks in a row a move made no way while jump was held in water, and the ticks [jump] has held it there. */
		int stillRising, fluidTicks;
		int phase, pillared;
		java.util.Map<Integer, Vision.Mob> seen; // [scan]: each mob's latest sighting on the way round
		java.util.Map<Integer, Vision.TagSeen> tags; // [scan]: players whose name tag showed through blocks on the way round
		double baseY;
		boolean tookOff; // [fly] or [up] started the flight
		/** [up], [down]: the furthest seen so far, and the tick that was. */
		double riseSeen;
		int riseTick;
		/** How often it went on after coming up short with nothing in the way. */
		int goOn;
		double sentAtStart = Double.NaN; // Motor.flySentY when an [up] or [down] began
		boolean done;
		String note;
		LivingEntity foe; // [attack]: the mob being fought
		java.util.function.Predicate<Entity> wanted; // [attack] with targets: which mobs it may go for (else Body.foe)
		Plans.Plan plan; // a plan tool, and the child step it is running now
		Running child;
		Parkour.Run jump; // [jumpTo], [stepTo], [neo]
		net.minecraft.core.BlockPos support; // [bridge]: the block the bridge ends at now
		int swings, idle, away, gone, aiming;
		final java.util.Set<Integer> unreachable = new java.util.HashSet<>();
		boolean killed;
		final List<String> hits = new ArrayList<>();

		Running(Spec spec) {
			this.spec = spec;
			this.jumpsLeft = (int) spec.amount;
		}
	}

	private static List<List<Spec>> steps;
	private static int stepIndex;
	private static List<Running> active;
	private static CompletableFuture<Result> future;
	private static StringBuilder log;

	/** Something the running chain caused that belongs in its log rather than the event stream (a pickup). False when no chain runs. */
	static boolean note(String what) {
		if (log == null || future == null || future.isDone()) {
			return false;
		}
		log.append("  ").append(what).append('\n');
		return true;
	}
	private static Vec3 lastPos;

	/** True while a chain is running. */
	public static boolean busy() {
		return steps != null;
	}

	/** The steps after [ifHealthBelow N], run instead of the rest once health drops under N. */
	private static @org.jspecify.annotations.Nullable List<List<Spec>> reaction;
	private static float reactBelow, stopBelow;
	private static long chainStartMs;
	private static boolean reacting;

	public static CompletableFuture<Result> start(String chain) {
		return start(chain, 0f);
	}

	/**
	* Starts a chain. Any chain already running is cut off and reports that it was interrupted.
	* Two ways out of a chain that's going badly, both written by Claude ahead of time (since 2026-11-29; without them,
	* Claude could lose most of its health while a long chain played out):
	* stopBelow > 0 cuts the chain off as soon as health is under it and returns at once; and the steps
	* after an "[ifHealthBelow N]" step are a planned reaction, run in place of whatever is left once
	* health drops under N, and skipped if it never does. stopBelow isn't checked during the reaction.
	*/
	public static CompletableFuture<Result> start(String chain, float floor) {
		Hands.closeShown(); // a container Claude had open closes when it does something else, as a player's screen does
		List<List<Spec>> parsed = parse(chain);
		if (Bed.asleep() && parsed.stream().flatMap(List::stream).anyMatch(x -> x.kind != Kind.WAIT)) {
			Bed.wake("you got up to act"); // a player gets up with Leave Bed before doing anything else
		}
		cancel("interrupted by a new chain");
		reaction = null;
		reacting = false;
		stopBelow = floor;
		chainStartMs = System.currentTimeMillis();
		for (int i = 0; i < parsed.size(); i++) {
			Spec marker = parsed.get(i).stream().filter(x -> x.kind == Kind.REACT).findFirst().orElse(null);
			if (marker != null) {
				reactBelow = (float) marker.amount;
				List<List<Spec>> react = new ArrayList<>();
				List<Spec> rest = new ArrayList<>(parsed.get(i));
				rest.remove(marker);
				if (!rest.isEmpty()) {
					react.add(rest);
				}
				react.addAll(parsed.subList(i + 1, parsed.size()));
				reaction = react;
				parsed = new ArrayList<>(parsed.subList(0, i));
				break;
			}
		}
		steps = parsed;
		stepIndex = -1;
		active = null;
		stopWhy = null;
		log = new StringBuilder();
		future = new CompletableFuture<>();
		lastPos = null;
		return future;
	}

	/** Lets go of right click: walking speed and sprinting come back. */
	static void endUse() {
		Motor.useSpeed = 1f;
		Motor.useCanSprint = true;
	}

	public static void cancel(String why) {
		endUse();
		if (future != null && !future.isDone()) {
			Motor.releaseAll();
			if (active != null) {
				for (Running r : active) {
					if (r.jump != null) {
						r.jump.stop();
					}
					if (r.done) {
						log.append(r.spec.raw).append(" -> ").append(r.note).append('\n');
					} else {
						log.append(r.spec.raw).append(" -> cut off").append(r.plan != null && Avatar.entity() != null ? ": " + r.plan.summary(Avatar.entity())
							: r.hits.isEmpty() ? "" : " after: " + String.join("; ", r.hits)).append('\n');
					}
				}
				active = null;
			}
			future.complete(new Result(false, log.toString(), why));
		}
		steps = null;
		future = null;
	}

	/** Set while an action runs: the chain ends after this tick's updates, with what just finished in its log. */
	private static @org.jspecify.annotations.Nullable String stopWhy;

	/** Ends the running chain after this tick (a tool that broke). A planned reaction ([ifHealthBelow]) runs on. */
	static void stopSoon(String why) {
		if (busy() && !reacting) {
			stopWhy = why;
		}
	}

	private static long clock;
	private static final List<Map.Entry<Long, Runnable>> LATER = new ArrayList<>();

	/** Runs something on the client tick after a delay (button releases). */
	static void later(int ticks, Runnable r) {
		LATER.add(Map.entry(clock + ticks, r));
	}

	static boolean creative() {
		var gm = Minecraft.getInstance().gameMode;
		return gm != null && gm.getPlayerMode() == GameType.CREATIVE;
	}

	static void tick() {
		clock++;
		for (int i = LATER.size() - 1; i >= 0; i--) {
			if (LATER.get(i).getKey() <= clock) {
				LATER.remove(i).getValue().run();
			}
		}
		if (steps == null || future == null) {
			return;
		}
		Mannequin m = Avatar.entity();
		if (m == null) {
			cancel(Body.outOfRange());
			return;
		}
		float health = m.getHealth();
		boolean fuse = reactBelow < 0 && Hearing.lastFuseMs > chainStartMs;
		if (!reacting && reaction != null && (reactBelow < 0 ? fuse : health < reactBelow)) {
			// The planned reaction: drop what's left of the main steps and run Claude's own fallback now.
			if (active != null) {
				for (Running r : active) {
					log.append(r.spec.raw).append(" -> ").append(r.done ? r.note : "cut off").append('\n');
				}
			}
			Motor.releaseAll();
			endUse();
			log.append(reactBelow < 0 ? String.format(Locale.ROOT, "[ifFuse] -> heard a fuse, running the reaction (health %.1f)%n", health)
				: String.format(Locale.ROOT, "[ifHealthBelow %s] -> health %.1f, running the reaction%s%n", Vision.num(reactBelow), health, Body.lastHit()));
			steps = reaction;
			stepIndex = -1;
			active = null;
			reacting = true;
		} else if (!reacting && stopBelow > 0 && health < stopBelow) {
			cancel(String.format(Locale.ROOT, "stopped: health %.1f is under %s%s", health, Vision.num(stopBelow), Body.lastHit()));
			return;
		}
		Vec3 pos = Motor.serverPos(m);
		Vec3 delta = lastPos == null ? Vec3.ZERO : pos.subtract(lastPos);
		lastPos = pos;

		if (active == null || active.stream().allMatch(r -> r.done)) {
			if (active != null) {
				for (Running r : active) {
					log.append(r.spec.raw).append(" -> ").append(r.note).append('\n');
				}
			}
			stepIndex++;
			if (stepIndex >= steps.size()) {
				if (!reacting && reaction != null) {
					log.append(reactBelow < 0 ? "[ifFuse] -> no fuse heard\n" : String.format(Locale.ROOT, "[ifHealthBelow %s] -> not needed (health %.1f)%n", Vision.num(reactBelow), health));
				}
				Motor.releaseAll();
				future.complete(new Result(true, log.toString(), null));
				steps = null;
				return;
			}
			active = new ArrayList<>();
			for (Spec s : steps.get(stepIndex)) {
				Running r = new Running(s);
				active.add(r);
				begin(r);
			}
		}

		// Hold whatever keys the step's unfinished actions want this tick. Sneak first: a click in the same step reads it
		// (placing against a furnace), and it used to be let go of until every action had run (2026-12-18).
		Motor.releaseAll();
		if (active.stream().anyMatch(r -> !r.done && r.releasedAt < 0 && sneaks(r.spec))) {
			Motor.sneak = true;
		}
		for (Running r : active) {
			if (!r.done) {
				update(r, m, delta);
			}
		}
		if (stopWhy != null) {
			String why = "stopped: " + stopWhy;
			stopWhy = null;
			cancel(why);
			return;
		}
		for (Running r : active) {
			if (!r.done && r.releasedAt < 0) {
				hold(r.spec);
			}
		}
	}

	private static void begin(Running r) {
		Kind k = r.spec.kind;
		if (k == Kind.GLIDE) {
			Mannequin gm = Avatar.entity();
			finish(r, gm == null ? "no mannequin" : Glide.start(gm));
			return;
		}
		if (k == Kind.FLY || k == Kind.STOP_FLY || k == Kind.LAND || k == Kind.FLY_VERT) {
			Mannequin fm = Avatar.entity();
			boolean rising = k == Kind.FLY || k == Kind.FLY_VERT && r.spec.dYaw > 0;
			if (fm == null) {
				finish(r, "no mannequin");
			} else if (k == Kind.STOP_FLY) {
				if (Motor.flying()) {
					Motor.stopFlying(fm);
					finish(r, "stopped flying: falling");
				} else {
					finish(r, "you weren't flying");
				}
			} else if (Motor.flying()) {
				if (k == Kind.FLY) {
					finish(r, "already flying");
				}
			} else if (!rising) {
				finish(r, "you're not flying");
			} else if (!creative()) {
				finish(r, "you can only fly in creative mode (your user's game mode)");
			} else if (fm.isPassenger()) {
				finish(r, "you can't fly while riding");
			} else {
				if (Motor.sneakLocked) {
					Motor.sneakLocked = false; // in flight a held sneak goes down
					note("sneak switched off to fly");
				}
				Motor.startFlying(fm);
				r.tookOff = true;
			}
			if (fm != null) {
				r.baseY = Motor.serverPos(fm).y;
			}
			if (r.spec.kind == Kind.FLY) {
				r.sentAtStart = Motor.flySentY();
			}
		}
		if (k == Kind.SNEAK_LOCK) {
			boolean on = r.spec.amount > 0;
			if (on && Motor.flying()) {
				finish(r, "not while flying: held sneak goes down there ([down] n)");
				return;
			}
			Motor.sneakLocked = Motor.sneak = on;
			finish(r, on ? "sneaking until [sneakOff]" : "standing up again");
			return;
		}
		if (r.spec.kind == Kind.SCAN) {
			Motor.turn(360f, 0f);
		}
		if (r.spec.kind == Kind.ATTACK) {
			r.wanted = attackTargets(r.spec.raw);
		}
		if (r.spec.kind == Kind.PLAN) {
			Mannequin pm = Avatar.entity();
			try {
				r.plan = Plans.create(r.spec.raw, pm);
			} catch (IllegalArgumentException e) {
				finish(r, e.getMessage());
			}
		}
		if (r.spec.kind == Kind.AIM_POINT || r.spec.kind == Kind.JUMP_PLACE) {
			Mannequin pm = Avatar.entity();
			Vec3 point = new Vec3(r.spec.dYaw, r.spec.amount, r.spec.dPitch);
			if (pm == null) {
				finish(r, "no mannequin");
			} else if (r.spec.kind == Kind.AIM_POINT) {
				String err = Hands.aimAtPoint(pm, Minecraft.getInstance().level, point, "the face to place against");
				if (err != null) {
					finish(r, err);
				}
			} else {
				// Aim from where the eyes will be at the click (the jump's fourth tick, 1.17 up; see JUMP_PLACE in tick).
				float[] a = Hands.anglesTo(pm.getEyePosition().add(0, 1.17, 0), point);
				Motor.turnTo(a[0], a[1]);
			}
		}
		if (r.spec.kind == Kind.TURN || r.spec.kind == Kind.MOVE || r.spec.kind == Kind.SCAN) {
			// the view changes, so the last aim (or failed aim) no longer points anywhere in particular
			Hands.aimedBlock = null;
			Hands.failedAim = null;
		}
		if (r.spec.kind == Kind.TURN) {
			if (r.spec.unit == 'a') {
				if (!Float.isNaN(r.spec.dYaw)) {
					Motor.turnToYaw(r.spec.dYaw);
				}
				if (!Float.isNaN(r.spec.dPitch)) {
					Motor.turnToPitch(r.spec.dPitch);
				}
			} else {
				Motor.turn(r.spec.dYaw, r.spec.dPitch);
			}
		}
		if (r.spec.kind == Kind.AIM_BLOCK) {
			Mannequin m = Avatar.entity();
			String err = m == null ? "no mannequin" : Hands.aimAtBlock(m, Minecraft.getInstance().level, (int) r.spec.dYaw, (int) r.spec.amount, (int) r.spec.dPitch);
			if (err != null) {
				finish(r, err);
			}
		}
		if (r.spec.kind == Kind.PILLAR) {
			if (!(Inventory.held().getItem() instanceof net.minecraft.world.item.BlockItem)) {
				finish(r, "hold a block to pillar with");
			} else {
				Hands.aimedBlock = null;
				Hands.failedAim = null;
				Motor.turnTo(Motor.yaw(), 90f); // look straight down, as you do to pillar
			}
		}
		if (r.spec.kind == Kind.AIM) {
			Mannequin m = Avatar.entity();
			String err = m == null ? "no mannequin" : Hands.aimAt(m, Minecraft.getInstance().level, r.spec.dYaw, r.spec.dPitch, r.spec.amount);
			if (err != null) {
				finish(r, err);
			}
		}
	}

	private static boolean sneaks(Spec s) {
		return s.kind == Kind.SNEAK || s.kind == Kind.MOVE && s.gait == Gait.SNEAK;
	}

	private static void hold(Spec s) {
		switch (s.kind) {
			case MOVE -> {
				switch (s.dir) {
					case FORWARD -> Motor.forward = true;
					case BACK -> Motor.back = true;
					case LEFT -> Motor.left = true;
					case RIGHT -> Motor.right = true;
				}
				if (s.gait == Gait.RUN || s.gait == Gait.SPRINT_JUMP) Motor.sprint = true;
				if (s.gait == Gait.SPRINT_JUMP || s.gait == Gait.JUMP_WALK) Motor.requestJump(); // held: it jumps again as soon as it lands
				if (s.gait == Gait.SNEAK) Motor.sneak = true;
			}
			case SNEAK -> Motor.sneak = true;
			case FLY_VERT -> {
				if (s.dYaw > 0) {
					Motor.up = true;
				} else {
					Motor.sneak = true;
				}
			}
			case LAND -> Motor.sneak = true;
			case BRIDGE -> {} // sets its own keys each tick
			default -> {
				// A plan's aim, mine or wait can carry a held walk key (a player keeps W down while digging).
				if (s.dir != null) {
					switch (s.dir) {
						case FORWARD -> Motor.forward = true;
						case BACK -> Motor.back = true;
						case LEFT -> Motor.left = true;
						case RIGHT -> Motor.right = true;
					}
				}
			}
		}
	}

	/** For [fly], [up] and [down]: ticks since the body was last seen getting further. */
	private static int still(Running r) {
		if (r.traveled > r.riseSeen + 0.02) {
			r.riseSeen = r.traveled;
			r.riseTick = r.ticks;
		}
		return r.ticks - r.riseTick;
	}

	/** Whether the server's answers have caught up with all that was sent, or stopped coming closer to it (late or blocked). */
	private static boolean settled(Running r, double all, int since) {
		int still = still(r);
		return since > 2 && still > 1 && Math.abs(all - r.traveled) < 0.1 && Math.abs(Motor.flyGlideY()) < 0.05
			|| since > 8 && still > 8 || since > 60;
	}

	private static void update(Running r, Mannequin m, Vec3 delta) {
		Spec s = r.spec;
		r.ticks++;
		switch (s.kind) {
			case FLY -> {
				// Done once the take-off's rise has settled: it comes up about a block from the ground.
				if (!Motor.flying()) {
					finish(r, "flight ended right away");
					return;
				}
				r.traveled += delta.y;
				if (settled(r, Motor.flySentY() - r.sentAtStart, r.ticks)) {
					finish(r, String.format(Locale.ROOT, "flying, %.1f above where you took off", Motor.serverPos(m).y - r.baseY));
				}
			}
			case LAND -> {
				if (!Motor.flying()) {
					finish(r, String.format(Locale.ROOT, "landed, %.1f blocks down", r.baseY - Motor.serverPos(m).y));
				} else if (r.ticks > 1200) {
					finish(r, "still flying after a minute of going down (stuck on something?)");
				} else if (r.ticks % 10 == 0) {
					r.stalled = r.ticks >= 20 && Math.abs(Motor.serverPos(m).y - r.traveledAtCheck) < 0.05;
					r.traveledAtCheck = Motor.serverPos(m).y;
					if (r.stalled) {
						finish(r, "stopped: something under you that isn't ground to land on? (still flying)");
					}
				}
			}
			case FLY_VERT -> {
				boolean upward = s.dYaw > 0;
				r.traveled += upward ? delta.y : -delta.y;
				String did = (r.tookOff ? "took off, " : "") + (upward ? "rose" : "went down");
				int still = still(r);
				if (!Motor.flying()) {
					finish(r, String.format(Locale.ROOT, "%s %.2f blocks and %s", did, r.traveled, upward ? "flight ended" : "landed"));
					return;
				}
				if (r.releasedAt >= 0) {
					double all = (Motor.flySentY() - r.sentAtStart) * (upward ? 1 : -1);
					if (settled(r, all, r.ticks - r.releasedAt)) {
						if (r.outcome.equals("reached") && s.amount - r.traveled > 0.4) {
							if (Motor.against(m, upward)) {
								r.outcome = upward ? "blocked above" : "blocked below"; // all of it was sent before the stop showed
							} else if (++r.goOn <= 4) {
								// The game hung for a moment and only the last of the moves sent meanwhile counted: the rest now.
								r.releasedAt = -1;
								r.sentAtStart = Motor.flySentY() - r.traveled * (upward ? 1 : -1);
								r.riseTick = r.ticks;
								return;
							}
						}
						finish(r, String.format(Locale.ROOT, "%s, %s %.2f blocks", r.outcome, did, r.traveled));
					}
					return;
				}
				if (s.unit == 's' || s.unit == 't') {
					if (r.ticks >= ticksOf(s)) {
						release(r, String.format(Locale.ROOT, "held %.2fs", r.ticks / 20.0));
					}
					return;
				}
				// Let go by what Motor has sent rather than what's been seen (the positions lag by a varying number of
				// ticks: [up] 5 once stopped at 4.07), plus what the speed it keeps will still carry: v / (1 - 0.6).
				if (Double.isNaN(r.sentAtStart)) {
					r.sentAtStart = Motor.flySentY();
				}
				double sent = (Motor.flySentY() - r.sentAtStart) * (upward ? 1 : -1);
				double coast = Motor.flyGlideY() * (upward ? 1 : -1);
				// Blocked means something is there: it stands against it and hasn't moved for 4 ticks. Going by how far the
				// sent total leads the seen one, 3 ticks of lag or a hitch stopped it halfway as "blocked" (2026-12-24).
				if (still > 4 && Motor.against(m, upward)) {
					release(r, upward ? "blocked above" : "blocked below");
				} else if (sent + coast >= s.amount) {
					release(r, "reached");
				} else if (r.ticks > (int) Math.ceil(s.amount / 0.375 * 1.6 + 2 * Motor.latencyTicks) + 30 + 40 * r.goOn) {
					release(r, "gave up (too slow, blocked?)");
				}
			}
			case MOVE -> {
				// Distance along this action's own direction, measured each tick against the current yaw.
				float yaw = Motor.yaw() * Mth.DEG_TO_RAD;
				double fx = -Mth.sin(yaw), fz = Mth.cos(yaw);
				double along = switch (s.dir) {
					case FORWARD -> delta.x * fx + delta.z * fz;
					case BACK -> -(delta.x * fx + delta.z * fz);
					case LEFT -> delta.x * fz - delta.z * fx;
					case RIGHT -> -(delta.x * fz - delta.z * fx);
				};
				r.traveled += along;
				if (r.releasedAt >= 0) {
					// Keys are up. Wait for the glide to end and the server to report it, then say how far we really went.
					if (Motor.horizontalSpeed() < 0.005 && r.ticks - r.releasedAt > Motor.latencyTicks + 2 || r.ticks - r.releasedAt > 30) {
						calibrate(r);
						finish(r, String.format(Locale.ROOT, "%s, moved %.2f blocks", r.outcome, r.traveled));
					}
					return;
				}
				if (s.unit == 'b') {
					// Let go early by the distance still to come: commands sent but not yet reported back by the
					// server, plus the glide after release. Stored velocity is post-friction, so the glide is
					// v + v*f + v*f^2... = v / (1 - f). Ground friction even mid-jump: it lands long before an
					// air-drag glide would end.
					double f = Motor.flying() ? 0.91 : Motor.groundFriction(m) * 0.91; // air drag only, while flying
					double v = Motor.horizontalSpeed();
					double perTick = v / f; // what we sent this tick, before the server's friction
					double glide = v / (1 - f);
					double coast = perTick * Motor.latencyTicks + glide;
					double speed = Motor.flying() ? (s.gait == Gait.RUN ? 1.09 : 0.545) : Motor.sneak ? 0.0648
						: s.gait == Gait.RUN || s.gait == Gait.SPRINT_JUMP ? 0.2806 : s.gait == Gait.SNEAK ? 0.0648 : 0.2158;
					int limit = (int) Math.ceil(s.amount / speed * 1.6) + 30;
					if (r.ticks % 10 == 0) {
						// Rising to a pool's rim takes a second or two with no way made forward.
						boolean still = r.ticks >= 20 && r.traveled - r.traveledAtCheck < 0.05;
						r.stalled = still && (!Motor.fluidJump || ++r.stillRising > 6);
						r.traveledAtCheck = r.traveled;
					}
					if (r.traveled + coast >= s.amount) {
						r.calibratable = m.onGround() && perTick > 0.05;
						r.perTickAtRelease = perTick;
						r.glideAtRelease = glide;
						r.traveledAtRelease = r.traveled;
						release(r, "reached");
					} else if (r.stalled) {
						release(r, Motor.atEdge ? "stopped at an edge (sneaking keeps you on it; [stepTo] or a jump goes on)" : "blocked");
					} else if (r.ticks > limit) {
						release(r, "gave up (too slow, blocked?)");
					}
				} else if (r.ticks >= ticksOf(s)) {
					release(r, String.format(Locale.ROOT, "held %.2fs", r.ticks / 20.0));
				}
			}
			case PILLAR -> {
				// Jump, and once the feet are clear of the block below, place under them: what a player does.
				Vec3 at = Motor.serverPos(m);
				var level = Minecraft.getInstance().level;
				if (r.phase == 0 && Motor.turnDone()) {
					r.phase = 1;
				}
				if (r.phase == 1 && m.onGround()) {
					if (!(Inventory.held().getItem() instanceof net.minecraft.world.item.BlockItem)) {
						finish(r, "pillared up " + r.pillared + "; out of blocks to place");
						return;
					}
					r.baseY = Math.floor(at.y + 1e-4);
					// Standing on part of a block (deep snow, a slab), the new one goes in the cell above that part, and the feet
					// have to clear its top: a jump gets 1.25 up (LivingEntity's 0.42 a tick, then 0.08 off and x0.98).
					var in = net.minecraft.core.BlockPos.containing(at.x, r.baseY + 1e-3, at.z);
					if (at.y > r.baseY + 0.01 && !level.getBlockState(in).isAir()) {
						r.baseY += 1;
						// Farmland, paths, soul sand and 8 layers of snow leave a few ticks to place in; a slow connection uses them up.
						if (r.baseY + 1 - at.y > (Motor.latencyTicks <= 2 ? 1.13 : 1.07)) {
							finish(r, "pillared up " + r.pillared + "; you're standing on " + Vision.stateString(level.getBlockState(in))
								+ ", and a jump from there can't clear a block on top of it: mine it first");
							return;
						}
					}
					Motor.requestJump();
					r.airTicks = 0;
					r.phase = 2;
				} else if (r.phase == 2) {
					if (m.onGround() && r.airTicks < 10) {
						Motor.requestJump(); // held down, as a player does: one press can fall inside the 10 ticks between jumps
					}
					if (++r.airTicks > 20) {
						finish(r, "pillared up " + r.pillared + "; couldn't get high enough to place (something above?)");
					} else if (at.y >= r.baseY + 1.04 && m.getBoundingBox().minY >= r.baseY + 1.02) {
						// wait for your client's copy too: the in-the-way check uses it, and it trails the server by a few ticks
						String placed = Hands.place(m, level, creative());
						if (placed == null || !placed.startsWith("placed")) {
							finish(r, "pillared up " + r.pillared + "; then: " + placed);
						} else {
							r.pillared++;
							r.airTicks = 0;
							r.phase = 3;
						}
					}
				} else if (r.phase == 3) {
					if (++r.airTicks > 40) {
						finish(r, "pillared up " + r.pillared + "; didn't land on the new block");
					} else if (m.onGround() && at.y >= r.baseY + 0.9) {
						if (r.pillared >= (int) s.amount) {
							finish(r, "pillared up " + r.pillared);
						} else {
							r.phase = 1;
						}
					}
				}
			}
			case AIM_BLOCK -> {
				if (Motor.turnDone()) {
					// Knockback can carry the body away mid-chain (13 blocks under arrow fire on 2026-11-28), so say so
					// when the block is now out of reach instead of letting the next [use] fail without a reason.
					double far = m.getEyePosition().distanceTo(new Vec3((int) s.dYaw + 0.5, (int) s.amount + 0.5, (int) s.dPitch + 0.5));
					finish(r, "aiming at block " + (int) s.dYaw + " " + (int) s.amount + " " + (int) s.dPitch
						+ (far > Hands.BLOCK_REACH + 0.5 ? String.format(Locale.ROOT, " (%.1f blocks away: out of reach)", far) : ""));
				}
			}
			case PLAN -> {
				ClientLevel level = Minecraft.getInstance().level;
				// Run instant steps (checks) until a child step is going; a child that ends at once is fed back too.
				for (int guard = 0; guard < 40 && (r.child == null || r.child.done); guard++) {
					if (r.child != null) {
						r.plan.result(r.child.spec, r.child.note);
						r.child = null;
					}
					Spec next = r.plan.next(m, level);
					if (next == null) {
						finish(r, r.plan.summary(m));
						return;
					}
					r.child = new Running(next);
					begin(r.child);
				}
				if (r.child != null && !r.child.done) {
					update(r.child, m, delta);
					if (!r.child.done && r.child.releasedAt < 0) {
						hold(r.child.spec);
					}
				}
			}
			case AIM_POINT -> {
				if (Motor.turnDone()) {
					finish(r, "aimed");
				}
			}
			case BRIDGE -> bridgeTick(r, m);
			case JUMP_PLACE -> {
				// A player's jump-place: turned already toward the face as seen from the top of the jump, jump, and
				// click once the eyes are up there (your client's copy, which the crosshair uses).
				if (r.phase == 0 && Motor.turnDone() && m.onGround()) {
					r.baseY = m.getY();
					Motor.requestJump();
					r.phase = 1;
				} else if (r.phase == 1) {
					// The jump's fourth tick (vanilla heights 0.42, 0.75, 1.00, 1.17, 1.25, 1.26), where the aim was worked out
					// for. Clicking at 1.00 with the aim set for 1.2 sent the line of sight across the top front edge of the
					// block below, so about half the time the block went on its front face instead (test_plans, 2026-12-16).
					if (m.getY() >= r.baseY + 1.15) {
						String placed = Hands.place(m, Minecraft.getInstance().level, creative());
						finish(r, placed == null ? "not holding a block" : placed);
					} else if (++r.airTicks > 30) {
						finish(r, "couldn't place from the top of the jump");
					}
				}
				if (!r.done && r.ticks > 100) {
					finish(r, "couldn't jump to place");
				}
			}
			case SCAN -> {
				if (r.seen == null) {
					r.seen = new java.util.LinkedHashMap<>();
				}
				for (Vision.Mob mob : Vision.visibleMobsFacing(Minecraft.getInstance().level, m, m.getEyePosition(), Motor.yaw(), Motor.pitch())) {
					r.seen.put(mob.id(), mob);
				}
				if (r.tags == null) {
					r.tags = new java.util.LinkedHashMap<>();
				}
				for (Vision.TagSeen t : Vision.hiddenTagsFacing(Minecraft.getInstance().level, m, m.getEyePosition(), Motor.yaw(), Motor.pitch())) {
					r.tags.put(t.player().getId(), t);
				}
				if (Motor.turnDone()) {
					String list = r.seen.values().stream().sorted(java.util.Comparator.comparingDouble(Vision.Mob::dist))
						.map(mob -> String.format(Locale.ROOT, "%s %s (%.0f m)", mob.type(), Uses.offset(m, mob.pos()), mob.pos().distanceTo(m.position())))
						.collect(java.util.stream.Collectors.joining(" | "));
					// Name tags seen through blocks on the way round, a player hidden from sight the whole turn: a bearing
					// from the facing now and a distance band, as the look gives them.
					String tags = r.tags.values().stream().filter(t -> !r.seen.containsKey(t.player().getId()))
						.map(t -> {
							Vec3 eye = m.getEyePosition();
							double right = Mth.wrapDegrees(Hands.anglesTo(eye, t.tag())[0] - Motor.yaw());
							return String.format(Locale.ROOT, "%s (%s, %s)", Body.who(t.player()),
								Math.abs(right) < 1.5 ? "straight ahead" : String.format(Locale.ROOT, "%.0f° %s", Math.abs(right), right > 0 ? "right" : "left"),
								Vision.distanceBand(t.tag().distanceTo(eye)));
						})
						.collect(java.util.stream.Collectors.joining(" | "));
					finish(r, "turned all the way round; " + (list.isEmpty() ? "no mobs in sight" : "saw: " + list)
						+ " (offsets from where you face now)" + (tags.isEmpty() ? "" : "; name tags seen through blocks: " + tags));
				}
			}
			case TURN -> {
				if (Motor.turnDone()) {
					finish(r, String.format(Locale.ROOT, "now facing yaw %.1f pitch %.1f", Mth.wrapDegrees(Motor.yaw()), Motor.pitch()));
				}
			}
			case JUMP -> {
				if (Motor.flying()) {
					// One press while flying: a tick of rising (LocalPlayer.aiStep's +0.15).
					Motor.requestJump();
					finish(r, "pressed jump once: up a little (you're flying; [up] n rises n blocks, [stopFlying] ends flight)");
					return;
				}
				boolean onGround = m.onGround();
				if ((m.isInWater() || m.isInLava()) && r.fluidTicks >= 0) {
					// Jump in water or lava is a key held, as for a player: it rises, floats, and hops out at a rim it's pushed into.
					Motor.requestJump();
					r.airTicks = 0; // bobbing at the surface, the feet leave the water for a few ticks at a time
					if (++r.fluidTicks >= 20 * (int) s.amount) {
						finish(r, String.format(Locale.ROOT, "held jump %.1fs in %s: you rise and float while it's held; add a move toward the edge to climb out", r.fluidTicks / 20.0,
								m.isInWater() ? "water" : "lava"));
					}
					return;
				}
				if (r.fluidTicks > 0) {
					if (onGround) {
						finish(r, "held jump, now out and on the ground");
						return;
					}
					if (++r.airTicks < 20) {
						Motor.requestJump();
						return;
					}
					r.fluidTicks = -1;
				}
				if (!onGround) {
					r.leftGround = true;
					r.airTicks++;
				}
				if (r.leftGround && onGround) {
					r.jumpsLeft--;
					r.leftGround = false;
					r.airTicks = 0;
				}
				if (r.jumpsLeft <= 0) {
					finish(r, "jumped " + (int) s.amount + "x");
				} else if (!r.leftGround && !Motor.jumpPending()) {
					Motor.requestJump();
				}
				if (r.ticks > 40 * (int) s.amount + 40) {
					finish(r, "jump timed out (not on ground?)");
				}
			}
			case AIM -> {
				if (Motor.turnDone()) {
					finish(r, String.format(Locale.ROOT, "aiming at f%s r%s u%s", Vision.num(s.dYaw), Vision.num(s.dPitch), Vision.num(s.amount)));
				}
			}
			case ATTACK -> attackTick(r, m);
			case MINE -> {
				String res = Hands.mineTick(m, Minecraft.getInstance().level, creative(), r.ticks);
				if (res != null) {
					finish(r, res);
				} else if (s.amount > 0 && r.ticks >= ticksOf(s) || r.ticks > 1200) {
					Hands.stopMining(Minecraft.getInstance().level, m);
					finish(r, String.format(Locale.ROOT, "held %.1fs, not broken yet", r.ticks / 20.0));
				}
			}
			case SNEAK_LOCK -> finish(r, "done"); // finished in begin
			case PARKOUR -> {
				if (r.jump == null) {
					r.jump = new Parkour.Run(s.raw);
				}
				String res = r.jump.tick(m, Minecraft.getInstance().level);
				if (res != null) {
					finish(r, res);
				}
			}
			case USE -> {
				if (r.hold == null) {
					Uses.Start st = Uses.start(m, Minecraft.getInstance().level, creative());
					if (st.hold() == null) {
						finish(r, st.result());
						break;
					}
					r.hold = st.hold();
					// No time given: food and drinks run to their end, a bow draws fully (20 ticks).
					r.holdFor = s.amount > 0 ? ticksOf(s) : r.hold.fullTicks() > 0 ? r.hold.fullTicks() : 20;
					Motor.useSpeed = r.hold.speed();
					Motor.useCanSprint = r.hold.canSprint();
				}
				r.hold.tick(r.ticks);
				if (r.hold.fullTicks() > 0 && r.ticks >= r.hold.fullTicks()) {
					endUse();
					finish(r, r.hold.complete());
				} else if (r.ticks >= r.holdFor) {
					endUse();
					finish(r, r.hold.release(r.ticks));
				}
			}
			case SLOT -> {
				Inventory.select((int) s.amount - 1);
				finish(r, "holding " + (Inventory.held().isEmpty() ? "nothing" : Inventory.held().getCount() + " " + Inventory.name(Inventory.held())));
			}
			case DROP -> finish(r, Inventory.drop((int) s.amount));
			case SWAP -> {
				Inventory.swapHands();
				finish(r, "swapped hands");
			}
			case SNEAK, WAIT -> {
				if (r.ticks >= ticksOf(s)) {
					finish(r, String.format(Locale.ROOT, "%.2fs", r.ticks / 20.0));
				}
			}
			case WAIT_BITE -> {
				// [waitBite] N: until a fish bites the cast line (Fishing), so the next step reels in while it lasts.
				if (!Fishing.out()) {
					finish(r, "no line out to wait on");
				} else if (Fishing.biting()) {
					finish(r, String.format(Locale.ROOT, "a fish bit after %.1fs", r.ticks / 20.0));
				} else if (r.ticks >= ticksOf(s)) {
					finish(r, String.format(Locale.ROOT, "no bite in %.0fs", r.ticks / 20.0));
				}
			}
		}
	}

	/**
	 * [attack] N: up to N swings, each at full charge. The target is what's under the crosshair, or
	 * else (aim assist) a hostile mob or a player who hit the mannequin first, within reach and in
	 * view, which the aim then follows. It sticks with that target (since 2026-11-28): a
	 * zombie knocked out of reach walks back in well within 1.5 s, so its swings wait for it. It
	 * changes target only when another foe steps in front (the crosshair reaches that one first, so a
	 * real click would land there) or when the target backs off, out of reach for over 1.5 s, as a
	 * skeleton does. After a kill it takes the next foe it can hit. Ends after N swings, or when
	 * nothing can be hit for 1.5 s (half a second after a kill).
	 */
	private static void attackTick(Running r, Mannequin m) {
		ClientLevel level = Minecraft.getInstance().level;
		Vec3 eye = m.getEyePosition();
		if (r.foe != null && (!r.foe.isAlive() || Dragon.dying(r.foe))) {
			// isAlive is also false for an entity that was removed without dying: a creeper that blew up is
			// discarded (Creeper.explodeCreeper), and Claude reads "creeper 2 died" for one as its own kill (seen 2026-11-30).
			// Only health 0 is a death.
			if (r.foe instanceof LivingEntity l && (l.isDeadOrDying() || Dragon.dying(l))) {
				// Something else can deal the last hit right after Claude's swing (a creeper's blast finishing a skeleton, seen 2026-11-30),
				// and a plain "skeleton 1 died" reads as Claude's kill. Body.creditKills knows who dealt the last hit.
				r.hits.add(Body.who(r.foe) + (Body.creditedKill(r.foe) ? " died" : " died (something else dealt the last hit)"));
				r.killed = true;
			} else if (r.foe instanceof net.minecraft.world.entity.monster.Creeper) {
				r.hits.add(Body.who(r.foe) + " blew up (it didn't die)");
			} else {
				r.hits.add(Body.who(r.foe) + " is gone (it didn't die)");
			}
			r.foe = null;
		}
		if (r.swings >= (int) r.spec.amount) {
			// All swings used: a few ticks more, so a kill by the last one makes it into the log.
			if (r.foe == null || ++r.away > 4) {
				finish(r, String.join("; ", r.hits));
			}
			return;
		}
		Entity under = Hands.target(m, level).entity();
		if (under instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart p) {
			under = p.parentMob; // the fight is with the dragon; Hands.swingAt finds the part under the crosshair
		}
		if (r.foe == null && under != null && !(under instanceof LivingEntity) && (r.wanted == null || r.wanted.test(under))) {
			// An end crystal or an item frame under the crosshair, with no mob being fought: the click lands on it.
			r.idle = 0;
			if (Hands.chargeTicksLeft() <= 0) {
				r.hits.add(Hands.swingAt(m, level, under));
				r.swings++;
			}
			return;
		}
		if (r.foe == null) {
			LivingEntity first = under instanceof LivingEntity l && (r.wanted == null || r.wanted.test(l)) ? l
				: Hands.assistTarget(m, level, e -> wanted(r, e));
			if (first != null && r.unreachable.contains(first.getId())) {
				first = null;
			}
			if (first != null && hittable(r, m, level, first, eye)) {
				r.foe = first;
				r.gone = 0;
			}
		} else if (under instanceof LivingEntity l && l != r.foe && wanted(r, l) && hittable(r, m, level, l, eye)) {
			r.foe = l; // another foe stepped in front: the click lands on it
			r.gone = 0;
		} else if (!hittable(r, m, level, r.foe, eye) && ++r.gone > 30) {
			LivingEntity next = Hands.assistTarget(m, level, e -> wanted(r, e)); // it backed off: whatever else is in reach
			if (next != null && next != r.foe && hittable(r, m, level, next, eye)) {
				r.foe = next;
				r.gone = 0;
			}
		}
		boolean ok = r.foe != null && hittable(r, m, level, r.foe, eye);
		if (ok) {
			r.gone = 0;
		}
		if (ok && wanted(r, r.foe)) {
			Vec3 point = Hands.aimPoint(m, level, r.foe, eye);
			float[] a = Hands.anglesTo(eye, point != null ? point : r.foe.getBoundingBox().getCenter());
			Motor.turnTo(a[0], a[1]);
		}
		if (!ok && Body.falling()) {
			// Falling onto a target, look at it before it's in reach, as a player does: from a 40-block fall a mob below
			// comes into reach about a tick before landing, and turning only then put the swing after the landing, so a
			// mace's smash counted as a plain hit (2026-12-16).
			Entity ahead = r.foe != null && r.foe.isAlive() && Hands.inView(r.foe) ? r.foe : null;
			if (ahead == null) {
				double best = 16 * 16;
				for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(16), e -> e instanceof LivingEntity && e.isAlive())) {
					double dist = e.distanceToSqr(m);
					if (dist < best && wanted(r, e) && Hands.inView(e)) {
						best = dist;
						ahead = e;
					}
				}
			}
			if (ahead != null) {
				// At its point nearest the eyes (one of Hands.aimPoint's choices): the first part of it to come into
				// reach. Its middle, straight below, left the crosshair 15-20 degrees off when it did.
				net.minecraft.world.phys.AABB box = ahead.getBoundingBox();
				Vec3 near = new Vec3(Math.clamp(eye.x, box.minX + 0.05, box.maxX - 0.05), Math.clamp(eye.y, box.minY + 0.05, box.maxY - 0.05),
					Math.clamp(eye.z, box.minZ + 0.05, box.maxZ - 0.05));
				float[] a = Hands.anglesTo(eye, near);
				Motor.turnTo(a[0], a[1]);
			}
		}
		if (!ok) {
			// "[forwardRun] 8 + [attack] 4": while a movement in the same step is still going, the swings wait for
			// the run to bring something into reach instead of giving up after 1.5 s.
			boolean moving = active != null && active.stream().anyMatch(o -> o != r && !o.done && o.spec.kind == Kind.MOVE);
			if (!moving && ++r.idle > (r.killed ? 10 : 30)) {
				if (r.foe != null && r.foe.isAlive()) {
					r.hits.add(String.format(Locale.ROOT, "%s out of reach or out of view (%.1f blocks)", Body.who(r.foe), r.foe.getBoundingBox().getCenter().distanceTo(eye)));
				} else if (r.swings == 0 && !r.killed) {
					Matcher tm = ATTACK_AT.matcher(r.spec.raw.trim());
					r.hits.add(Hands.swingAt(m, level, null) + ": nothing to hit (no " + (r.wanted != null && tm.matches() ? tm.group(2).trim()
						: "hostile mob, or player who hit you,") + " within 3 blocks in view)");
				} else {
					r.hits.add("nothing else in reach");
				}
				if (Boolean.getBoolean("mc2p.dev")) {
					for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(6), Body::foe)) {
						Mc2pClient.LOG.info(String.format(Locale.ROOT, "attack ended: %s dist %.2f aimPoint %s inView %s unreachable %s yaw %.1f pitch %.1f",
							Body.who(e), e.distanceTo(m), Hands.aimPoint(m, level, e, eye), Hands.inView(e), r.unreachable.contains(e.getId()), Motor.yaw(), Motor.pitch()));
					}
				}
				finish(r, String.join("; ", r.hits));
			}
			return;
		}
		r.idle = 0;
		if (Hands.chargeTicksLeft() > 0) {
			return; // still recharging
		}
		// Falling, a turn that fits in this tick puts the crosshair on it now, and the swing comes with the turn, as a
		// player flicks and clicks: from a 40-block fall a mob comes into reach a tick or two before landing, and waiting
		// a tick for the turn put a mace's swing after the landing, a plain hit (2026-12-16).
		boolean flick = false;
		if (Body.falling() && !Hands.onCrosshair(m, r.foe)) {
			Vec3 point = Hands.aimPoint(m, level, r.foe, eye);
			if (point != null) {
				float[] a = Hands.anglesTo(eye, point);
				flick = Math.abs(Mth.wrapDegrees(a[0] - Motor.yaw())) <= Motor.turnSpeed && Math.abs(a[1] - Motor.pitch()) <= Motor.turnSpeed;
			}
		}
		if (!flick && !Hands.onCrosshair(m, r.foe)) {
			// The aim hasn't reached it yet. A target the crosshair can't get onto within 15 ticks is
			// dropped for the rest of this [attack], so no case can leave it aiming forever.
			if (++r.aiming > 15) {
				r.hits.add("couldn't get the crosshair onto " + Body.who(r.foe));
				r.unreachable.add(r.foe.getId());
				r.foe = null;
				r.aiming = 0;
			}
			return;
		}
		r.aiming = 0;
		r.hits.add(Hands.swingAt(m, level, r.foe));
		r.swings++;
	}

	/**
	 * [bridge]/[speedBridge] n, as a player bridges (copied from Recorder recordings, 2026-11-30): face back at the block being bridged from,
	 * look down at its far side, hold S and sneak, and click that side once the body is past the edge; speedBridge
	 * lets go of sneak while crossing each block. The mannequin has no sneak edge protection (that is Player code),
	 * so Motor trims sneaking moves at edges the way Player.maybeBackOffFromEdge does, where the body still overlaps the block. The pitch follows
	 * the overhang so the crosshair lands mid-face: the eyes are 1.62 above the top, the face's middle 0.5 below it.
	 */
	private static void bridgeTick(Running r, Mannequin m) {
		ClientLevel level = Minecraft.getInstance().level;
		Vec3 p = Motor.serverPos(m);
		int n = (int) r.spec.amount;
		if (r.phase == 0) {
			r.baseY = 90f * Math.round(Motor.yaw() / 90f); // the way the bridge goes
			// The edge is the last floor block before the gap ahead, up to 3 blocks on: it sneaks back to it. The block stood
			// on won't do: when Claude isn't facing the gap, it backs onto solid floor and waits for a block face that
			// is covered (seen 2026-12-09).
			net.minecraft.core.Direction ahead = net.minecraft.core.Direction.fromYRot(r.baseY);
			net.minecraft.core.BlockPos sup = net.minecraft.core.BlockPos.containing(p.x, p.y - 0.5, p.z);
			net.minecraft.core.BlockPos behind = sup.relative(ahead.getOpposite());
			if (level.getBlockState(sup).getCollisionShape(level, sup).isEmpty()
				&& !level.getBlockState(behind).getCollisionShape(level, behind).isEmpty()) {
				// Standing on the rim with the middle of the body over the gap: the block behind is the one stood on. Taken
				// as the air block, [speedBridge] (no sneak until near the edge) backs off the real edge (seen 2026-12-09).
				sup = behind;
			}
			for (int k = 0; k < 3 && !level.getBlockState(sup.relative(ahead)).getCollisionShape(level, sup.relative(ahead)).isEmpty(); k++) {
				sup = sup.relative(ahead);
			}
			if (!level.getBlockState(sup.relative(ahead)).getCollisionShape(level, sup.relative(ahead)).isEmpty()) {
				finish(r, "bridged 0 of " + n + "; stopped: no gap within 3 blocks ahead: face the gap, standing on the floor before it");
				return;
			}
			r.support = sup;
			Motor.turnTo((float) r.baseY + 180f, 80f);
			r.phase = 1;
			r.airTicks = r.ticks;
			return;
		}
		if (r.phase == 1 && !Motor.turnDone()) {
			return;
		}
		r.phase = 2;
		net.minecraft.core.Direction dir = net.minecraft.core.Direction.fromYRot(r.baseY);
		if (p.y < r.support.getY() + 0.5) {
			finish(r, "bridged " + r.pillared + " of " + n + "; stopped: fell off the edge");
			return;
		}
		if (!(Inventory.held().getItem() instanceof net.minecraft.world.item.BlockItem)) {
			finish(r, "bridged " + r.pillared + " of " + n + "; stopped: out of blocks to place");
			return;
		}
		double edge = (r.support.getX() + 0.5) * dir.getStepX() + (r.support.getZ() + 0.5) * dir.getStepZ() + 0.5;
		double over = p.x * dir.getStepX() + p.z * dir.getStepZ() - edge; // how far past the edge, along the bridge
		Motor.turnToPitch((float) (90 - Math.toDegrees(Math.atan(Math.max(over, 0.05) / 2.12))));
		Motor.sneak = Motor.sneakLocked || r.spec.unit != 'f' || over > -0.7;
		if (over < 0.35) { // sneaking stops at the edge itself (Motor.backOffFromEdge), as it does for a player
			Motor.back = true;
		}
		if (over > 0.1 && r.ticks - r.airTicks >= 4 && Motor.turnDone()) {
			var t = Hands.target(m, level).block();
			if (t != null && t.getBlockPos().equals(r.support) && t.getDirection() == dir) {
				String placed = Hands.place(m, level, creative());
				r.airTicks = r.ticks;
				if (placed != null && placed.startsWith("placed")) {
					r.support = r.support.relative(dir);
					if (++r.pillared >= n) {
						finish(r, "bridged " + n + " block" + (n == 1 ? "" : "s"));
					}
				}
			}
		}
		if (!r.done && r.ticks - r.airTicks > 80) {
			finish(r, "bridged " + r.pillared + " of " + n + "; stopped: couldn't get the crosshair onto the edge block's side");
		}
	}

	/**
	 * A foe needs reach and view, and gets the aim assist; anything else has to be under the crosshair. With
	 * targets ("[attack] 2 cow") the targets are the foes, any mob at all; without, Body.foe decides.
	 */
	private static boolean hittable(Running r, Mannequin m, ClientLevel level, Entity e, Vec3 eye) {
		return Hands.canHit(m, level, e, eye) && (wanted(r, e) ? Hands.inView(e) || Hands.inOurSpace(m, e) : Hands.onCrosshair(m, e));
	}

	private static boolean wanted(Running r, Entity e) {
		return r.wanted != null ? r.wanted.test(e) : Body.foe(e);
	}

	private static int ticksOf(Spec s) {
		return s.unit == 't' ? (int) Math.round(s.amount) : (int) Math.round(s.amount * 20);
	}

	/**
	 * After a clean stop on the ground: whatever we traveled after letting go, minus the glide, was
	 * commands still in flight. Divide by the per-tick step to get the latency in ticks, and blend it in.
	 */
	private static void calibrate(Running r) {
		if (!r.calibratable || r.releasedAt < 0) {
			return;
		}
		double afterRelease = r.traveled - r.traveledAtRelease;
		double inferred = Math.clamp((afterRelease - r.glideAtRelease) / r.perTickAtRelease, 0.0, 10.0);
		Motor.latencyTicks = Motor.latencyTicks * 0.7 + inferred * 0.3;
	}

	private static void release(Running r, String outcome) {
		r.releasedAt = r.ticks;
		r.outcome = outcome;
	}

	private static void finish(Running r, String note) {
		r.done = true;
		r.note = note;
	}
}
