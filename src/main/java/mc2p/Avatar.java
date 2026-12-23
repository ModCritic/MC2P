package mc2p;

import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import org.jspecify.annotations.Nullable;

/**
 * The mannequin Claude controls. The server only ever hears vanilla commands sent by the local
 * player, which is why this works on servers that can't be modded (a Realm) as long as the player is OP.
 */
public final class Avatar {
	public static final String TAG = "mc2p";

	private static @Nullable UUID uuid;
	private static @Nullable Mannequin cached;

	private Avatar() {}

	public static @Nullable UUID uuid() {
		return uuid;
	}

	/** The client-side copy of the bound mannequin, or null if it isn't loaded on this client. */
	public static @Nullable Mannequin entity() {
		Minecraft mc = Minecraft.getInstance();
		if (uuid == null || mc.level == null) {
			cached = null;
			return null;
		}
		if (cached != null && !cached.isRemoved() && cached.level() == mc.level) {
			return cached;
		}
		cached = null;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (e instanceof Mannequin m && uuid.equals(e.getUUID())) {
				cached = m;
				break;
			}
		}
		return cached;
	}

	/**
	 * Summons a fresh mannequin at the player's feet, facing where the player faces. We pick the
	 * UUID ourselves because entity tags are not synced to clients, so the UUID is the only way the
	 * client can tell which mannequin is ours.
	 */
	public static String spawn(@Nullable String skin) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return "not in a world";
		}
		// A helper (since 2026-12-09): creative only, once per claim, beside the lead's mannequin.
		net.minecraft.world.phys.Vec3 beside = null;
		float yaw = mc.player.getYRot();
		if (Agent.isHelper()) {
			if (helperDied) {
				return "you died: subagents don't respawn. Stop, and give " + Agent.leadName() + " a short report of what you finished.";
			}
			if (!mc2p.hub.Hub.helpersAllowed()) {
				return mc2p.hub.Hub.helpersRefusal();
			}
			Entity lead = mc2p.hub.Hub.lead();
			if (lead == null) {
				return Agent.leadName() + "'s mannequin isn't loaded on this client, and a subagent spawns beside it";
			}
			beside = besideLead(mc, lead);
			yaw = lead.getYRot();
		}
		// Replacing a dead mannequin is a respawn: a player who respawns gets no "left"/"joined" lines.
		boolean respawn = uuid != null && Body.isDead() && !Agent.isHelper();
		if (uuid != null) {
			despawn(!respawn);
		}
		UUID id = UUID.randomUUID();
		int[] ints = UUIDUtil.uuidToIntArray(id);
		StringBuilder nbt = new StringBuilder("{UUID:[I;")
			.append(ints[0]).append(',').append(ints[1]).append(',').append(ints[2]).append(',').append(ints[3])
			.append("],Tags:[\"").append(TAG).append("\"],CustomName:").append(Agent.customNameSnbt()).append(",CustomNameVisible:1b,description:\"(MC)2P\"")
			.append(",Rotation:[").append(fmt(yaw)).append("f,0f]");
		// The skin chosen in the settings wins for the lead; with "Default" there, a skin the agent asks for applies.
		mc2p.hub.Settings.Skin chosen = mc2p.hub.Settings.skin();
		if (Agent.isDefault() && chosen.kind() != mc2p.hub.Settings.Kind.DEFAULT) {
			nbt.append(",profile:").append(mc2p.hub.Settings.profileSnbt(chosen));
		} else if (skin != null && skin.matches("[A-Za-z0-9_]{1,16}")) {
			nbt.append(",profile:\"").append(skin).append('"');
		}
		nbt.append('}');
		lookVersion = mc2p.hub.Settings.version();
		// A player respawns at the bed it last slept in, if it's still there (Bed).
		net.minecraft.world.phys.Vec3 bed = beside; // a helper beside Claude; the lead goes where Spawn says, after the summon
		Spawn.Place place = beside == null ? Spawn.place(id.toString()) : null;
		uuid = id;
		cached = null;
		Motor.reset(yaw, 0f);
		Watcher.reset();
		send("summon minecraft:mannequin " + (bed != null ? String.format(java.util.Locale.ROOT, "%.3f %.3f %.3f", bed.x, bed.y, bed.z) : "~ ~ ~") + " " + nbt);
		if (place != null) {
			for (String c : place.after()) {
				send(c);
			}
		}
		if (!respawn) {
			Chat.announce(true);
		}
		Inventory.onBind(true);
		Remember.save(uuid);
		if (place != null) {
			Remember.at(place.dim(), place.at());
		}
		Body.newBody(place);
		// A spectating player's feet can be inside a block; the mannequin isn't a spectator and suffocates there (seen 2026-12-09).
		if (place != null) {
			return "summoned " + id + " " + place.where() + (place.note() != null ? "; " + place.note() : "");
		}
		var box = net.minecraft.world.entity.EntityTypes.MANNEQUIN.getDimensions().makeBoundingBox(bed);
		if (!mc.level.noCollision(box)) {
			return "summoned " + id + "; careful: that spot is inside a block (is your user spectating?), so it's taking"
				+ " suffocation damage until it gets out or your user moves to open ground and you spawn again";
		}
		return "summoned " + id;
	}

	/** Set when a helper's mannequin dies: helpers don't respawn. Cleared when the name is handed out again. */
	static volatile boolean helperDied;

	/**
	 * A free spot about 2 blocks beside the lead (right, left, behind, then diagonally behind), with something to stand on
	 * within a block below; the lead's own spot if none is free.
	 */
	private static net.minecraft.world.phys.Vec3 besideLead(Minecraft mc, Entity lead) {
		double rad = Math.toRadians(lead.getYRot());
		double fx = -Math.sin(rad), fz = Math.cos(rad), rx = -fz, rz = fx;
		double[][] offs = {{0, 2}, {0, -2}, {-2, 0}, {-2, 2}, {-2, -2}, {2, 2}, {2, -2}, {0, 3}, {0, -3}};
		var dims = net.minecraft.world.entity.EntityTypes.MANNEQUIN.getDimensions();
		for (double[] o : offs) {
			net.minecraft.world.phys.Vec3 p = lead.position().add(fx * o[0] + rx * o[1], 0, fz * o[0] + rz * o[1]);
			var box = dims.makeBoundingBox(p);
			if (mc.level.noCollision(box) && !mc.level.noCollision(box.move(0, -1.0, 0))) {
				return p;
			}
		}
		return lead.position();
	}

	/** Binds to a mannequin that already exists, by UUID string. */
	public static void bind(UUID id) {
		Spawn.readRadius();
		uuid = id;
		cached = null;
		Mannequin m = entity();
		Motor.reset(m != null ? m.getYRot() : 0f, m != null ? m.getXRot() : 0f);
		send("data merge entity " + id + " {NoGravity:0b}"); // in case the game closed while it was flying
		Inventory.onBind(false);
		Remember.save(uuid);
		Body.newBody(null);
		syncLook(false);
	}

	/** The settings version the lead's mannequin last got its name and skin from (-1: not yet). */
	private static int lookVersion = -1;

	/** Each tick: the settings changed (the settings screen, /mc2p config), so the lead's mannequin follows. */
	static void tickSettings() {
		if (uuid != null && Agent.isDefault() && lookVersion != mc2p.hub.Settings.version()) {
			syncLook(true);
		}
	}

	/**
	 * Gives the lead's mannequin the name and skin from the settings. On a rebind (changed false) a "Default" skin leaves
	 * whatever it wears, which may be a skin the agent chose; after a change in the settings "Default" resets it.
	 */
	private static void syncLook(boolean changed) {
		if (!Agent.isDefault() || uuid == null) {
			return;
		}
		lookVersion = mc2p.hub.Settings.version();
		mc2p.hub.Settings.Skin s = mc2p.hub.Settings.skin();
		send("data merge entity " + uuid + " {CustomName:" + Agent.customNameSnbt() + "}");
		if (changed || s.kind() != mc2p.hub.Settings.Kind.DEFAULT) {
			// Replaced, not merged: merging an empty profile into {name:"Notch"} would keep the name.
			send("data modify entity " + uuid + " profile set value " + mc2p.hub.Settings.profileSnbt(s));
		}
	}

	// ---- which mannequin belongs to which world, so a restart rebinds it ----

	/** Dev only (/dev/world): stands in for the world's key, to test a server whose address changed. */
	static @Nullable String devKey;

	static String worldKey() {
		Minecraft mc = Minecraft.getInstance();
		if (devKey != null) {
			return devKey;
		}
		if (mc.getSingleplayerServer() != null) {
			return "sp:" + mc.getSingleplayerServer().getWorldData().getLevelName();
		}
		return mc.getCurrentServer() != null ? mc2p.hub.Hub.serverKey(mc.getCurrentServer()) : null;
	}

	/** Dev only: forget which mannequin is bound, as closing the game does. The body, its items and the files stay. */
	static void devForget() {
		letGo();
		Remember.restart();
	}

	/** Lets go of the mannequin without touching it: it's in another world. */
	static void letGo() {
		uuid = null;
		cached = null;
		Body.newBody(null);
		Motor.reset(0f, 0f);
	}

	public static void despawn() {
		despawn(true);
	}

	private static void despawn(boolean announce) {
		Hands.closeShown();
		if (uuid != null) {
			ClaudeCommands.disarm();
			if (announce) {
				Chat.announce(false);
			}
			send("kill " + uuid);
			send("data remove storage " + Inventory.storage() + " items");
		}
		uuid = null;
		Remember.save(null);
		cached = null;
		Motor.reset(0f, 0f);
	}

	/** Sends a command as the player, without the leading slash. Unsigned, so only for commands with no chat-signed arguments. */
	public static void send(String command) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() == null) {
			return;
		}
		if (devLag > 0 || !DELAYED.isEmpty()) {
			DELAYED.add(java.util.Map.entry(devLag + (devJitter > 0 ? (int) (Math.random() * (devJitter + 1)) : 0) + sendClock, command));
			return;
		}
		sendNow(mc, command);
	}

	private static void sendNow(Minecraft mc, String command) {
		expect(command, false);
		mc.getConnection().send(new ServerboundChatCommandPacket(command));
		noteEffects(command);
	}

	/**
	 * Dev only (/dev/lag): holds each command back this many ticks, plus up to devJitter more at random, in order, so
	 * singleplayer shows what a server over the internet does: two ticks' commands arriving in one tick, none in the next.
	 */
	static int devLag, devJitter;
	private static final java.util.ArrayDeque<java.util.Map.Entry<Integer, String>> DELAYED = new java.util.ArrayDeque<>();
	private static int sendClock;

	/** Start of a client tick: sends the held-back commands whose time has come. The first one still waiting holds the rest. */
	static void tickDelayed() {
		sendClock++;
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() == null) {
			DELAYED.clear();
			return;
		}
		while (!DELAYED.isEmpty() && DELAYED.peek().getKey() <= sendClock) {
			sendNow(mc, DELAYED.poll().getValue());
		}
	}

	/** An /effect command for the mannequin: its effects are read again on the next tick (Stats and Sight go by them). */
	private static void noteEffects(String command) {
		if (command.startsWith("effect ") && entity() != null && command.contains(entity().getUUID().toString())) {
			Travel.effectsChanged = true;
		}
	}

	/** Sends a command whose replies show in chat as if you had typed it (the dev endpoints). */
	static void sendAsUser(String command) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() != null) {
			expect(command, true);
			mc.getConnection().send(new ServerboundChatCommandPacket(command));
			noteEffects(command);
		}
	}

	/**
	 * Waits for this command's reply in the hub's queue, shared by every agent and the commands the local player types: a dev
	 * command's reply shows as if typed, the mod's own are hidden (mc2p.hub.Hub.allowGameMessage).
	 */
	private static void expect(String command, boolean dev) {
		mc2p.hub.Hub.expect(replyPrefix(command), Agent.id, dev);
	}

	static String replyPrefix(String command) {
		return mc2p.hub.Hub.replyPrefix(command);
	}

	static String fmt(double v) {
		return String.format(java.util.Locale.ROOT, "%.4f", v);
	}
}
