package mc2p;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Everything the mannequin perceived on its own between tool calls: sounds, and changes the watcher
 * saw. Each entry has a sequence number; a reader passes the last one it has seen and gets the rest.
 * Keeps the last 200 entries, and pictures only on the newest 10 that have one.
 */
public final class Events {
	/**
	 * kind: "world" (sounds, sights, the mannequin's own doings), "chat" (lines Claude saw in chat,
	 * already quoted), or "instruction" (a "claude, " line typed on this client; see Chat). The
	 * bridge sends instructions in their own field, so no other text can pass for one.
	 */
	public record Event(long seq, long timeMs, String kind, String text, @Nullable String note, byte @Nullable [] png, boolean urgent) {}

	private static final List<Event> LOG = new ArrayList<>();
	private static long seq;

	private Events() {}

	/**
	 * Urgent events (instructions, chat, damage, danger) are pushed to Claude at once; the rest wait
	 * for its next tool result or the next urgent push, so footsteps don't cost it a turn each.
	 */
	public static void add(String text, byte @Nullable [] png) {
		add("world", text, null, png, false);
	}

	public static void addUrgent(String text, byte @Nullable [] png) {
		add("world", text, null, png, true);
	}

	public static void addChat(String text) {
		add("chat", text, null, null, true);
	}

	/** Chat Claude should know about but needn't wake for (the replies to your own commands). */
	public static void addChatRoutine(String text) {
		add("chat", text, null, null, false);
	}

	public static void addInstruction(String text, @Nullable String note) {
		add("instruction", text, note, null, true);
	}

	private static synchronized void add(String kind, String text, @Nullable String note, byte @Nullable [] png, boolean urgent) {
		LOG.add(new Event(++seq, System.currentTimeMillis(), kind, text, note, png, urgent));
		if (LOG.size() > 200) {
			LOG.removeFirst();
		}
		int images = 0;
		for (int i = LOG.size() - 1; i >= 0; i--) {
			Event e = LOG.get(i);
			if (e.png() != null && ++images > 10) {
				LOG.set(i, new Event(e.seq(), e.timeMs(), e.kind(), e.text(), e.note(), null, e.urgent())); // keep the words, drop the old picture
			}
		}
		Events.class.notifyAll();
	}

	/**
	 * A repeat of the newest entry within 3 seconds bumps a count instead of adding a line, the way the
	 * subtitle display merges a zombie groaning twice.
	 */
	public static synchronized void addMerging(String text) {
		addMerging(text, false);
	}

	public static synchronized void addMerging(String text, boolean urgent) {
		Event last = LOG.isEmpty() ? null : LOG.getLast();
		if (last != null && last.kind().equals("world") && last.png() == null && System.currentTimeMillis() - last.timeMs() < 3000) {
			String base = last.text().replaceFirst(" x\\d+$", "");
			if (base.equals(text)) {
				int n = last.text().equals(base) ? 2 : Integer.parseInt(last.text().replaceFirst(".* x", "")) + 1;
				// A repeat never wakes Claude again: the first one already did, if it was going to.
				LOG.set(LOG.size() - 1, new Event(++seq, System.currentTimeMillis(), "world", text + " x" + n, null, null, false));
				Events.class.notifyAll();
				return;
			}
		}
		add("world", text, null, null, urgent);
	}

	public static synchronized long latest() {
		return seq;
	}

	/** Entries after {@code since}, oldest first. A negative since returns nothing old. */
	public static synchronized List<Event> since(long since) {
		List<Event> out = new ArrayList<>();
		if (since < 0) {
			return out;
		}
		for (Event e : LOG) {
			if (e.seq() > since) {
				out.add(e);
			}
		}
		return out;
	}

	/** Waits up to timeoutMs for an urgent event after {@code since}, then returns everything after it. */
	public static synchronized List<Event> awaitUrgent(long since, long timeoutMs) throws InterruptedException {
		long end = System.currentTimeMillis() + timeoutMs;
		while (LOG.stream().noneMatch(e -> e.seq() > since && e.urgent())) {
			long left = end - System.currentTimeMillis();
			if (left <= 0) {
				return List.of();
			}
			Events.class.wait(left);
		}
		return since(since);
	}

	/** Waits up to timeoutMs for something after {@code since}. */
	public static synchronized List<Event> await(long since, long timeoutMs) throws InterruptedException {
		long end = System.currentTimeMillis() + timeoutMs;
		while (seq <= since) {
			long left = end - System.currentTimeMillis();
			if (left <= 0) {
				break;
			}
			Events.class.wait(left);
		}
		return since(since);
	}
}
