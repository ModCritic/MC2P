package mc2p.hub;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * The player's (MC)²P settings: what the lead mannequin is called and which skin it wears (since 2026-12-15). Kept in
 * ~/.mc2p/config.json, written by ConfigScreen and read by every agent and by the MCP server (for the name it puts in
 * its instructions). Loaded once, in the hub, so every agent sees the same values; `version` counts changes so each agent
 * can notice one on its own tick.
 */
public final class Settings {
	private Settings() {}

	/** The name presets the screen offers; any other name is "Custom". */
	public static final String[] PRESETS = {"Claude", "ChatGPT", "Gemini", "Grok"};
	/** The game's built-in skins (DefaultPlayerSkin), each in a wide and a slim version. */
	public static final String[] BUILT_IN = {"steve", "alex", "ari", "efe", "kai", "makena", "noor", "sunny", "zuri"};

	public enum Kind { DEFAULT, PLAYER, BUILT_IN }

	/** DEFAULT: the mannequin's own look (or the skin the agent asks for at spawn); PLAYER: a player's skin, by name. */
	public record Skin(Kind kind, String player, String builtIn, boolean slim) {
		public static final Skin DEFAULT = new Skin(Kind.DEFAULT, "", "steve", false);
	}

	private static volatile String name = "Claude";
	private static volatile Skin skin = Skin.DEFAULT;
	/** The chat tag's color as "#RRGGBB", or "" for the name's own (defaultColor). */
	private static volatile String color = "";
	/** When true the mannequin's name tag is drawn in the chat color too, not white (since 2026-12-15). */
	private static volatile boolean colorNameTag;
	private static volatile int version;
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	static {
		load();
	}

	public static Path file() {
		return Hub.base().resolve("config.json");
	}

	public static String name() {
		return name;
	}

	public static Skin skin() {
		return skin;
	}

	public static boolean colorNameTag() {
		return colorNameTag;
	}

	/** "#RRGGBB" when a custom color is set, else "". */
	public static String customColor() {
		return color;
	}

	/**
	 * Each preset name's chat tag color (chosen 2026-12-15), and Minecraft's aqua for any other name, so a
	 * name never wears another company's color by accident.
	 */
	public static String defaultColor(String forName) {
		return switch (forName) {
			case "Claude" -> "#D97757";
			case "ChatGPT" -> "#74AA9C";
			case "Gemini" -> "#3388FF";
			case "Grok" -> "#121212";
			default -> "#55FFFF";
		};
	}

	/** The color the chat tag ("[Claude] ...") is drawn in: the custom one, or the name's own. */
	public static String tagColor() {
		return color.isEmpty() ? defaultColor(name) : color;
	}

	/** "#RRGGBB" or "RRGGBB" in hex digits; returns it as "#RRGGBB" (upper case), or null when it isn't one. */
	public static String normalizeColor(String s) {
		if (s == null) {
			return null;
		}
		String t = s.strip();
		if (t.startsWith("#")) {
			t = t.substring(1);
		}
		return t.matches("[0-9A-Fa-f]{6}") ? "#" + t.toUpperCase(Locale.ROOT) : null;
	}

	/** Goes up by one on every change, so an agent can tell its mannequin needs updating. */
	public static int version() {
		return version;
	}

	/**
	 * 1 to 16 characters, starting with a letter or digit: letters, digits, spaces, '_', '.', '-'. Nothing that needs
	 * quoting, since the name goes into commands (CustomName, /tellraw) as it is.
	 */
	public static boolean validName(String s) {
		return s != null && s.matches("[A-Za-z0-9][A-Za-z0-9 _.\\-]{0,15}") && !s.endsWith(" ");
	}

	/** A Minecraft username, the form the game's own profile lookup takes. */
	public static boolean validPlayer(String s) {
		return s != null && s.matches("[A-Za-z0-9_]{3,16}");
	}

	public static synchronized void set(String newName, Skin newSkin) {
		set(newName, newSkin, color);
	}

	public static synchronized void set(String newName, Skin newSkin, String newColor) {
		set(newName, newSkin, newColor, colorNameTag);
	}

	/** newColor: "" for the name's own color, or a hex color (normalizeColor); nameTag: color the name tag too. */
	public static synchronized void set(String newName, Skin newSkin, String newColor, boolean nameTag) {
		String c = newColor == null || newColor.isBlank() ? "" : normalizeColor(newColor);
		if (c == null) {
			throw new IllegalArgumentException("bad color: " + newColor);
		}
		if (!validName(newName)) {
			throw new IllegalArgumentException("bad name: " + newName);
		}
		if (newSkin.kind() == Kind.PLAYER && !validPlayer(newSkin.player())) {
			throw new IllegalArgumentException("bad player name: " + newSkin.player());
		}
		name = newName;
		skin = newSkin;
		color = c;
		colorNameTag = nameTag;
		version++;
		save();
	}

	/** The skin as the mannequin's `profile` SNBT: an empty profile, a username, or a built-in texture and model. */
	public static String profileSnbt(Skin s) {
		return switch (s.kind()) {
			case DEFAULT -> "{}";
			case PLAYER -> "\"" + s.player() + "\"";
			case BUILT_IN -> "{texture:\"" + texture(s) + "\",model:\"" + (s.slim() ? "slim" : "wide") + "\"}";
		};
	}

	/** The same profile as JSON, for decoding with ResolvableProfile.CODEC (the screen's preview). */
	public static JsonElement profileJson(Skin s) {
		return switch (s.kind()) {
			case DEFAULT -> new JsonObject();
			case PLAYER -> new JsonPrimitive(s.player());
			case BUILT_IN -> {
				JsonObject o = new JsonObject();
				o.addProperty("texture", texture(s));
				o.addProperty("model", s.slim() ? "slim" : "wide");
				yield o;
			}
		};
	}

	private static String texture(Skin s) {
		return "minecraft:entity/player/" + (s.slim() ? "slim" : "wide") + "/" + s.builtIn();
	}

	// ---- the file ----

	private static void load() {
		Path f = file();
		if (!Files.isRegularFile(f)) {
			return;
		}
		try {
			JsonObject o = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), JsonObject.class);
			String n = o.has("name") ? o.get("name").getAsString() : "Claude";
			Skin k = Skin.DEFAULT;
			if (o.has("skin") && o.get("skin").isJsonObject()) {
				JsonObject sk = o.getAsJsonObject("skin");
				Kind kind = Kind.valueOf(sk.has("kind") ? sk.get("kind").getAsString().toUpperCase(Locale.ROOT) : "DEFAULT");
				String player = sk.has("player") ? sk.get("player").getAsString() : "";
				String builtIn = sk.has("builtIn") ? sk.get("builtIn").getAsString().toLowerCase(Locale.ROOT) : "steve";
				boolean slim = sk.has("slim") && sk.get("slim").getAsBoolean();
				if (!java.util.Arrays.asList(BUILT_IN).contains(builtIn)) {
					builtIn = "steve";
				}
				k = new Skin(kind, player, builtIn, slim);
				if (kind == Kind.PLAYER && !validPlayer(player)) {
					k = Skin.DEFAULT;
				}
			}
			name = validName(n) ? n : "Claude";
			skin = k;
			String c = o.has("color") ? normalizeColor(o.get("color").getAsString()) : null;
			color = c != null ? c : "";
			colorNameTag = o.has("colorNameTag") && o.get("colorNameTag").getAsBoolean();
		} catch (Exception e) {
			mc2p.hub.Hub.LOG.warn("[MC2P] couldn't read {}, using the defaults: {}", f, e.toString());
		}
	}

	private static void save() {
		JsonObject o = new JsonObject();
		o.addProperty("name", name);
		o.addProperty("color", color);
		o.addProperty("colorNameTag", colorNameTag);
		JsonObject sk = new JsonObject();
		sk.addProperty("kind", skin.kind().name().toLowerCase(Locale.ROOT));
		sk.addProperty("player", skin.player());
		sk.addProperty("builtIn", skin.builtIn());
		sk.addProperty("slim", skin.slim());
		o.add("skin", sk);
		try {
			Path f = file();
			Files.createDirectories(f.getParent());
			Path tmp = f.resolveSibling("config.json.tmp");
			Files.writeString(tmp, GSON.toJson(o) + "\n", StandardCharsets.UTF_8);
			Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (Exception e) {
			mc2p.hub.Hub.LOG.warn("[MC2P] couldn't save the settings: {}", e.toString());
		}
	}
}
