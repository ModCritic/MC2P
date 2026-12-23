package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Test-only endpoints, live only when the game runs with -Dmc2p.dev=true (the Gradle dev client sets
 * it; released jars never do). They run any command as the player and read the world directly, which
 * is fine for checking results and never available to Claude in play.
 */
final class Dev {
	private Dev() {}

	static JsonObject handle(String path, JsonObject body) throws Exception {
		JsonObject out = new JsonObject();
		if (!Boolean.getBoolean("mc2p.dev")) {
			out.addProperty("error", "dev endpoints are off (start the game with -Dmc2p.dev=true)");
			return out;
		}
		Minecraft mc = Minecraft.getInstance();
		if (path.equals("/dev/where")) {
			if (mc.level != null) {
				var spawn = mc.level.getRespawnData().pos(); // the world spawn, as this client knows it
				out.addProperty("worldSpawn", spawn.getX() + " " + spawn.getY() + " " + spawn.getZ());
			}
			// Where the mannequin is, from the integrated server: any dimension, loaded or not, without a command reply.
			var server = mc.getSingleplayerServer();
			UUID id = Avatar.uuid();
			if (server == null || id == null) {
				out.addProperty("error", "no integrated server or no mannequin");
				return out;
			}
			server.submit(() -> {
				for (var level : server.getAllLevels()) {
					Entity e = level.getEntity(id);
					if (e != null) {
						out.addProperty("dim", level.dimension().identifier().toString());
						out.addProperty("x", e.getX());
						out.addProperty("y", e.getY());
						out.addProperty("z", e.getZ());
						out.addProperty("alive", e.isAlive());
						out.addProperty("pose", e.getPose().getSerializedName()); // the server's
						if (Avatar.entity() != null) {
							out.addProperty("clientSpin", Avatar.entity().isAutoSpinAttack()); // Riptide's look, this client's copy
						}
						if (e.getVehicle() != null) {
							out.addProperty("vehicle", BuiltInRegistries.ENTITY_TYPE.getKey(e.getVehicle().getType()).getPath());
						}
					}
				}
			}).get(10, TimeUnit.SECONDS);
			return out;
		}
		if (path.equals("/dev/settings")) {
			// {name?, skin?: {kind, player?, builtIn?, slim?}, color?: "#RRGGBB" or ""}: sets what the settings screen sets;
			// {} just reads them.
			var s = mc2p.hub.Settings.skin();
			if (body.has("name") || body.has("skin") || body.has("color") || body.has("colorNameTag")) {
				String n = body.has("name") ? body.get("name").getAsString() : mc2p.hub.Settings.name();
				if (body.has("skin")) {
					var k = body.getAsJsonObject("skin");
					s = new mc2p.hub.Settings.Skin(
						mc2p.hub.Settings.Kind.valueOf(k.get("kind").getAsString().toUpperCase(java.util.Locale.ROOT)),
						k.has("player") ? k.get("player").getAsString() : "",
						k.has("builtIn") ? k.get("builtIn").getAsString() : "steve",
						k.has("slim") && k.get("slim").getAsBoolean());
				}
				try {
					mc2p.hub.Settings.set(n, s, body.has("color") ? body.get("color").getAsString() : mc2p.hub.Settings.customColor(),
						body.has("colorNameTag") ? body.get("colorNameTag").getAsBoolean() : mc2p.hub.Settings.colorNameTag());
				} catch (IllegalArgumentException e) {
					out.addProperty("error", e.getMessage());
					return out;
				}
			}
			out.addProperty("name", mc2p.hub.Settings.name());
			out.addProperty("profile", mc2p.hub.Settings.profileSnbt(mc2p.hub.Settings.skin()));
			out.addProperty("version", mc2p.hub.Settings.version());
			out.addProperty("color", mc2p.hub.Settings.customColor());
			out.addProperty("tagColor", mc2p.hub.Settings.tagColor());
			out.addProperty("colorNameTag", mc2p.hub.Settings.colorNameTag());
			return out;
		}
		if (path.equals("/dev/screen")) {
			// {"open": "config"}: opens the settings screen; {"close": true} closes whatever screen is open.
			mc.execute(() -> mc.gui.setScreen(body.has("open") ? new mc2p.hub.ConfigScreen(null) : null));
			return out;
		}
		if (path.equals("/dev/flip")) {
			Eyes.devFlipRows = body.has("on") && body.get("on").getAsBoolean();
			out.addProperty("flipRows", Eyes.devFlipRows);
			return out;
		}
		if (path.equals("/dev/sections")) {
			// The mannequin's eye section and its 26 neighbors as the renderer has them right now: compiled or not, dirty,
			// in the current occlusion graph, in the drawn list. For chasing captures that draw too little (2026-12-16).
			var lr = mc.levelRenderer;
			var va = lr.viewArea();
			var m = Avatar.entity();
			if (va == null || m == null) {
				out.addProperty("error", "no view area or mannequin");
				return out;
			}
			BlockPos eye = BlockPos.containing(m.getEyePosition());
			if (body.has("keepOrder")) {
				mc2p.hub.MeshAge.Dev.keepOrder = body.get("keepOrder").getAsBoolean();
			}
			out.addProperty("lateMeshes", mc2p.hub.MeshAge.LATE.get());
			out.addProperty("viewCenter", va.getCameraSectionPos().toString());
			out.addProperty("eyeSection", net.minecraft.core.SectionPos.of(eye).toString());
			Object tracker = null;
			Object nodeMap = null;
			java.lang.reflect.Method getNode = null;
			try {
				var tf = net.minecraft.client.renderer.extract.LevelExtractor.class.getDeclaredField("sectionUpdateTracker");
				tf.setAccessible(true);
				tracker = tf.get(mc.levelExtractor);
				var cg = net.minecraft.client.renderer.SectionOcclusionGraph.class.getDeclaredField("currentGraph");
				cg.setAccessible(true);
				Object state = ((java.util.concurrent.atomic.AtomicReference<?>) cg.get(lr.sectionOcclusionGraph())).get();
				var sm = state.getClass().getDeclaredMethod("storage");
				sm.setAccessible(true);
				Object storage = sm.invoke(state);
				var nm = storage.getClass().getDeclaredField("sectionToNodeMap");
				nm.setAccessible(true);
				nodeMap = nm.get(storage);
				for (var mm : nodeMap.getClass().getDeclaredMethods()) {
					if (mm.getName().equals("get")) {
						getNode = mm;
						getNode.setAccessible(true);
					}
				}
			} catch (ReflectiveOperationException e) {
				out.addProperty("reflectError", e.toString());
			}
			java.util.Set<Object> drawn = new java.util.HashSet<>();
			try {
				drawn.addAll(lr.visibleSections());
			} catch (RuntimeException e) {
				out.addProperty("drawnError", e.toString());
			}
			out.addProperty("drawnCount", drawn.size());
			JsonArray secs = new JsonArray();
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						var rs = va.getRenderSectionAt(eye.offset(dx * 16, dy * 16, dz * 16));
						JsonObject o = new JsonObject();
						o.addProperty("d", dx + " " + dy + " " + dz);
						if (rs == null) {
							o.addProperty("mesh", "no section");
							secs.add(o);
							continue;
						}
						var mesh = rs.getSectionMesh();
						o.addProperty("mesh", mesh == net.minecraft.client.renderer.chunk.CompiledSectionMesh.UNCOMPILED ? "uncompiled"
							: mesh == net.minecraft.client.renderer.chunk.CompiledSectionMesh.EMPTY ? "empty" : "compiled");
						o.addProperty("drawn", drawn.contains(rs));
						o.addProperty("waiting", ((mc2p.hub.MeshAge) rs).mc2p$waiting());
						try {
							if (getNode != null) {
								o.addProperty("inGraph", getNode.invoke(nodeMap, rs) != null);
							}
							if (tracker != null) {
								var gd = tracker.getClass().getDeclaredMethod("getDirtyState", long.class);
								gd.setAccessible(true);
								Object ds = gd.invoke(tracker, rs.getSectionNode());
								if (ds == null) {
									o.addProperty("dirty", "no state");
								} else {
									var isd = ds.getClass().getDeclaredMethod("isDirty");
									isd.setAccessible(true);
									o.addProperty("dirty", String.valueOf(isd.invoke(ds)));
								}
							}
						} catch (ReflectiveOperationException e) {
							o.addProperty("err", e.toString());
						}
						secs.add(o);
					}
				}
			}
			out.add("sections", secs);
			return out;
		}
		if (path.equals("/dev/probe")) {
			// {"type"}: every entity of that type as the integrated server has it (position, motion, onGround, in lava and
			// how deep, a strider's cold flag, movement speed) beside the client's copy, for chasing movement bugs.
			var server = mc.getSingleplayerServer();
			if (server == null) {
				out.addProperty("error", "no integrated server");
				return out;
			}
			String type = body.get("type").getAsString();
			JsonArray found = new JsonArray();
			server.submit(() -> {
				for (var level : server.getAllLevels()) {
					for (Entity e : level.getAllEntities()) {
						if (!net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath().equals(type)) {
							continue;
						}
						JsonObject o = new JsonObject();
						o.addProperty("gameTime", level.getGameTime());
						o.addProperty("x", e.getX());
						o.addProperty("y", e.getY());
						o.addProperty("z", e.getZ());
						var v = e.getDeltaMovement();
						o.addProperty("mx", v.x);
						o.addProperty("my", v.y);
						o.addProperty("mz", v.z);
						o.addProperty("onGround", e.onGround());
						o.addProperty("inLava", e.isInLava());
						o.addProperty("lavaHeight", e.getFluidHeight(net.minecraft.tags.FluidTags.LAVA));
						if (e instanceof net.minecraft.world.entity.monster.Strider s) {
							o.addProperty("suffocating", s.isSuffocating());
						}
						if (e instanceof net.minecraft.world.entity.LivingEntity le) {
							o.addProperty("speed", le.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED));
						}
						Entity c = mc.level == null ? null : mc.level.getEntity(e.getId());
						if (c != null) {
							o.addProperty("clientY", c.getY());
							o.addProperty("clientOnGround", c.onGround());
							if (c instanceof net.minecraft.world.entity.Mob cm) {
								o.addProperty("clientSaddled", cm.isSaddled());
							}
						}
						if (e instanceof net.minecraft.world.entity.Mob sm) {
							o.addProperty("saddled", sm.isSaddled());
						}
						found.add(o);
					}
				}
			}).get(10, TimeUnit.SECONDS);
			out.add("entities", found);
			out.addProperty("held", Inventory.held().toString());
			for (String f : new String[] {"steeredMob", "vehicle", "boosting"}) {
				try {
					var fld = Riding.class.getDeclaredField(f);
					fld.setAccessible(true);
					out.addProperty("riding." + f, String.valueOf(fld.get(null)));
				} catch (ReflectiveOperationException ex) {
					out.addProperty("riding." + f, ex.toString());
				}
			}
			return out;
		}
		if (path.equals("/dev/combat")) {
			// {"tag"}: every living entity with that tag, from the integrated server: health and the death message its
			// combat tracker would give now (mob deaths only reach the server's log), and any with tag mc2p_blast_owner.
			var server = mc.getSingleplayerServer();
			if (server == null) {
				out.addProperty("error", "no integrated server");
				return out;
			}
			String tag = body.get("tag").getAsString();
			JsonArray found = new JsonArray();
			int[] owners = {0};
			server.submit(() -> {
				for (var level : server.getAllLevels()) {
					for (Entity e : level.getAllEntities()) {
						if (e.entityTags().contains("mc2p_blast_owner")) {
							owners[0]++;
						}
						if (e instanceof net.minecraft.world.entity.LivingEntity le && e.entityTags().contains(tag)) {
							JsonObject o = new JsonObject();
							o.addProperty("health", le.getHealth());
							o.addProperty("deathMessage", le.getCombatTracker().getDeathMessage().getString());
							found.add(o);
						}
					}
				}
			}).get(10, TimeUnit.SECONDS);
			out.add("entities", found);
			out.addProperty("blastOwners", owners[0]);
			return out;
		}
		if (path.equals("/dev/dragonfight")) {
			// The End's dragon fight, from the integrated server: its saved state (dragon_killed, exit_portal_location...).
			// {"respawn": true} calls tryRespawn, standing in for the crystals a player places.
			var server = mc.getSingleplayerServer();
			if (server == null) {
				out.addProperty("error", "no integrated server");
				return out;
			}
			server.submit(() -> {
				var end = server.getLevel(net.minecraft.world.level.Level.END);
				var fight = end == null ? null : end.getDragonFight();
				if (fight == null) {
					out.addProperty("error", "no dragon fight");
					return;
				}
				if (body.has("respawn")) {
					fight.tryRespawn();
				}
				net.minecraft.world.level.dimension.end.EnderDragonFight.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, fight).result()
					.ifPresent(j -> out.add("fight", j));
			}).get(10, TimeUnit.SECONDS);
			return out;
		}
		if (path.equals("/dev/raid")) {
			// Starts a raid at x y z, standing in for a player's part (Bad Omen, then Raid Omen in a village): the dev player, briefly
			// in survival with Raid Omen I, as Raids.createOrExtendRaid wants a non-spectator player.
			var server = mc.getSingleplayerServer();
			if (server == null) {
				out.addProperty("error", "no integrated server");
				return out;
			}
			server.submit(() -> {
				var player = server.getPlayerList().getPlayers().get(0);
				var level = player.level();
				BlockPos at = new BlockPos(body.get("x").getAsInt(), body.get("y").getAsInt(), body.get("z").getAsInt());
				out.addProperty("village", level.isVillage(at));
				if (body.has("check")) {
					return; // only whether it counts as a village yet (villagers have claimed its beds or bell)
				}
				var before = player.gameMode.getGameModeForPlayer();
				player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
				int amp = body.has("omen") ? body.get("omen").getAsInt() - 1 : 0;
				player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.RAID_OMEN, 600, amp));
				var raid = level.getRaids().createOrExtendRaid(player, at);
				player.setGameMode(before);
				out.addProperty("raid", raid == null ? "none" : "omen " + raid.getRaidOmenLevel() + ", center " + raid.getCenter().toShortString());
			}).get(10, TimeUnit.SECONDS);
			return out;
		}
		if (path.equals("/dev/command") && body.has("reply")) {
			// {"command", "reply": "<translation key>"}: waits for that reply (e.g. /locate's) and returns its text.
			// The wait happens off the game thread, which is the one that receives the reply.
			UUID m0 = Avatar.uuid();
			String cmd = body.get("command").getAsString().replace("{m}", m0 != null ? m0.toString() : "@n[type=mannequin]");
			var reply = mc.submit(() -> {
				var w = Feedback.expect(body.get("reply").getAsString(), 30_000);
				Avatar.send(cmd); // as the mod's own: a reply to a command sent as you never reaches Feedback (Avatar.allowGameMessage)
				return w;
			}).get();
			try {
				out.addProperty("reply", reply.get(31, java.util.concurrent.TimeUnit.SECONDS).getString());
			} catch (Exception e) {
				out.addProperty("error", "no reply: " + e);
			}
			return out;
		}
		return mc.submit(() -> {
			switch (path) {
				case "/dev/command" -> {
					UUID m = Avatar.uuid();
					String cmd = body.get("command").getAsString().replace("{m}", m != null ? m.toString() : "@n[type=mannequin]");
					if (body.has("own")) {
						Avatar.send(cmd); // as the mod's own with nobody waiting for the answer: a stray reply, for tests
					} else {
						Avatar.sendAsUser(cmd); // its replies show in chat and the log, like a command you typed
					}
					out.addProperty("sent", cmd);
				}
				case "/dev/items" -> {
					Vec3 at = new Vec3(body.get("x").getAsDouble(), body.get("y").getAsDouble(), body.get("z").getAsDouble());
					double r = body.has("r") ? body.get("r").getAsDouble() : 2.0;
					JsonArray items = new JsonArray();
					for (Entity e : mc.level.entitiesForRendering()) {
						if (e instanceof ItemEntity it && e.position().distanceTo(at) <= r) {
							items.add(it.getItem().getCount() + " " + BuiltInRegistries.ITEM.getKey(it.getItem().getItem()).getPath()
								+ (it.getItem().getComponentsPatch().isEmpty() ? "" : " " + it.getItem().getComponentsPatch()));
						}
					}
					out.add("items", items);
				}
				case "/dev/findfloor" -> {
					// The nearest loaded block (by distance across) whose id contains one of the words, with two air blocks
					// above: a structure's floor to stand on in tests. Searched here, not block by block over the bridge.
					int cx = body.get("x").getAsInt(), cz = body.get("z").getAsInt(), r = body.has("r") ? body.get("r").getAsInt() : 40;
					int top = body.get("ytop").getAsInt(), bottom = body.get("ybottom").getAsInt();
					List<String> words = new ArrayList<>();
					body.getAsJsonArray("words").forEach(w -> words.add(w.getAsString()));
					BlockPos best = null;
					double bestD = Double.MAX_VALUE;
					for (int x = cx - r; x <= cx + r; x++) {
						for (int z = cz - r; z <= cz + r; z++) {
							double dd = (x - cx) * (x - cx) + (z - cz) * (z - cz);
							if (dd >= bestD) {
								continue;
							}
							for (int y = top; y > bottom; y--) {
								BlockPos p = new BlockPos(x, y, z);
								String id = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(p).getBlock()).getPath();
								if (words.stream().anyMatch(id::contains) && mc.level.getBlockState(p.above()).isAir() && mc.level.getBlockState(p.above(2)).isAir()) {
									best = p.above();
									bestD = dd;
									break;
								}
							}
						}
					}
					if (best != null) {
						out.addProperty("x", best.getX());
						out.addProperty("y", best.getY());
						out.addProperty("z", best.getZ());
					}
				}
				case "/dev/lag" -> {
					// ticks, jitter: hold the mod's commands back, as a server far away does (Avatar.tickDelayed). 0 turns it off.
					Avatar.devLag = body.has("ticks") ? body.get("ticks").getAsInt() : 0;
					Avatar.devJitter = body.has("jitter") ? body.get("jitter").getAsInt() : 0;
					out.addProperty("ticks", Avatar.devLag);
					out.addProperty("jitter", Avatar.devJitter);
				}
				case "/dev/world" -> {
					// key: stand in for the world's key (absent: the real one). forget: let go of the mannequin as a game
					// restart does, without touching it or the saved files.
					Avatar.devKey = body.has("key") ? body.get("key").getAsString() : null;
					if (body.has("forget")) {
						Avatar.devForget();
					}
					out.addProperty("key", Avatar.worldKey());
					out.addProperty("uuid", String.valueOf(Avatar.uuid()));
				}
				case "/dev/bossbars" -> {
					// The boss bars this client shows, by name (a raid's: "Raid", "Raid - Victory").
					JsonArray bars = new JsonArray();
					((mc2p.mixin.BossHealthOverlayAccessor) mc.gui.hud.getBossOverlay()).mc2p$events().values()
						.forEach(e -> bars.add(e.getName().getString()));
					out.add("bars", bars);
				}
				case "/dev/waiters" -> {
					JsonArray ws = new JsonArray();
					Feedback.describe().forEach(ws::add);
					out.add("waiters", ws);
					JsonArray q = new JsonArray();
					mc2p.hub.Hub.waiting().forEach(q::add); // every agent's commands and the local player's still waiting for replies
					out.add("replyQueue", q);
				}
				case "/dev/parts" -> {
					// Where each ender dragon's hitbox parts are on this client (they're not entities in the usual lists).
					JsonArray parts = new JsonArray();
					for (var part : mc.level.dragonParts()) {
						parts.add(String.format(java.util.Locale.ROOT, "%s %.2f %.2f %.2f", part.name, part.getX(), part.getY(), part.getZ()));
					}
					out.add("parts", parts);
				}
				case "/dev/block" -> {
					BlockPos pos = new BlockPos(body.get("x").getAsInt(), body.get("y").getAsInt(), body.get("z").getAsInt());
					out.addProperty("state", Vision.stateString(mc.level.getBlockState(pos)));
				}
				case "/dev/food" -> {
					// Sets the imitated food bar, so eating can be tested without sprinting for minutes.
					Hunger.food = body.get("food").getAsInt();
					Hunger.saturation = body.has("saturation") ? body.get("saturation").getAsFloat() : 0f;
					out.addProperty("food", Hunger.food);
				}
				case "/dev/mobs" -> {
					Vec3 at = new Vec3(body.get("x").getAsDouble(), body.get("y").getAsDouble(), body.get("z").getAsDouble());
					double r = body.has("r") ? body.get("r").getAsDouble() : 4.0;
					JsonArray mobs = new JsonArray();
					for (Entity e : mc.level.entitiesForRendering()) {
						if (e instanceof LivingEntity le && !(e instanceof Player) && e.position().distanceTo(at) <= r) {
							mobs.add(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath() + " " + le.getHealth() + "/" + le.getMaxHealth());
						}
					}
					out.add("mobs", mobs);
				}
				case "/dev/player" -> {
					// What the local player holds, for the pickup race.
					JsonArray items = new JsonArray();
					net.minecraft.world.entity.player.Inventory inv = mc.player.getInventory();
					for (int i = 0; i < inv.getContainerSize(); i++) {
						ItemStack st = inv.getItem(i);
						if (!st.isEmpty()) {
							items.add(i + ": " + st.getCount() + " " + BuiltInRegistries.ITEM.getKey(st.getItem()).getPath());
						}
					}
					out.add("items", items);
				}
				case "/dev/type" -> {
					// Sends chat through the game's own send method, so Fabric's send hook runs as if you typed it.
					// The chat box stops at 256 characters; a longer packet fails to encode and drops the connection
					// (which stops a singleplayer world; seen 2026-11-28), so this refuses it as the chat box would.
					String text = body.get("text").getAsString();
					if (text.length() > 256) {
						out.addProperty("error", "longer than the chat box's 256 characters: " + text.length());
					} else if (text.startsWith("/")) {
						mc.player.connection.sendCommand(text.substring(1)); // as the chat box sends a typed command; /mc2p ones stay on the client
						out.addProperty("typed", text);
					} else {
						mc.player.connection.sendChat(text);
						out.addProperty("typed", text);
					}
				}
				case "/dev/receive" -> {
					// Fakes another player's chat line (a second real player would need LAN). It goes through the
					// same handler as real received chat, which never marks a line as yours.
					UUID id = body.has("uuid") ? UUID.fromString(body.get("uuid").getAsString()) : UUID.randomUUID();
					Chat.received(id, body.get("from").getAsString(), body.get("text").getAsString(),
						body.has("whisper") && body.get("whisper").getAsBoolean(), false);
					out.addProperty("received", body.get("text").getAsString());
				}
				case "/dev/game" -> {
					Chat.onGameMessage(net.minecraft.network.chat.Component.literal(body.get("text").getAsString()), false);
					out.addProperty("received", body.get("text").getAsString());
				}
				case "/dev/effects" -> {
					// The mannequin's effects and health as the integrated server has them (clients aren't told another entity's effects).
					var server = mc.getSingleplayerServer();
					UUID id = Avatar.uuid();
					JsonArray effects = new JsonArray();
					float[] health = {-1};
					if (server != null && id != null) {
						var future = server.submit(() -> {
							LivingEntity le = null;
							for (var level : server.getAllLevels()) {
								if (level.getEntity(id) instanceof LivingEntity found) {
									le = found;
								}
							}
							if (le != null) {
								for (var i : le.getActiveEffects()) {
									effects.add(i.getEffect().unwrapKey().orElseThrow().identifier().getPath() + " " + (i.getAmplifier() + 1) + " " + i.getDuration() / 20 + "s");
								}
								health[0] = le.getHealth();
							}
						});
						try {
							future.get(5, TimeUnit.SECONDS);
						} catch (Exception ex) {
							out.addProperty("error", ex.toString());
						}
					}
					out.add("effects", effects);
					out.addProperty("health", health[0]);
				}
				case "/dev/entities" -> {
					Vec3 at = new Vec3(body.get("x").getAsDouble(), body.get("y").getAsDouble(), body.get("z").getAsDouble());
					double r = body.has("r") ? body.get("r").getAsDouble() : 6.0;
					JsonArray list = new JsonArray();
					for (Entity e : mc.level.entitiesForRendering()) {
						if (e.position().distanceTo(at) <= r && !(e instanceof Player)) {
							String extra = e instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow a
								? (((mc2p.mixin.AbstractArrowAccessor) a).mc2p$isInGround() ? " stuck" : " flying") : "";
							list.add(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath() + extra);
						}
					}
					out.add("entities", list);
				}
				case "/dev/blockdata" -> {
					// A block entity's saved data, from the integrated server (clients don't get command blocks' data).
					var server = mc.getSingleplayerServer();
					BlockPos pos = new BlockPos(body.get("x").getAsInt(), body.get("y").getAsInt(), body.get("z").getAsInt());
					String[] nbt = {"none"};
					if (server != null) {
						try {
							server.submit(() -> {
								var be = server.overworld().getBlockEntity(pos);
								if (be != null) {
									nbt[0] = be.saveWithoutMetadata(server.registryAccess()).toString();
								}
							}).get(5, TimeUnit.SECONDS);
						} catch (Exception ex) {
							nbt[0] = ex.toString();
						}
					}
					out.addProperty("nbt", nbt[0]);
				}
				case "/dev/mobcheck" -> out.add("mobs", Mobs.debug(mc));
				case "/dev/record" -> {
					// The local player's own play, recorded on pressure plates (Recorder): name plates, stop, list files.
					JsonObject r = Recorder.handle(body);
					r.entrySet().forEach(en -> out.add(en.getKey(), en.getValue()));
				}
				case "/dev/adv" -> {
					// Claude's advancement progress and the announcements heard in chat; {"reset": true} starts over.
					JsonObject r = Advancements.dev(body);
					r.entrySet().forEach(en -> out.add(en.getKey(), en.getValue()));
				}
				case "/dev/kills" -> {
					// Kills credited to the mannequin this game (Body.creditKills), oldest first, for test harnesses.
					com.google.gson.JsonArray a = new com.google.gson.JsonArray();
					Body.KILLS.forEach(a::add);
					out.add("kills", a);
					out.addProperty("lastDeath", Body.lastDeath);
					out.addProperty("lastDeathMs", Body.lastDeathMs);
				}
				case "/dev/use" -> {
					// The dev player right-clicks a block for real ({x,y,z,face?}), as the vanilla reference Claude's uses are
					// compared with; /dev/close shuts the screen it opened.
					BlockPos bp = new BlockPos(body.get("x").getAsInt(), body.get("y").getAsInt(), body.get("z").getAsInt());
					net.minecraft.core.Direction face = net.minecraft.core.Direction.byName(body.has("face") ? body.get("face").getAsString() : "up");
					var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(bp).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5), face, bp, false);
					out.addProperty("result", String.valueOf(mc.gameMode.useItemOn(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND, hit)));
				}
				case "/dev/close" -> {
					if (mc.player != null) {
						mc.player.closeContainer();
					}
				}
				case "/dev/attack" -> {
					// The dev player hits the mannequin through MultiPlayerGameMode.attack, so the creative guard in
					// Mc2pClient runs; with "raw" the attack packet alone, as a client without the mod sends it.
					// "heal": false turns off Body's creative heal-back, so a test can show the hit landing without it.
					if (body.has("heal")) {
						Body.healCreativeHits = body.get("heal").getAsBoolean();
					}
					var m = Avatar.entity();
					if (m != null && mc.player != null && mc.gameMode != null && mc.getConnection() != null && (!body.has("hit") || body.get("hit").getAsBoolean())) {
						if (body.has("raw") && body.get("raw").getAsBoolean()) {
							mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundAttackPacket(m.getId()));
						} else {
							mc.gameMode.attack(mc.player, m);
						}
					}
					out.addProperty("heal", Body.healCreativeHits);
				}
				case "/dev/sneak" -> {
					// Holds or lets go of the dev player's sneak key, for tests of what a crouched player shows others.
					mc.options.keyShift.setDown(body.has("on") && body.get("on").getAsBoolean());
					out.addProperty("crouching", mc.player != null && mc.player.isDiscrete());
				}
				case "/dev/unpause" -> {
					// Closes the Game Menu, as its "Back to Game" does, so a long test run survives a stray pause
					// (singleplayer freezes the world while it's open; commands still run).
					boolean was = mc.isPaused();
					if (mc.gui.screen() != null && mc.gui.isPausing()) {
						mc.gui.setScreen(null); // what PauseScreen's Back to Game does (PauseScreen.java:106)
					}
					out.addProperty("wasPaused", was);
				}
				case "/dev/focus" -> {
					// Fight focus range and switch, for comparing ranges (Focus).
					if (body.has("range")) {
						Focus.range = body.get("range").getAsDouble();
					}
					if (body.has("enabled")) {
						Focus.enabled = body.get("enabled").getAsBoolean();
					}
					out.addProperty("range", Focus.range);
					out.addProperty("enabled", Focus.enabled);
					out.addProperty("active", Focus.active());
				}
				case "/dev/mobsetting" -> {
					if (body.has("enabled")) {
						Mobs.enabled = body.get("enabled").getAsBoolean();
					}
					if (body.has("type")) {
						Mobs.damageType = body.get("type").getAsString();
					}
					out.addProperty("enabled", Mobs.enabled);
					out.addProperty("type", Mobs.damageType);
				}
				default -> out.addProperty("error", "unknown dev endpoint");
			}
			return out;
		}).get(10, TimeUnit.SECONDS);
	}
}
