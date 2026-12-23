package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * /mc2p tp, typed by the user (2026-12-23): teleports the agent's body to them from wherever it is. /tp finds only loaded entities,
 * so for a body too far away the chunk it stands in is loaded with /forceload first and let go once it's here. The body itself
 * moves, items and all; no second one is made. The agent has no tool for it: that's the user's to decide.
 */
final class Teleport {
	private Teleport() {}

	private static final String ADDED = "commands.forceload.added.single", ALREADY = "commands.forceload.added.failure";
	private static final String MOVED = "commands.teleport.success.location.single", NOT_FOUND = "argument.entity.notfound.entity";
	private static final int GIVE_UP = 300;

	private static @Nullable Job job;
	/** The world whose chunks left loaded by an earlier game were let go of. */
	private static @Nullable String cleaned;

	private static final class Job {
		final String world;
		final UUID id;
		final @Nullable JsonObject from; // {dim, x, y, z}
		final List<long[]> forced = new ArrayList<>();
		int ticks, nextTry = 3, rings;
		@Nullable CompletableFuture<Component> reply;
		@Nullable Vec3 to;

		Job(String world, UUID id, @Nullable JsonObject from) {
			this.world = world;
			this.id = id;
			this.from = from;
		}
	}

	/** Starts it; what to tell the user now. */
	static String start() {
		Minecraft mc = Minecraft.getInstance();
		String world = Avatar.worldKey();
		if (mc.player == null || world == null) {
			return "not in a world";
		}
		if (!mc.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
			return "you need to be an operator (or have cheats on) here for /tp and /forceload";
		}
		if (job != null) {
			return "already on it";
		}
		String name = Agent.displayName();
		if (Avatar.uuid() != null && Body.isDead()) {
			return name + " died, so there's no body to teleport; /mc2p spawn makes a new one";
		}
		UUID id = Avatar.uuid() != null ? Avatar.uuid() : Remember.remembered(world);
		if (id == null) {
			return name + " has no body in this world; /mc2p spawn makes one";
		}
		JsonObject from = Remember.seen(world, id);
		if (from == null && Remember.loaded(mc, id) == null) {
			return name + "'s body isn't loaded, and where it was isn't known: go near it, or /mc2p spawn makes a new one";
		}
		if (spot() == null) {
			return "there's nothing for " + name + " to stand on near you or below you; try again somewhere with ground";
		}
		Actions.cancel("your user teleported you to them");
		job = new Job(world, id, from);
		return "teleporting " + name + " to you...";
	}

	/** Beside the user, or on the ground below one who's flying: a body put in midair there would fall to its death. */
	private static @Nullable Vec3 spot() {
		Vec3 at = Spawn.spotNear(5);
		return at != null ? at : Spawn.spotBelow();
	}

	/** Client tick. */
	static void tick(Minecraft mc) {
		String world = Avatar.worldKey();
		if (world == null || mc.player == null) {
			job = null; // the world was left: what stayed loaded is let go of on the next visit
			cleaned = null;
			return;
		}
		if (!world.equals(cleaned)) {
			cleaned = world;
			letGoOfOld(world);
		}
		Job j = job;
		if (j == null) {
			return;
		}
		if (!j.world.equals(world)) {
			job = null;
			return;
		}
		j.ticks++;
		if (j.reply != null) {
			if (!j.reply.isDone()) {
				return;
			}
			String key = key(j.reply);
			j.reply = null;
			if (key.equals(MOVED)) {
				end(j, true);
				return;
			}
			j.nextTry = j.ticks + 8; // its chunk is still loading
		}
		Mannequin here = Remember.loaded(mc, j.id);
		if (here != null && j.to != null && here.position().distanceTo(j.to) < 3) {
			end(j, true); // it came, with command feedback off
		} else if (j.ticks > GIVE_UP) {
			end(j, false);
		} else if (j.ticks >= j.nextTry) {
			if (here == null && j.from != null && (j.rings == 0 || j.rings == 1 && j.ticks > 60)) {
				force(j); // its own chunk, then the ones around: the last position can be a few seconds old
			}
			Vec3 to = spot();
			if (to == null) { // the user moved out over nothing: wait for them to come back over ground
				j.nextTry = j.ticks + 10;
				return;
			}
			j.to = to;
			j.reply = Feedback.expectAny(Set.of(MOVED, NOT_FOUND), 2000);
			Avatar.send(String.format(Locale.ROOT, "execute in %s run tp %s %.3f %.3f %.3f", mc.level.dimension().identifier(), j.id, to.x, to.y, to.z));
		}
	}

	private static String key(CompletableFuture<Component> f) {
		try {
			return Hands.find(f.join()).getContents() instanceof TranslatableContents t ? t.getKey() : "";
		} catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException e) {
			return "";
		}
	}

	/** Loads the next ring of chunks around where the body was, noting the ones that weren't loaded that way before. */
	private static void force(Job j) {
		String dim = j.from.get("dim").getAsString();
		ChunkPos c = ChunkPos.containing(BlockPos.containing(j.from.get("x").getAsDouble(), 0, j.from.get("z").getAsDouble()));
		for (int dx = -j.rings; dx <= j.rings; dx++) {
			for (int dz = -j.rings; dz <= j.rings; dz++) {
				if (Math.max(Math.abs(dx), Math.abs(dz)) != j.rings) {
					continue;
				}
				long[] at = {(c.x() + dx) * 16L + 8, (c.z() + dz) * 16L + 8};
				// "Already" comes back as an error, which shows whatever the feedback gamerule says: silence means it was added.
				Feedback.expectAny(Set.of(ADDED, ALREADY), 3000).whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
					if (r != null && Hands.find(r).getContents() instanceof TranslatableContents t && t.getKey().equals(ALREADY)) {
						j.forced.removeIf(o -> o == at);
						note(j.world, dim, j.forced);
					}
				}));
				j.forced.add(at);
				Avatar.send("execute in " + dim + " run forceload add " + at[0] + " " + at[1]);
			}
		}
		j.rings++;
		note(j.world, dim, j.forced);
	}

	private static void end(Job j, boolean came) {
		job = null;
		if (!j.forced.isEmpty()) {
			letGo(j.from.get("dim").getAsString(), j.forced);
			note(j.world, "", List.of());
		}
		String name = Agent.displayName();
		if (came) {
			if (Avatar.uuid() == null) {
				Avatar.bind(j.id);
			}
			Events.addUrgent("your user teleported you to them", null);
			Mc2pClient.say(name + " is with you");
		} else {
			Mc2pClient.say("couldn't find " + name + "'s body" + (j.from == null ? "" : String.format(Locale.ROOT, " around %.0f %.0f %.0f",
				j.from.get("x").getAsDouble(), j.from.get("y").getAsDouble(), j.from.get("z").getAsDouble())) + "; /mc2p spawn makes a new one");
		}
	}

	private static void letGo(String dim, List<long[]> chunks) {
		for (long[] at : chunks) {
			Avatar.send("execute in " + dim + " run forceload remove " + at[0] + " " + at[1]);
		}
	}

	/** Chunks this holds loaded, kept in a file until they're let go: a forced chunk stays in the world's save. */
	private static void note(String world, String dim, List<long[]> chunks) {
		JsonObject all = Remember.read("forced.json");
		all.remove(world);
		if (!chunks.isEmpty()) {
			JsonObject o = new JsonObject();
			o.addProperty("dim", dim);
			JsonArray a = new JsonArray();
			chunks.forEach(c -> a.add(c[0] + " " + c[1]));
			o.add("chunks", a);
			all.add(world, o);
		}
		Remember.write("forced.json", all);
	}

	private static void letGoOfOld(String world) {
		JsonObject o = Remember.read("forced.json").getAsJsonObject(world);
		if (o == null) {
			return;
		}
		List<long[]> chunks = new ArrayList<>();
		for (var e : o.getAsJsonArray("chunks")) {
			String[] xz = e.getAsString().split(" ");
			chunks.add(new long[] {Long.parseLong(xz[0]), Long.parseLong(xz[1])});
		}
		letGo(o.get("dim").getAsString(), chunks);
		note(world, "", List.of());
	}
}
