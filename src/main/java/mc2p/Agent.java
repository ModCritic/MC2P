package mc2p;

import java.nio.file.Path;

/**
 * Which agent this copy of the mod's classes is: mc2p.hub.Hub loads one copy per Claude session and sets this before
 * anything else in it runs. The first agent is "claude", with its files right in ~/.mc2p; the others' are in
 * ~/.mc2p/agents/<name>/.
 */
public final class Agent {
	static String name = "claude";
	static int id;
	static Path dir = Path.of(System.getProperty("user.home"), ".mc2p");

	private Agent() {}

	public static void set(String name, int id, Path dir) {
		Agent.name = name;
		Agent.id = id;
		Agent.dir = dir;
	}

	/**
	 * The mannequin's CustomName as SNBT: the name as a plain string, or for the lead with "Name tag: Chat color" on in the
	 * settings, a text component in the chat color.
	 */
	static String customNameSnbt() {
		String n = displayName();
		return isDefault() && mc2p.hub.Settings.colorNameTag()
			? "{text:\"" + n + "\",color:\"" + mc2p.hub.Settings.tagColor() + "\"}"
			: "\"" + n + "\"";
	}

	/** The name the local player addresses this agent by in chat ("<name>, ..."): its name tag for the lead. */
	static String chatName() {
		return isDefault() ? mc2p.hub.Settings.name() : name;
	}

	/** The lead's name, for messages that tell a helper whom to report to. */
	static String leadName() {
		return mc2p.hub.Settings.name();
	}

	static boolean isDefault() {
		return id == 0;
	}

	/** A helper the lead started (subagent_<model>_<n>): ephemeral, creative only. */
	static boolean isHelper() {
		return mc2p.hub.Hub.isHelper(name);
	}

	/**
	 * The mannequin's name tag: the name chosen in the settings for the first agent ("Claude" unless changed; since
	 * 2026-12-15), "subagent_Opus_3" for a helper (model capitalized), the agent's name for the rest.
	 */
	static String displayName() {
		if (isDefault()) {
			return mc2p.hub.Settings.name();
		}
		String[] p = name.split("_");
		if (isHelper() && p.length == 3 && !p[1].isEmpty()) {
			return "subagent_" + Character.toUpperCase(p[1].charAt(0)) + p[1].substring(1) + "_" + p[2];
		}
		return name;
	}
}
