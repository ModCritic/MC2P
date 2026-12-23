package mc2p;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import net.minecraft.network.chat.Component;

/**
 * Catches the reply to a command the mod sent, by its translation key, so the mod can read things
 * only a command can tell it (a chest's contents, the stored inventory). The reply is consumed and
 * never shows in chat. Vanilla only sends these replies while `send_command_feedback` is on.
 */
public final class Feedback {
	/**
	 * One command's reply on its way. Replies come back in the order the commands went out, and many share a key
	 * ("Test passed"), so a waiter that gives up keeps its place in line as a ghost: when its reply turns up late (a
	 * server busy generating the Nether can take over 5 s to answer; seen 2026-12-01), the ghost takes it and the waiters behind
	 * get their own. Without that, the late "Test passed" went to the next stronghold check and awarded Eye Spy.
	 */
	private static final class Waiter {
		final java.util.Set<String> keys;
		final CompletableFuture<Component> out;
		final boolean alwaysReplies;
		/** Whether an answer with one of the keys is this waiter's (several questions share a key); null takes any. */
		final java.util.function.Predicate<Component> fits;
		/** Its place among every agent's waiters (replies come back in the order the commands went out). */
		final long seq = mc2p.hub.Hub.nextWaiterSeq();
		long until;
		boolean ghost;

		Waiter(java.util.Set<String> keys, CompletableFuture<Component> out, long until, boolean alwaysReplies, java.util.function.Predicate<Component> fits) {
			this.fits = fits;
			this.keys = keys;
			this.out = out;
			this.until = until;
			this.alwaysReplies = alwaysReplies;
		}

		boolean takes(String key, Component message) {
			return keys.contains(key) && (fits == null || fits.test(message));
		}

		CompletableFuture<Component> out() {
			return out;
		}
	}

	/**
	 * How long a ghost waits for its late reply before it's dropped (a command whose reply never comes), and how many may
	 * wait at once. A reply that went astray would otherwise leave a ghost that eats the next reply of its kind, whose
	 * waiter becomes a ghost in turn, until a chain of them eats every `data get entity` reply (seen 2026-12-01).
	 */
	private static final long GHOST_MS = 10_000;
	private static final int MAX_GHOSTS = 3;

	private static final List<Waiter> WAITERS = new ArrayList<>();

	/** Dev: every waiter in line, oldest first (keys, ghost or not, seconds left), for /dev/waiters. */
	static synchronized List<String> describe() {
		List<String> out = new ArrayList<>();
		long now = System.currentTimeMillis();
		for (Waiter w : WAITERS) {
			out.add((w.ghost ? "ghost " : "") + w.keys + " " + (w.until - now) / 1000 + "s");
		}
		return out;
	}

	private Feedback() {}

	/** Call right before sending the command whose reply is wanted. */
	public static synchronized CompletableFuture<Component> expect(String key, long timeoutMs) {
		return expectAny(java.util.Set.of(key), timeoutMs);
	}

	/** Like expect, for a command whose reply is one of several keys (a test that passes or fails). */
	public static synchronized CompletableFuture<Component> expectAny(java.util.Set<String> keys, long timeoutMs) {
		CompletableFuture<Component> out = new CompletableFuture<>();
		WAITERS.add(new Waiter(keys, out, System.currentTimeMillis() + timeoutMs, false, null));
		return out;
	}

	/**
	 * Like expectAny, for a command that always answers with one of these keys (a test without `run`, which says
	 * "Test passed" or "Test failed"). If it times out, a ghost keeps its place in line for the late reply. A command
	 * that may say nothing (`execute if ... run ...` whose test fails) must use expectAny: its ghost would take someone
	 * else's reply.
	 */
	public static synchronized CompletableFuture<Component> expectAlways(java.util.Set<String> keys, long timeoutMs) {
		CompletableFuture<Component> out = new CompletableFuture<>();
		WAITERS.add(new Waiter(keys, out, System.currentTimeMillis() + timeoutMs, true, null));
		return out;
	}

	/**
	 * The answer to `data get storage`: of the whole storage (slot -1) or of one stored item (items[{Slot:Nb}], which may
	 * also be "nothing found"). They all come back with one key, so each waiter takes only its own: by order alone, one lost
	 * or late answer handed a single item to a read of the whole inventory, which then showed as empty (2026-12-23).
	 */
	static synchronized CompletableFuture<Component> expectStorage(String storage, int slot, long timeoutMs) {
		CompletableFuture<Component> out = new CompletableFuture<>();
		String path = "items[{Slot:" + slot + "b}]";
		java.util.Set<String> keys = slot < 0 ? java.util.Set.of("commands.data.storage.query")
			: java.util.Set.of("commands.data.storage.query", "arguments.nbtpath.nothing_found");
		WAITERS.add(new Waiter(keys, out, System.currentTimeMillis() + timeoutMs, false, message -> {
			if (!(Hands.find(message).getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents c) || c.getArgs().length == 0) {
				return false;
			}
			if (c.getKey().equals("arguments.nbtpath.nothing_found")) {
				return path.startsWith(text(c.getArgs()[0]));
			}
			if (c.getArgs().length < 2 || !text(c.getArgs()[0]).equals(storage)) {
				return false;
			}
			try {
				var tag = net.minecraft.nbt.TagParser.parseCompoundFully(text(c.getArgs()[1]));
				return slot < 0 ? !tag.contains("Slot") : tag.getByteOr("Slot", (byte) -1) == slot;
			} catch (Exception e) {
				return false;
			}
		}));
		return out;
	}

	private static String text(Object arg) {
		return arg instanceof Component c ? c.getString() : String.valueOf(arg);
	}

	private static List<Component> collected;
	private static CompletableFuture<List<Component>> collecting;
	private static String collectEnd;
	private static long collectUntil;
	private static long collectSeq;

	/**
	 * Gathers every command reply from now until a reply with {@code endKey} (the marker sent after a
	 * command), and hides them from chat. Call right before sending the command and its marker.
	 */
	public static synchronized CompletableFuture<List<Component>> collectUntil(String endKey, long timeoutMs) {
		collected = new ArrayList<>();
		collecting = new CompletableFuture<>();
		collectEnd = endKey;
		collectUntil = System.currentTimeMillis() + timeoutMs;
		collectSeq = mc2p.hub.Hub.nextWaiterSeq();
		return collecting;
	}

	/**
	 * The hub-wide place in line of whatever here would take a reply with this key (offer's choice), or Long.MAX_VALUE.
	 * The hub gives a reply to the agent whose taker is oldest, as offer does among one agent's waiters.
	 */
	static synchronized long firstWaiting(String key, Component message) {
		expire();
		if (collecting != null && !collecting.isDone() && (key.equals(collectEnd) || key.startsWith("commands.")
			|| key.startsWith("argument.") || key.startsWith("command.") || key.startsWith("parsing."))) {
			return collectSeq;
		}
		for (Waiter w : WAITERS) {
			if (w.takes(key, message)) {
				return w.seq;
			}
		}
		return Long.MAX_VALUE;
	}

	/** True when a waiter took the message. */
	static synchronized boolean offer(String key, Component message) {
		expire();
		if (collecting != null && !collecting.isDone()) {
			if (key.equals(collectEnd)) {
				collecting.complete(collected);
				collecting = null;
				return true;
			}
			if (key.startsWith("commands.") || key.startsWith("argument.") || key.startsWith("command.") || key.startsWith("parsing.")) {
				collected.add(message);
				return true;
			}
		}
		for (Iterator<Waiter> it = WAITERS.iterator(); it.hasNext(); ) {
			Waiter w = it.next();
			if (w.takes(key, message)) {
				it.remove();
				if (!w.ghost) {
					w.out().complete(message);
				}
				return true; // a ghost's late reply: hidden like any of the mod's own
			}
		}
		return false;
	}

	static synchronized void expire() {
		long now = System.currentTimeMillis();
		if (collecting != null && now > collectUntil) {
			collecting.completeExceptionally(new TimeoutException("no marker reply"));
			collecting = null;
		}
		for (Iterator<Waiter> it = WAITERS.iterator(); it.hasNext(); ) {
			Waiter w = it.next();
			if (now > w.until) {
				if (w.ghost || !w.alwaysReplies) {
					it.remove();
					if (!w.ghost) {
						w.out().completeExceptionally(new TimeoutException("no reply to the command (is send_command_feedback off?)"));
					}
				} else {
					w.ghost = true;
					w.until = now + GHOST_MS;
					w.out().completeExceptionally(new TimeoutException("no reply to the command (is send_command_feedback off?)"));
				}
			}
		}
		long ghosts = WAITERS.stream().filter(w -> w.ghost).count();
		for (Iterator<Waiter> it = WAITERS.iterator(); it.hasNext() && ghosts > MAX_GHOSTS; ) {
			if (it.next().ghost) {
				it.remove(); // the oldest go first
				ghosts--;
			}
		}
	}
}
