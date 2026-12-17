package mc2p;

import com.mojang.authlib.GameProfile;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import org.jspecify.annotations.Nullable;

/**
 * Chat with Claude. A line you type reaches Claude through Fabric's send hook, which runs on this
 * client before the line goes to the server, so nothing a server, plugin or other player prints
 * can pass for one of yours: lines that arrive from the server are only ever "seen". Lines you type
 * that start with "claude, " are instructions; "claude stop" (loosely matched) is handled here at
 * once. The mod itself never sends chat (its commands go out as command packets), so Claude can't
 * instruct itself.
 *
 * Claude answers with /tellraw. Its text component is never chat-signed, so Claude's words never
 * carry your signature; a /say or /msg would need it on servers with enforce-secure-profile on
 * (ServerGamePacketListenerImpl.performUnsignedChatCommand refuses them unsigned).
 */
public final class Chat {
	// "claude, ", "@claude, " and "claude: " all count; plain lines stay chat. Each agent answers to its own name: the lead
	// to the name chosen in the settings (Agent.chatName), so the patterns follow it when it changes.
	private static String patternsFor;
	private static Pattern instruction, stop;

	private static synchronized void patterns() {
		String n = Agent.chatName();
		if (!n.equals(patternsFor)) {
			instruction = Pattern.compile("^\\s*@?" + Pattern.quote(n) + "\\s*[,:]\\s*(\\S.*)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
			// A missed stop is the worst miss, so this one forgives punctuation: "claude stop", "@Claude: stop!".
			stop = Pattern.compile("^\\W*" + Pattern.quote(n) + "\\W+stop\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
			patternsFor = n;
		}
	}
	static final int LINE_CHARS = 256, LINES_PER_REPLY = 3, LINES_PER_WINDOW = 6;
	static final long WINDOW_MS = 30_000;

	private static final com.google.gson.Gson QUOTER = new com.google.gson.GsonBuilder().disableHtmlEscaping().create();
	private static final Deque<Long> SENT = new ArrayDeque<>();
	/** Rendered text of our own /tellraw lines, so their echo isn't reported back to Claude as news. */
	private static final Map<String, Long> OURS = new HashMap<>();

	private Chat() {}

	// ---- in ----

	/** Fabric ClientSendMessageEvents.CHAT: a chat line typed on this client (never a command). */
	public static void onTyped(String message) {
		patterns();
		if (stop.matcher(message).matches()) {
			Actions.cancel("stopped: your user said \"" + Agent.chatName() + ", stop\" in chat");
			Motor.releaseAll();
			Motor.holdStill();
			Events.addInstruction(message.strip(), "the mod already stopped whatever you were doing");
			return;
		}
		Matcher m = instruction.matcher(message);
		if (m.matches()) {
			Events.addInstruction(m.group(1).strip(), Agent.isDefault() ? helperNote(m.group(1)) : null);
		} else {
			Events.addChat("chat from your user (not addressed to you): " + quote(message));
		}
	}

	/**
	 * The lead only: an instruction that mentions subagents unlocks the helpers (or "no more subagents" ends them), and
	 * the note says what that means. Only lines typed on your user's keyboard get here, so Claude can't unlock them itself.
	 */
	private static @Nullable String helperNote(String text) {
		String t = text.toLowerCase(java.util.Locale.ROOT);
		if (!t.contains("subagent")) {
			return null;
		}
		if (t.matches("(?s).*\\b(no (more )?subagents?|(stop|end) (the |your |all )?subagents?)\\b.*")) {
			mc2p.hub.Hub.userAskedForHelpers(false);
			return "subagents ended: their mannequins are gone; start no more until your user asks again";
		}
		mc2p.hub.Hub.userAskedForHelpers(true);
		return mc2p.hub.Hub.userCreative()
			? "subagents unlocked: you may start helpers with the Agent tool (subagent-opus, subagent-sonnet or subagent-haiku) for"
				+ " what your user asked; each plays its own mannequin beside yours, and they last while your user stays in creative"
			: "your user mentioned subagents, but they only play while your user is in creative mode, and they aren't now";
	}

	/** Fabric ClientReceiveMessageEvents.CHAT: a player's chat line as the server sent it. */
	public static void onReceivedChat(Component message, @Nullable PlayerChatMessage signed, @Nullable GameProfile sender,
			ChatType.Bound params, Instant time) {
		String text = signed != null ? signed.decoratedContent().getString() : message.getString();
		boolean whisper = params.chatType().is(ChatType.MSG_COMMAND_INCOMING) || params.chatType().is(ChatType.MSG_COMMAND_OUTGOING);
		received(sender != null ? sender.id() : null, sender != null ? sender.name() : params.name().getString(), text, whisper,
			params.chatType().is(ChatType.TEAM_MSG_COMMAND_INCOMING) || params.chatType().is(ChatType.TEAM_MSG_COMMAND_OUTGOING));
	}

	/** Shared by the Fabric hook and the dev endpoint that fakes other players' lines. Never marks a line as yours. */
	static void received(@Nullable UUID senderId, String senderName, String text, boolean whisper, boolean team) {
		Minecraft mc = Minecraft.getInstance();
		if (senderId != null && mc.player != null && senderId.equals(mc.player.getUUID())) {
			return; // the server's echo of a line you typed; the send hook already reported it
		}
		if (whisper) {
			return; // private messages to or from you stay private
		}
		String name = senderName.replaceAll("[^A-Za-z0-9_]", "");
		Events.addChat((team ? "team chat from " : "chat from ") + (name.isEmpty() ? "someone" : name) + ": " + quote(text));
	}

	/** Fabric ClientReceiveMessageEvents.GAME: system lines (deaths, joins, advancements, /tellraw). */
	public static void onGameMessage(Component message, boolean overlay) {
		if (overlay) {
			return; // the action bar above the hotbar, not chat
		}
		if (message.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc && tc.getKey().equals("chat.type.admin")) {
			return; // "[@: ...]": a command's output echoed to OPs (a repeating command block sends one every tick), not news
		}
		Advancements.heard(message);
		String text = message.getString();
		long now = System.currentTimeMillis();
		OURS.values().removeIf(t -> now - t > 10_000);
		if (OURS.remove(text) != null) {
			return; // our own /tellraw coming back
		}
		String shown = quote(text.length() > 300 ? text.substring(0, 300) + "..." : text);
		ROUTINE.values().removeIf(t -> now - t > 10_000);
		if (ROUTINE.remove(text) != null) {
			Events.addChatRoutine("reply to a command your user typed: " + shown);
			return;
		}
		Events.addChat("server line: " + shown);
	}

	/** Replies to commands you typed: reported to Claude as routine, so they ride along instead of waking it. */
	private static final Map<String, Long> ROUTINE = new HashMap<>();

	static void routine(String text) {
		ROUTINE.put(text, System.currentTimeMillis());
	}

	/** A line that will show in chat but isn't for Claude (replies to the dev endpoints' commands). */
	static void dontReport(String text) {
		OURS.put(text, System.currentTimeMillis());
	}

	/** JSON-style quoting, so a line can't end itself early or pass for another kind of entry. */
	static String quote(String s) {
		return QUOTER.toJson(s);
	}

	// ---- out ----

	/** Says something in chat as "[Claude] ..." (another agent: its name) to everyone, or to one player. Client thread. */
	public static String say(String text, @Nullable String to) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() == null) {
			return "not in a world";
		}
		String target = "@a";
		if (to != null && !to.isBlank() && !to.equalsIgnoreCase("everyone") && !to.equals("@a")) {
			target = null;
			for (PlayerInfo p : mc.getConnection().getOnlinePlayers()) {
				if (p.getProfile().name().equalsIgnoreCase(to.strip())) {
					target = p.getProfile().name();
				}
			}
			if (target == null) {
				// Lists who is online, and which one is the local player, so Claude can learn the right name from the refusal (since 2026-12-09).
				List<String> names = new java.util.ArrayList<>();
				for (PlayerInfo p : mc.getConnection().getOnlinePlayers()) {
					String nm = p.getProfile().name();
					names.add(mc.player != null && nm.equals(mc.player.getName().getString()) ? nm + " (your user)" : nm);
				}
				return "no player named " + to + " is online; online: " + String.join(", ", names);
			}
		}
		// The section sign starts a legacy formatting code; nobody needs it in a reply.
		List<String> lines = wrap(text.replace("§", "").strip());
		if (lines.isEmpty()) {
			return "nothing to say";
		}
		long now = System.currentTimeMillis();
		while (!SENT.isEmpty() && now - SENT.peekFirst() > WINDOW_MS) {
			SENT.removeFirst();
		}
		int room = Math.min(LINES_PER_REPLY, LINES_PER_WINDOW - SENT.size());
		if (room <= 0) {
			return String.format(Locale.ROOT, "said nothing: %d lines in the last 30 s is the limit; the next line is allowed in %d s",
				LINES_PER_WINDOW, (WINDOW_MS - (now - SENT.peekFirst())) / 1000 + 1);
		}
		int n = Math.min(room, lines.size());
		for (int i = 0; i < n; i++) {
			String line = lines.get(i);
			String tag = "[" + Agent.displayName() + "] ";
			// The name's own color, or the one chosen in the settings (mc2p.hub.Settings.tagColor; since 2026-12-15).
			String color = mc2p.hub.Settings.tagColor();
			Avatar.send("tellraw " + target + " {text:\"" + tag + "\",color:\"" + color + "\",extra:[{text:" + StringTag.quoteAndEscape(line) + ",color:\"white\"}]}");
			OURS.put(tag + line, now);
			SENT.addLast(now);
		}
		String said = "said " + n + (n == 1 ? " line" : " lines") + (target.equals("@a") ? " to everyone" : " to " + target);
		return n < lines.size() ? said + "; cut " + (lines.size() - n) + " more (at most " + LINES_PER_REPLY + " lines a reply, "
			+ LINES_PER_WINDOW + " in 30 s)" : said;
	}

	/** Splits on newlines, then wraps each line at the last space before 256 characters. */
	static List<String> wrap(String text) {
		List<String> out = new ArrayList<>();
		for (String para : text.split("\\R")) {
			String rest = para.strip();
			while (rest.length() > LINE_CHARS) {
				int cut = rest.lastIndexOf(' ', LINE_CHARS);
				if (cut < LINE_CHARS / 2) {
					cut = LINE_CHARS;
				}
				out.add(rest.substring(0, cut).strip());
				rest = rest.substring(cut).strip();
			}
			if (!rest.isEmpty()) {
				out.add(rest);
			}
		}
		return out;
	}

	/** "Claude joined the game" / "Claude left the game", in yellow, the same message a player gets. */
	static void announce(boolean joined) {
		String key = joined ? "multiplayer.player.joined" : "multiplayer.player.left";
		Avatar.send("tellraw @a {translate:\"" + key + "\",with:[\"" + Agent.displayName() + "\"],color:\"yellow\"}");
		OURS.put(Component.translatable(key, Agent.displayName()).getString(), System.currentTimeMillis());
	}
}
