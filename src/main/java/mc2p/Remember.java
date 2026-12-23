package mc2p;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Which mannequin belongs to which world, so a new session gets its body back. Kept in this agent's folder: bound.json
 * (world key to UUID) and seen.json (where it last stood). A world this PC has no entry for (a server whose address
 * changed, a copied world) falls back to the nearest loaded mannequin this PC has played before (since 2026-12-22).
 */
final class Remember {
	private Remember() {}

	/** The world the bound mannequin is in. */
	private static @Nullable String boundIn;
	/** The world being searched, since when, and whether the search is over. */
	private static @Nullable String searching;
	private static int searchTicks, nearTicks;
	private static @Nullable Vec3 savedAt;
	private static int saveTicks;

	private static Path file(String name) {
		return Bridge.infoFile().resolveSibling(name);
	}

	static JsonObject read(String name) {
		try {
			return Files.isRegularFile(file(name)) ? JsonParser.parseString(Files.readString(file(name))).getAsJsonObject() : new JsonObject();
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p could not read {}", name, e);
			return new JsonObject();
		}
	}

	static void write(String name, JsonObject o) {
		try {
			Files.createDirectories(file(name).getParent());
			Files.writeString(file(name), o.toString());
		} catch (Exception e) {
			Mc2pClient.LOG.warn("mc2p could not save {}", name, e);
		}
	}

	/** The bound mannequin changed: null when it was despawned. */
	static void save(@Nullable UUID uuid) {
		String key = Avatar.worldKey();
		if (key == null) {
			return;
		}
		boundIn = uuid == null ? null : key;
		searching = uuid == null ? key : null; // a despawn isn't undone by picking another body up
		searchTicks = Integer.MAX_VALUE;
		savedAt = null;
		JsonObject o = read("bound.json");
		if (uuid == null) {
			o.remove(key);
		} else {
			o.addProperty(key, uuid.toString());
		}
		write("bound.json", o);
	}

	/** Dev only: search again, as after a game restart. */
	static void restart() {
		boundIn = searching = null;
	}

	static @Nullable UUID remembered(String key) {
		JsonObject o = read("bound.json");
		try {
			return o.has(key) ? UUID.fromString(o.get(key).getAsString()) : null;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** Where the remembered mannequin last stood, when that's known: {uuid, dim, x, y, z}. */
	static @Nullable JsonObject seen(String key, UUID id) {
		JsonObject s = read("seen.json").getAsJsonObject(key);
		return s != null && s.has("uuid") && s.get("uuid").getAsString().equals(id.toString()) ? s : null;
	}

	private static Vec3 pos(JsonObject s) {
		return new Vec3(s.get("x").getAsDouble(), s.get("y").getAsDouble(), s.get("z").getAsDouble());
	}

	/** Client tick, in a world. */
	static void tick(Minecraft mc) {
		String key = Avatar.worldKey();
		if (key == null || mc.player == null) {
			return;
		}
		if (Avatar.uuid() != null) {
			if (boundIn != null && !boundIn.equals(key)) {
				Avatar.letGo(); // another world, without a restart in between: that body isn't here
			} else {
				track(key);
				return;
			}
		}
		if (!key.equals(searching)) {
			searching = key;
			searchTicks = nearTicks = 0;
		}
		if (searchTicks == Integer.MAX_VALUE || ++searchTicks % 10 != 0) {
			return;
		}
		UUID id = remembered(key);
		if (id != null) {
			Mannequin m = loaded(mc, id);
			if (m != null) {
				Avatar.bind(id);
				Events.add(String.format(Locale.ROOT, "you're back in the body you had in this world, at %.0f %.0f %.0f", m.getX(), m.getY(), m.getZ()), null);
				return;
			}
			// Not here. It may just not be loaded: only standing where it was, without it, says it's gone.
			JsonObject s = seen(key, id);
			boolean here = s != null && s.get("dim").getAsString().equals(mc.level.dimension().identifier().toString())
				&& pos(s).distanceTo(mc.player.position()) < 24;
			nearTicks = here ? nearTicks + 10 : 0;
			if (s != null && nearTicks < 100 || s == null && searchTicks < 100) {
				return;
			}
		}
		// Entities come in over the first moments after a join: the nearest one is only known once they're here.
		if (!Agent.isDefault() || searchTicks < 60) {
			return;
		}
		Mannequin near = null;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (e instanceof Mannequin m && !m.isDeadOrDying() && ours(m) && (near == null || m.distanceToSqr(mc.player) < near.distanceToSqr(mc.player))) {
				near = m;
			}
		}
		if (near != null) {
			adopt(near.getUUID(), key);
			Avatar.bind(near.getUUID());
			Events.add(String.format(Locale.ROOT, "this world's saved body wasn't found, so you're in the nearest one you've played before, at %.0f %.0f %.0f",
				near.getX(), near.getY(), near.getZ()), null);
		}
	}

	static @Nullable Mannequin loaded(Minecraft mc, UUID id) {
		for (Entity e : mc.level.entitiesForRendering()) {
			if (e instanceof Mannequin m && id.equals(e.getUUID())) {
				return m;
			}
		}
		return null;
	}

	/** One of the mod's, played from this PC: its inventory copy is here. Another player's agent on the same server has none. */
	private static boolean ours(Mannequin m) {
		var line = ((mc2p.mixin.MannequinAccessor) m).mc2p$description();
		return line != null && line.getString().equals("(MC)2P") && Files.isRegularFile(file("inventory").resolve(m.getUUID() + ".json"));
	}

	/** What was saved under this world's old key (its bed or anchor, the blocks it placed) moves to the new one. */
	private static void adopt(UUID id, String key) {
		for (var e : read("bound.json").entrySet()) {
			if (!e.getKey().equals(key) && e.getValue().isJsonPrimitive() && e.getValue().getAsString().equals(id.toString())) {
				Spawn.adopt(e.getKey(), key);
				Memory.adopt(e.getKey(), key);
			}
		}
	}

	/** Every 5 s, where the bound mannequin stands, if it moved. */
	private static void track(String key) {
		Mannequin m = Avatar.entity();
		if (m == null || ++saveTicks % 100 != 0 || savedAt != null && savedAt.distanceTo(m.position()) < 1) {
			return;
		}
		at(m.level().dimension().identifier().toString(), m.position());
	}

	/** Where the bound mannequin stands: read from the world, or where a new one was just sent. */
	static void at(String dim, Vec3 pos) {
		String key = Avatar.worldKey();
		if (key == null || Avatar.uuid() == null) {
			return;
		}
		savedAt = pos;
		JsonObject s = new JsonObject();
		s.addProperty("uuid", String.valueOf(Avatar.uuid()));
		s.addProperty("dim", dim);
		s.addProperty("x", Math.round(savedAt.x * 10) / 10.0);
		s.addProperty("y", Math.round(savedAt.y * 10) / 10.0);
		s.addProperty("z", Math.round(savedAt.z * 10) / 10.0);
		JsonObject o = read("seen.json");
		o.add(key, s);
		write("seen.json", o);
	}

	/** Status, with nothing bound: what this world had, and what to do. */
	static String unbound(Minecraft mc) {
		String key = Avatar.worldKey();
		UUID id = key == null ? null : remembered(key);
		if (id == null) {
			return "no: call mc2p_spawn to get a body";
		}
		JsonObject s = seen(key, id);
		String where = "";
		if (s != null && mc.player != null) {
			String dim = s.get("dim").getAsString();
			boolean same = dim.equals(mc.level.dimension().identifier().toString());
			where = String.format(Locale.ROOT, " It was last at %.0f %.0f %.0f%s.", pos(s).x, pos(s).y, pos(s).z,
				same ? String.format(Locale.ROOT, ", %.0f blocks from your user", pos(s).distanceTo(mc.player.position())) : " in " + dim.replaceFirst("^minecraft:", ""));
		}
		return "not yet: the body you had in this world isn't loaded." + where
			+ " You get it back when your user is near it, or types /mc2p tp in the game to teleport it to them. mc2p_spawn makes a new one instead and leaves that one, with its items, behind";
	}
}
