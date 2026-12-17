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
		/** Its place among every agent's waiters (replies come back in the order the commands went out). */
		final long seq = mc2p.hub.Hub.nextWaiterSeq();
		long until;
		boolean ghost;

		Waiter(java.util.Set<String> keys, CompletableFuture<Component> out, long until, boolean alwaysReplies) {
			this.keys = keys;
			this.out = out;
			this.until = until;
			this.alwaysReplies = alwaysReplies;
		}

		java.util.Set<String> keys() {
			return keys;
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
		WAITERS.add(new Waiter(keys, out, System.currentTimeMillis() + timeoutMs, false));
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
		WAITERS.add(new Waiter(keys, out, System.currentTimeMillis() + timeoutMs, true));
		return out;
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
	static synchronized long firstWaiting(String key) {
		expire();
		if (collecting != null && !collecting.isDone() && (key.equals(collectEnd) || key.startsWith("commands.")
			|| key.startsWith("argument.") || key.startsWith("command.") || key.startsWith("parsing."))) {
			return collectSeq;
		}
		for (Waiter w : WAITERS) {
			if (w.keys().contains(key)) {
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
			if (w.keys().contains(key)) {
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
