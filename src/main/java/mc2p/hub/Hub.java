package mc2p.hub;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Several Claude sessions at once (since 2026-12-09). Each agent is a copy of the mod's classes in its own
 * classloader (AgentLoader): its own mannequin, statics, bridge, event journal and files under ~/.mc2p (the first agent,
 * "claude") or ~/.mc2p/agents/<name>. This class, the mixins and the rest of mc2p.hub load once, in Fabric's loader, and
 * own what the agents share: the listeners that must register once, the queue of commands waiting for replies, whose turn
 * it is to render a look, and the local player's camera.
 */
public final class Hub {
	public static final Logger LOG = LoggerFactory.getLogger("mc2p");
	public static final String DEFAULT = "claude";
	/** The owner of a command the local player typed (the agents are 0 and up). */
	static final int USER = -1;
	private static final List<AgentHooks> AGENTS = new CopyOnWriteArrayList<>();

	private Hub() {}

	static void init() {
		ClientReceiveMessageEvents.ALLOW_GAME.register(Hub::allowGameMessage);
		// A command you typed. The mod's go out as packets and never reach this hook.
		ClientSendMessageEvents.COMMAND.register(command -> expect(replyPrefix(command), USER, false));
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> {
			if (!AGENTS.isEmpty()) {
				AGENTS.get(0).registerCommands(dispatcher); // /mc2p ... drives the first agent
			}
		});
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> AGENTS.forEach(AgentHooks::stop));
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(Hub::tick);
		net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
			if (screen instanceof net.minecraft.client.gui.screens.TitleScreen) {
				addSettingsButton(mc, screen, w);
			}
		});
		create(DEFAULT);
		LOG.info("(MC)²P loaded");
	}

	/**
	 * The title screen's (MC)²P button, right of Quit Game on the Options row, where older versions kept the accessibility
	 * button (since 2026-12-15). It opens ConfigScreen.
	 */
	private static void addSettingsButton(Minecraft mc, net.minecraft.client.gui.screens.Screen screen, int width) {
		var widgets = net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen);
		int y = -1;
		for (var w : widgets) {
			if (w.getMessage().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t
				&& t.getKey().equals("menu.options")) {
				y = w.getY();
			}
		}
		if (y < 0) {
			return;
		}
		var button = net.minecraft.client.gui.components.SpriteIconButton.builder(
				net.minecraft.network.chat.Component.literal("(MC)²P settings"), b -> mc.gui.setScreen(new ConfigScreen(screen)), true)
			.width(20)
			.sprite(net.minecraft.resources.Identifier.fromNamespaceAndPath("mc2p", "icon/settings"), 15, 15)
			.build();
		button.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
			net.minecraft.network.chat.Component.literal("(MC)²P: your AI agent's name and skin")));
		button.setPosition(width / 2 + 104, y);
		widgets.add(button);
	}

	/** The Realm behind a connection (RealmsServerMixin). Weak: a connection's ServerData goes when it's left. */
	private static final java.util.Map<net.minecraft.client.multiplayer.ServerData, Long> REALMS =
		java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

	public static void onRealm(net.minecraft.client.multiplayer.ServerData data, long id) {
		REALMS.put(data, id);
	}

	/** What a multiplayer world is remembered by: a Realm's id, since its address changes, or the server's address. */
	public static String serverKey(net.minecraft.client.multiplayer.ServerData data) {
		if (!data.isRealm()) {
			return "mp:" + data.ip;
		}
		Long id = REALMS.get(data);
		return "realm:" + (id != null && id > 0 ? id : data.name);
	}

	public static Path base() {
		return Path.of(System.getProperty("user.home"), ".mc2p");
	}

	/** Agent names: what chat calls it and its folder's name (20 at most: "subagent_sonnet_10" is 18). */
	public static boolean validName(String name) {
		return name.matches("[a-z][a-z0-9_]{0,19}");
	}

	// ---- subagents: helper mannequins Claude starts with Claude Code's Agent tool (since 2026-12-09)

	/** A helper's name: subagent_<model>_<n>. The lead is always "claude". */
	public static boolean isHelper(String name) {
		return name.startsWith("subagent_");
	}

	/** Set by a "claude, ..." line the local player typed that mentions subagents; cleared by "no more subagents" or leaving creative. */
	private static volatile boolean helpersUnlocked;
	private static boolean wasCreative;
	/** When each helper name was last handed out, so two starting at once don't get the same number. */
	private static final java.util.Map<String, Long> CLAIMED = new java.util.concurrent.ConcurrentHashMap<>();

	public static boolean userCreative() {
		var gm = Minecraft.getInstance().gameMode;
		return gm != null && gm.getPlayerMode() == net.minecraft.world.level.GameType.CREATIVE;
	}

	/** Helpers may play: the local player is in creative and asked for them. */
	public static boolean helpersAllowed() {
		return helpersUnlocked && userCreative();
	}

	/** Why helpers can't play now, for the refusals. */
	public static String helpersRefusal() {
		return !userCreative() ? "subagents only play while your user is in creative mode"
			: "subagents only play after your user asks for them (a \"" + Settings.name() + ", ...\" line mentioning subagents)";
	}

	/** The lead's Chat: the local player's instruction mentioned subagents. Only lines typed on this keyboard get here. */
	public static void userAskedForHelpers(boolean yes) {
		if (yes) {
			helpersUnlocked = true;
		} else {
			endHelpers("your user said no more subagents");
		}
	}

	/** Ends every helper: its mannequin despawns, it's told to stop, and the lead hears why. */
	public static void endHelpers(String why) {
		helpersUnlocked = false;
		boolean any = false;
		for (AgentHooks a : AGENTS) {
			if (isHelper(a.name()) && a.entity() != null) {
				a.endAsHelper(why);
				any = true;
			}
		}
		if (any && !AGENTS.isEmpty()) {
			AGENTS.get(0).notifyUrgent("your subagents' mannequins are gone: " + why);
		}
	}

	/**
	 * The next free helper name for a model (subagent_opus_1, _2, ...), starting its agent if new. A name is free when
	 * its agent has no mannequin, no request in the last 30 s, and wasn't handed out in the last 30 s.
	 */
	public static synchronized String claim(String prefix) {
		if (!prefix.matches("subagent_(opus|sonnet|haiku|fable)")) {
			throw new IllegalArgumentException("a helper is subagent_opus, subagent_sonnet, subagent_haiku or subagent_fable");
		}
		if (!helpersAllowed()) {
			throw new IllegalStateException(helpersRefusal());
		}
		long now = System.currentTimeMillis();
		for (int n = 1; n < 100; n++) {
			String name = prefix + "_" + n;
			AgentHooks a = find(name);
			if (now - CLAIMED.getOrDefault(name, 0L) < 30_000) {
				continue;
			}
			if (a != null && (a.entity() != null || now - a.lastRequestMs() < 30_000)) {
				continue;
			}
			if (a == null) {
				a = create(name);
			}
			a.newClaim();
			CLAIMED.put(name, now);
			return name;
		}
		throw new IllegalStateException("99 helpers of that model are already playing");
	}

	/** Each tick: leaving creative ends the helpers. */
	private static void tick(Minecraft mc) {
		boolean creative = userCreative();
		if (wasCreative && !creative) {
			endHelpers("your user left creative mode");
		}
		wasCreative = creative;
	}

	/** The lead's mannequin, where helpers spawn beside. */
	public static @Nullable Entity lead() {
		return AGENTS.isEmpty() ? null : AGENTS.get(0).entity();
	}

	/**
	 * The agent with this name, made if there's none: a new copy of the mod's classes with its own bridge. An agent stays
	 * for the rest of the game (Fabric can't take a listener back), so a name asked for again gets the same one.
	 */
	public static synchronized AgentHooks create(String name) {
		AgentHooks had = find(name);
		if (had != null) {
			return had;
		}
		if (!validName(name)) {
			throw new IllegalArgumentException("an agent's name is 1-20 lowercase letters, digits or _, starting with a letter");
		}
		if (isHelper(name) && !helpersAllowed()) {
			throw new IllegalStateException(helpersRefusal());
		}
		int id = AGENTS.size();
		Path dir = name.equals(DEFAULT) ? base() : base().resolve("agents").resolve(name);
		try {
			AgentLoader loader = new AgentLoader(name, Hub.class.getClassLoader());
			loader.loadClass("mc2p.Agent").getMethod("set", String.class, int.class, Path.class).invoke(null, name, id, dir);
			AgentHooks hooks = (AgentHooks) loader.loadClass("mc2p.Mc2pClient").getMethod("initAgent").invoke(null);
			AGENTS.add(hooks);
			LOG.info("(MC)²P agent {} ready, bridge on 127.0.0.1:{}", name, hooks.port());
			return hooks;
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("couldn't start agent " + name, e);
		}
	}

	public static List<AgentHooks> agents() {
		return AGENTS;
	}

	public static @Nullable AgentHooks find(String name) {
		for (AgentHooks a : AGENTS) {
			if (a.name().equals(name)) {
				return a;
			}
		}
		return null;
	}

	private static @Nullable AgentHooks byId(int id) {
		return id >= 0 && id < AGENTS.size() ? AGENTS.get(id) : null;
	}

	/** One agent's failure mustn't stop the others hearing it. */
	private static void each(Consumer<AgentHooks> call) {
		for (AgentHooks a : AGENTS) {
			try {
				call.accept(a);
			} catch (RuntimeException e) {
				LOG.error("(MC)²P agent {} failed", a.name(), e);
			}
		}
	}

	// ---- the mixins' calls

	public static void onDamageEvent(LivingEntity e, DamageSource source) {
		each(a -> a.onDamageEvent(e, source));
	}

	public static void onEntityEvent(LivingEntity e, byte id) {
		each(a -> a.onEntityEvent(e, id));
	}

	public static void onTake(int itemId, int collectorId) {
		each(a -> a.onTake(itemId, collectorId));
	}

	public static void onExplosion(Vec3 center, Holder<SoundEvent> sound) {
		each(a -> a.onExplosion(center, sound));
	}

	/** The agent whose mannequin the camera is (a capture, or watch mode), or null when it's the local player's own view. */
	public static @Nullable AgentHooks cameraAgent() {
		Entity cam = Minecraft.getInstance().getCameraEntity();
		if (cam == null) {
			return null;
		}
		for (AgentHooks a : AGENTS) {
			if (a.entity() == cam) {
				return a;
			}
		}
		return null;
	}

	/** The agent rendering a look now, or the one whose turn it is. */
	private static @Nullable AgentHooks capturer;
	private static int turn;

	/**
	 * Minecraft.renderFrame, before the normal frame: watch mode's camera for every agent, and one agent's capture. A look
	 * can take a few frames to settle; the agent keeps its turn until its frame is rendered and queued for reading back,
	 * then the next agent with a look waiting gets the next turn.
	 */
	public static void beforeFrame(Minecraft mc) {
		if (capturer != null && !capturer.wantsCapture()) {
			capturer = null;
		}
		if (capturer == null) {
			int n = AGENTS.size();
			for (int i = 0; i < n; i++) {
				AgentHooks a = AGENTS.get((turn + i) % n);
				if (a.wantsCapture()) {
					capturer = a;
					turn = (turn + i + 1) % n;
					break;
				}
			}
		}
		AgentHooks now = capturer;
		each(a -> a.beforeFrame(mc, a == now));
	}

	public static boolean capturing() {
		AgentHooks a = capturer;
		return a != null && a.capturing();
	}

	public static boolean noWeather() {
		AgentHooks a = capturer;
		return a != null && a.noWeather();
	}

	public static boolean zoomed() {
		AgentHooks a = cameraAgent();
		return a != null && a.zoomed();
	}

	/** Watch mode is the local player's camera on one mannequin: an agent turning it on turns the others' off. */
	public static void claimWatch(int id) {
		each(a -> {
			if (a.id() != id) {
				a.setWatching(false);
			}
		});
	}

	public static void nausea(PlayerRenderState state, float partialTicks) {
		AgentHooks a = cameraAgent();
		if (a != null) {
			a.nausea(state, partialTicks);
		}
	}

	public static void lightmap(LightmapRenderState state, float partialTicks) {
		AgentHooks a = cameraAgent();
		if (a != null) {
			a.lightmap(state, partialTicks);
		}
	}

	public static float waterFogBrighten(float other) {
		AgentHooks a = cameraAgent();
		return a != null ? a.waterFogBrighten(other) : other;
	}

	public static void waterFogDistance(FogData fog, Camera camera) {
		AgentHooks a = cameraAgent();
		if (a != null) {
			a.waterFogDistance(fog, camera);
		}
	}

	// ---- command replies

	/**
	 * A command still waiting for its reply, known by the reply's translation-key prefix, and whose it is: an agent's
	 * (its id), or one the local player typed. Every agent's commands and the player's go out on one connection and come
	 * back in that order, so the queue is one for all. (A time window that hides everything after each command won't do,
	 * since with a mob in sight that window never closes.)
	 */
	private record Pending(String prefix, long at, int owner, boolean dev) {}

	private static final ArrayDeque<Pending> PENDING = new ArrayDeque<>();
	private static final long REPLY_WAIT_MS = 3000;

	/** An agent's command (dev: one of its test endpoints, whose replies show as if typed), or the local player's (USER). */
	public static void expect(String prefix, int owner, boolean dev) {
		synchronized (PENDING) {
			PENDING.addLast(new Pending(prefix, System.currentTimeMillis(), owner, dev));
		}
	}

	/** For /dev/waiters: the commands still waiting. */
	public static List<String> waiting() {
		synchronized (PENDING) {
			long now = System.currentTimeMillis();
			return PENDING.stream().map(p -> p.prefix() + " " + (p.owner() == USER ? "user" : "agent " + p.owner()) + (p.dev() ? " dev" : "")
				+ " " + (now - p.at()) + " ms").toList();
		}
	}

	/**
	 * "commands.<root>." for the command's replies, read from the source of each command the mod sends: nearly all use
	 * their own name; loot answers as "commands.drop." and tp as "commands.teleport.". For execute, the command after its
	 * last "run" is the one that answers.
	 */
	public static String replyPrefix(String command) {
		String c = command.strip();
		if (c.startsWith("/")) {
			c = c.substring(1);
		}
		int run = c.lastIndexOf(" run ");
		if (c.startsWith("execute ") && run >= 0) {
			c = c.substring(run + 5).strip();
		}
		String root = c.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
		root = root.substring(root.indexOf(':') + 1);
		root = switch (root) {
			case "tp" -> "teleport";
			case "loot" -> "drop";
			case "xp" -> "experience";
			default -> root;
		};
		return "commands." + root + ".";
	}

	/**
	 * Hides the replies to the agents' own commands. A reply is matched to the oldest waiting command whose key prefix it
	 * has. An error carries no such prefix, so it answers the oldest command still waiting, the player's or an agent's
	 * (replies come back in the order the commands went out).
	 */
	private static boolean allowGameMessage(Component message, boolean overlay) {
		String key = firstTranslationKey(message, 0);
		if (key == null) {
			return true;
		}
		boolean fromCommand = key.startsWith("commands.") || key.startsWith("argument.") || key.startsWith("arguments.")
			|| key.startsWith("command.") || key.startsWith("parsing.");
		// Matched on a copy, outside the lock: asking an agent whether it waits (Feedback, synchronized) while holding the
		// queue could deadlock against a thread that sends a command from inside Feedback. Only the client thread takes
		// replies, so nothing else removes an entry meanwhile.
		List<Pending> queue;
		synchronized (PENDING) {
			long now = System.currentTimeMillis();
			while (!PENDING.isEmpty() && now - PENDING.peekFirst().at() > REPLY_WAIT_MS) {
				PENDING.removeFirst();
			}
			queue = List.copyOf(PENDING);
		}
		Pending match = null;
		for (Pending p : queue) {
			if (key.startsWith(p.prefix())) {
				match = p;
				break;
			}
		}
		if (match == null && fromCommand && !queue.isEmpty()) {
			match = queue.get(0);
		}
		if (match != null) {
			synchronized (PENDING) {
				PENDING.remove(match);
			}
		}
		String text = message.getString();
		if (match != null && match.owner() == USER) {
			each(a -> a.replyRoutine(text)); // your own command's reply: the agents see it, but it doesn't wake them
			return true;
		}
		if (match != null && match.dev()) {
			// A test command and an agent's own share the queue, and an error can't be told apart by its prefix. A waiter of
			// the agent's gets it first: a test reply is only for show, while a lost one left the waiters hanging until
			// ghosts of them ate every later reply (visible in /dev/waiters, 2026-12-02).
			AgentHooks taker = oldestWaiter(key, message);
			if (taker != null && taker.offerFeedback(key, message)) {
				return false;
			}
			each(a -> a.dontReport(text));
			return true;
		}
		AgentHooks taker = oldestWaiter(key, message);
		if (match != null) {
			if (taker != null) {
				taker.offerFeedback(key, message); // what an agent asked for, if one waits on it; hidden either way
			}
			return false;
		}
		return taker == null || !taker.offerFeedback(key, message); // a reply asked for after its place in the queue ran out
	}

	private static final java.util.concurrent.atomic.AtomicLong WAITER_SEQ = new java.util.concurrent.atomic.AtomicLong();

	/** A place in line for an agent's reply waiter (Feedback): one count for every agent's. */
	public static long nextWaiterSeq() {
		return WAITER_SEQ.incrementAndGet();
	}

	/**
	 * The agent whose waiter for this reply came first. Replies come back in the order the commands went out, and each
	 * agent's Feedback gives a reply to its oldest waiter for the key; across agents the same rule needs one order. The
	 * queue above can't say whose a reply is: some commands never get one (an `execute if` that fails, tellraw), and an
	 * error has no prefix, so with two agents reading their effects every 10 ticks, the queue alone hands one's replies
	 * to the other (seen 2026-12-09).
	 */
	private static @Nullable AgentHooks oldestWaiter(String key, Component message) {
		AgentHooks best = null;
		long bestSeq = Long.MAX_VALUE;
		for (AgentHooks a : AGENTS) {
			long seq = a.replySeq(key, message);
			if (seq < bestSeq) {
				bestSeq = seq;
				best = a;
			}
		}
		return best;
	}

	/** Failure feedback arrives wrapped in a styled empty parent, so search the children too. */
	private static @Nullable String firstTranslationKey(Component c, int depth) {
		if (c.getContents() instanceof TranslatableContents tc) {
			return tc.getKey();
		}
		if (depth > 3) {
			return null;
		}
		for (Component sibling : c.getSiblings()) {
			String key = firstTranslationKey(sibling, depth + 1);
			if (key != null) {
				return key;
			}
		}
		return null;
	}
}
