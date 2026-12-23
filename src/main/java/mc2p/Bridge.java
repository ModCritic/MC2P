package mc2p;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;

/**
 * Plain JSON over HTTP on 127.0.0.1 only. The MCP server (mcp/server.mjs) talks to this.
 *
 * Every request needs "Authorization: Bearer <token>". The token is random per game launch and
 * written to ~/.mc2p/bridge.json, which only this user can read. Requests carrying an Origin
 * header are refused, so a web page in a browser can't drive the mannequin even though it can
 * reach localhost.
 */
public final class Bridge {
	private static final Gson GSON = new Gson();
	private static HttpServer server;
	private static String token;

	private Bridge() {}

	/** This agent's bridge.json; its other files (bound.json, placed/, inventory/, advancements/) sit beside it. */
	public static Path infoFile() {
		return Agent.dir.resolve("bridge.json");
	}

	/** When the last request came (a helper's name is free again once this is old and it has no mannequin). */
	static volatile long lastRequestMs;

	/** The port it listens on, once started. */
	static int port() {
		return server == null ? -1 : server.getAddress().getPort();
	}

	public static void start() {
		// The first agent on the fixed port, which serves every agent; the others also on a free one of their own, written
		// to their bridge.json.
		int port = Agent.isDefault() ? Integer.getInteger("mc2p.port", 47811) : 0;
		token = fixedToken();
		if (token == null) {
			byte[] raw = new byte[24];
			new SecureRandom().nextBytes(raw);
			token = HexFormat.of().formatHex(raw);
		}
		try {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 16);
		} catch (IOException e) {
			Mc2pClient.LOG.error("(MC)²P bridge could not bind 127.0.0.1:{}", port, e);
			return;
		}
		// The first agent's bridge serves every agent, and an act or a long poll holds its thread until done: threads as
		// needed there (they end after a minute idle), 8 for the rest.
		server.setExecutor(Agent.isDefault() ? Executors.newCachedThreadPool(r -> {
			Thread t = new Thread(r, "mc2p-bridge");
			t.setDaemon(true);
			return t;
		}) : Executors.newFixedThreadPool(8, r -> {
			Thread t = new Thread(r, "mc2p-bridge");
			t.setDaemon(true);
			return t;
		}));
		server.createContext("/", Bridge::handle);
		server.start();
		port = server.getAddress().getPort();
		writeInfo(port);
		Mc2pClient.LOG.info("(MC)²P bridge listening on 127.0.0.1:{}", port);
	}

	/**
	 * An optional token that stays the same across launches, read from ~/.mc2p/token. For when the
	 * MCP server can't read this machine's bridge.json. Shorter than 32 characters is ignored.
	 */
	private static String fixedToken() {
		Path file = mc2p.hub.Hub.base().resolve("token"); // one for every agent
		try {
			if (!Files.isRegularFile(file)) {
				return null;
			}
			String value = Files.readString(file, StandardCharsets.UTF_8).trim();
			if (value.length() < 32 || !value.matches("[A-Za-z0-9_-]+")) {
				Mc2pClient.LOG.warn("(MC)²P ignoring {}: use at least 32 letters, digits, _ or -", file);
				return null;
			}
			Mc2pClient.LOG.info("(MC)²P using the fixed token from {}", file);
			return value;
		} catch (IOException e) {
			Mc2pClient.LOG.warn("(MC)²P could not read {}", file, e);
			return null;
		}
	}

	/** HttpServer's dispatcher thread is not a daemon, so without this the game hangs on exit. */
	public static void stop() {
		if (server != null) {
			server.stop(0);
			server = null;
		}
		try {
			Files.deleteIfExists(infoFile());
		} catch (IOException ignored) {
			// a stale file only makes the MCP server report "can't reach the mod"
		}
	}

	private static void writeInfo(int port) {
		try {
			Path file = infoFile();
			Files.createDirectories(file.getParent());
			JsonObject info = new JsonObject();
			info.addProperty("port", port);
			info.addProperty("token", token);
			info.addProperty("pid", ProcessHandle.current().pid());
			Path tmp = file.resolveSibling("bridge.json.tmp");
			Files.writeString(tmp, GSON.toJson(info));
			try {
				Files.setPosixFilePermissions(tmp, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
			} catch (UnsupportedOperationException ignored) {
				// Windows: the file sits in the user's own profile folder
			}
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			Mc2pClient.LOG.error("(MC)²P could not write {}", infoFile(), e);
		}
	}

	private static void handle(HttpExchange ex) throws IOException {
		serve(ex, false);
	}

	/**
	 * One request. checked: it came through the first agent's bridge, which already checked it and hands requests for
	 * other agents over in the same game (AgentHooks.serve), so every agent is reachable on that one port.
	 */
	static void serve(HttpExchange ex, boolean checked) throws IOException {
		try {
			if (checked) {
				// the first agent's bridge checked the origin, token and agent
			} else if (ex.getRequestHeaders().containsKey("Origin")) {
				reply(ex, 403, error("browser requests are not allowed"));
				return;
			}
			String auth = ex.getRequestHeaders().getFirst("Authorization");
			if (!checked && (auth == null || !auth.equals("Bearer " + token))) {
				reply(ex, 401, error("bad or missing token"));
				return;
			}
			// The MCP server names the agent it means. The first agent's bridge serves them all: a request for another
			// agent goes to that agent's own code in the same game, with no second connection, so one port reaches every
			// agent. Another agent's own bridge refuses a request for someone else (a stale bridge.json after a crash can
			// point at a port another agent has since taken).
			String want = ex.getRequestHeaders().getFirst("X-Mc2p-Agent");
			if (!checked && want != null && !want.equals(Agent.name)) {
				var other = Agent.isDefault() ? mc2p.hub.Hub.find(want) : null;
				if (other != null) {
					other.serve(ex);
				} else if (Agent.isDefault()) {
					reply(ex, 404, error("no agent " + want + " in this game yet: start it with /agents"));
				} else {
					reply(ex, 409, error("this is agent " + Agent.name + "'s bridge, not " + want + "'s"));
				}
				return;
			}
			lastRequestMs = System.currentTimeMillis();
			String where = ex.getRequestURI().getPath();
			if (Agent.isHelper() && !mc2p.hub.Hub.helpersAllowed() && !where.equals("/status") && !where.equals("/events")
				&& !where.equals("/despawn") && !where.startsWith("/dev/")) {
				reply(ex, 403, error(mc2p.hub.Hub.helpersRefusal() + ": you're a subagent, so stop and give " + Agent.leadName() + " a short report"));
				return;
			}
			JsonObject body = new JsonObject();
			if ("POST".equals(ex.getRequestMethod())) {
				String text = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (!text.isBlank()) {
					body = JsonParser.parseString(text).getAsJsonObject();
				}
			}
			final JsonObject req = body;
			JsonObject out = switch (ex.getRequestURI().getPath()) {
				case "/status" -> onGameThread(Bridge::status);
				case "/spawn" -> {
					String skin = body.has("skin") ? body.get("skin").getAsString() : null;
					// Where the summon put it (the local player's feet): Spawn then moves the lead to the world spawn or its bed or anchor.
					net.minecraft.world.phys.Vec3 at = onGameThread(() -> Minecraft.getInstance().player != null ? Minecraft.getInstance().player.position() : null);
					String msg = onGameThread(() -> Avatar.spawn(skin));
					JsonObject o = waitForAvatar();
					if (at != null && msg != null && (msg.contains(" at the world spawn") || msg.contains(" at your "))) {
						o = waitForMove(at); // without this wait the result shows the summon spot, before the teleport lands (fixed 2026-12-11)
					}
					o.addProperty("message", msg);
					yield o;
				}
				case "/bind" -> {
					UUID id = UUID.fromString(body.get("uuid").getAsString());
					onGameThread(() -> {
						Avatar.bind(id);
						return null;
					});
					yield onGameThread(Bridge::status);
				}
				case "/despawn" -> {
					onGameThread(() -> {
						Avatar.despawn();
						return null;
					});
					yield onGameThread(Bridge::status);
				}
				case "/watch" -> {
					boolean on = body.has("on") && body.get("on").getAsBoolean();
					onGameThread(() -> {
						Eyes.watching = on;
						if (on) {
							mc2p.hub.Hub.claimWatch(Agent.id);
						}
						Minecraft mc = Minecraft.getInstance();
						if (!on && mc.player != null) {
							mc.setCameraEntity(mc.player);
						}
						return null;
					});
					yield onGameThread(Bridge::status);
				}
				case "/agents" -> {
					// Several Claude sessions at once: {"name": "..."} starts that agent (or finds it), each with its own
					// mannequin and bridge. Lists them all.
					String claimed = null;
					try {
						if (body.has("claim")) {
							// A subagent's MCP server: {"claim": "subagent_opus"} gets the next free subagent_opus_<n>.
							String prefix = body.get("claim").getAsString();
							claimed = onGameThread(() -> mc2p.hub.Hub.claim(prefix));
						} else if (body.has("name")) {
							String name = body.get("name").getAsString();
							if (!mc2p.hub.Hub.validName(name)) {
								yield error("an agent's name is 1-20 lowercase letters, digits or _, starting with a letter");
							}
							boolean fresh = body.has("fresh") && body.get("fresh").getAsBoolean();
							onGameThread(() -> {
								var a = mc2p.hub.Hub.create(name);
								if (fresh) {
									a.newClaim(); // a new instance of this helper slot: it hasn't died yet
								}
								return a;
							});
						}
					} catch (Exception e) {
						Throwable c = e.getCause() != null ? e.getCause() : e;
						yield error(c.getMessage());
					}
					com.google.gson.JsonArray list = new com.google.gson.JsonArray();
					for (var a : mc2p.hub.Hub.agents()) {
						JsonObject o = new JsonObject();
						o.addProperty("name", a.name());
						o.addProperty("port", a.port());
						o.addProperty("bridge", (a.id() == 0 ? mc2p.hub.Hub.base() : mc2p.hub.Hub.base().resolve("agents").resolve(a.name()))
							.resolve("bridge.json").toString());
						list.add(o);
					}
					JsonObject o = new JsonObject();
					o.add("agents", list);
					if (claimed != null) {
						o.addProperty("claimed", claimed);
					}
					yield o;
				}
				case "/act" -> act(body);
				case "/look" -> look(body);
				case "/inspect" -> inspect(body);
				case "/target" -> onGameThread(WikiTarget::target); // mc2p_wiki "look"
				case "/gamelog" -> { // {on?: bool, since?: n}: the mod's game-only diagnostic lines (GameLog), off until turned on
					if (body.has("on")) {
						GameLog.on = body.get("on").getAsBoolean();
					}
					yield GameLog.read(body.has("since") ? body.get("since").getAsLong() : 0);
				}
				case "/events" -> events(body);
				case "/dev/command", "/dev/lag", "/dev/world", "/dev/items", "/dev/block", "/dev/food", "/dev/mobs", "/dev/player", "/dev/type", "/dev/receive", "/dev/game", "/dev/effects", "/dev/entities", "/dev/blockdata", "/dev/mobsetting", "/dev/focus", "/dev/mobcheck", "/dev/unpause", "/dev/kills", "/dev/record", "/dev/adv", "/dev/where", "/dev/parts", "/dev/waiters", "/dev/findfloor", "/dev/dragonfight", "/dev/raid", "/dev/bossbars", "/dev/sneak", "/dev/attack", "/dev/use", "/dev/close", "/dev/combat", "/dev/flip", "/dev/settings", "/dev/screen", "/dev/probe", "/dev/sections" -> Dev.handle(ex.getRequestURI().getPath(), body);
				case "/command" -> {
					List<String> cmds = new java.util.ArrayList<>();
					if (body.has("commands")) {
						body.getAsJsonArray("commands").forEach(e -> cmds.add(e.getAsString()));
					} else if (body.has("command")) {
						cmds.add(body.get("command").getAsString());
					}
					String result = cmds.isEmpty() ? "no commands given" : ClaudeCommands.run(cmds);
					JsonObject o = onGameThread(Bridge::status);
					o.addProperty("done", result);
					yield o;
				}
				case "/commandblock" -> {
					String note = onGameThread(() -> ClaudeCommands.placeCommandBlock(req.get("command").getAsString(),
						req.has("kind") ? req.get("kind").getAsString() : "impulse",
						req.has("conditional") && req.get("conditional").getAsBoolean(),
						req.has("alwaysActive") && req.get("alwaysActive").getAsBoolean()));
					JsonObject o = onGameThread(Bridge::status);
					o.addProperty("done", note);
					yield o;
				}
				case "/built" -> {
					String grid = onGameThread(() -> Avatar.entity() == null ? Body.outOfRange() : Memory.built(Avatar.entity()));
					JsonObject o = onGameThread(Bridge::status);
					o.addProperty("built", grid);
					yield o;
				}
				case "/say" -> {
					String text = body.has("text") ? body.get("text").getAsString() : "";
					String to = body.has("to") ? body.get("to").getAsString() : null;
					String note = onGameThread(() -> Chat.say(text, to));
					JsonObject o = onGameThread(Bridge::status);
					o.addProperty("done", note);
					yield o;
				}
				case "/inventory" -> inventory(body);
				case "/advancements" -> {
					String tab = body.has("tab") ? body.get("tab").getAsString() : null;
					yield onGameThread(() -> Advancements.describe(tab));
				}
				case "/craft" -> {
					String done = onGameThread(() -> {
						try {
							return Crafting.craft(req.get("item").getAsString(), req.has("count") ? req.get("count").getAsInt() : 1);
						} catch (Exception e) {
							return "crafting failed: " + e;
						}
					});
					// The inventory after the craft (read before it, 60 crafted planks would still show as logs; fixed 2026-12-12).
					JsonObject o = onGameThread(Inventory::describe);
					o.addProperty("done", done);
					yield o;
				}
				case "/watcher" -> {
					Watcher.enabled = body.has("on") && body.get("on").getAsBoolean();
					yield onGameThread(Bridge::status);
				}
				default -> error("unknown endpoint " + ex.getRequestURI().getPath());
			};
			if (body.has("since") && !out.has("error") && !out.has("events")) {
				attachEvents(out, Events.since(body.get("since").getAsLong()), !out.has("image"));
			}
			reply(ex, out.has("error") ? 400 : 200, out);
		} catch (Exception e) {
			Mc2pClient.LOG.warn("(MC)²P bridge request failed", e);
			reply(ex, 500, error(plain(e)));
		}
	}

	private static JsonObject act(JsonObject body) throws Exception {
		String chain = body.get("chain").getAsString();
		int timeout = body.has("timeoutSec") ? body.get("timeoutSec").getAsInt() : 60;
		String unsim = onGameThread(Body::unsimulated);
		if (unsim != null) {
			return error(unsim);
		}
		CompletableFuture<Actions.Result> run;
		try {
			float floor = body.has("stopBelow") ? body.get("stopBelow").getAsFloat() : 0f;
			run = onGameThread(() -> Actions.start(chain, floor));
		} catch (java.util.concurrent.ExecutionException e) {
			return error(e.getCause() != null ? e.getCause().getMessage() : e.toString());
		}
		Actions.Result result;
		try {
			result = run.get(timeout, TimeUnit.SECONDS);
		} catch (java.util.concurrent.TimeoutException e) {
			onGameThread(() -> {
				Actions.cancel("timed out");
				return null;
			});
			// cancel() completes the chain with the steps that ran, the cut-off one included; keep that log.
			result = run.isDone() ? run.join() : new Actions.Result(false, "", "timed out after " + timeout + "s");
			result = new Actions.Result(false, result.log(), "timed out after " + timeout + "s");
		}
		JsonObject out = onGameThread(Bridge::status);
		out.addProperty("completed", result.ok());
		out.addProperty("log", result.log());
		if (result.error() != null) {
			out.addProperty("interrupted", result.error());
		}
		if (body.has("look") && body.get("look").getAsBoolean()) {
			Thread.sleep(150); // let interpolation catch up so the picture matches the reported pose
			addShot(out, body);
		}
		return out;
	}

	private static JsonObject look(JsonObject body) throws Exception {
		JsonObject out = onGameThread(Bridge::status);
		body.addProperty("full", true); // asked for on purpose: the full view even during a fight
		addShot(out, body);
		return out;
	}

	/** The last look Claude got, kept so mc2p_inspect can answer about a pixel of that exact picture. */
	private static volatile Capture lastLook;
	private static volatile int lastPicW, lastPicH;

	private static void addShot(JsonObject out, JsonObject body) throws Exception {
		int width = body.has("width") ? body.get("width").getAsInt() : 1280;
		boolean jpeg = !body.has("format") || !body.get("format").getAsString().equalsIgnoreCase("png");
		long started = System.nanoTime();
		boolean zoomed = Uses.zoomed();
		CompletableFuture<Capture> f = onGameThread(Eyes::request);
		Capture c = f.get(10, TimeUnit.SECONDS);
		if (zoomed) {
			Uses.zoomLookTaken();
		}
		long captured = System.nanoTime();
		String text = onGameThread(() -> {
			ClientLevel lv = Minecraft.getInstance().level;
			Memory.seen(c, lv); // a remembered block the picture shows, or shows gone, updates the memory
			Mannequin mq = Avatar.entity();
			boolean fight = Focus.active() && !(body.has("full") && body.get("full").getAsBoolean());
			return Vision.describe(c, lv, 320, 180, fight) + (mq != null && !fight ? Memory.countLine(mq) : "");
		});
		long described = System.nanoTime();
		Eyes.Shot shot = Eyes.encode(c.argb, c.width, c.height, Math.max(160, Math.min(width, 2560)), jpeg);
		if (!zoomed) {
			Watcher.rebase(c); // a spyglass frame isn't what the next change check should compare against
		}
		lastLook = c;
		lastPicW = shot.width();
		lastPicH = shot.height();
		out.addProperty("vision", (zoomed ? "Through the spyglass (10x zoom):\n" : "") + text);
		if (GameLog.on) {
			String[] lines = text.split("\n", 3);
			GameLog.add("look: " + lines[0] + (lines.length > 1 ? " | " + lines[1] : ""));
		}
		out.addProperty("timing", String.format(java.util.Locale.ROOT, "capture %d ms, blocks %d ms (render %dx%d)",
			(captured - started) / 1_000_000, (described - captured) / 1_000_000, c.width, c.height));
		if (body.has("debug") && body.get("debug").getAsBoolean()) {
			out.addProperty("centerCheck", onGameThread(() -> Vision.centerCheck(c, Minecraft.getInstance().level)));
		}
		JsonObject img = new JsonObject();
		img.addProperty("mime", shot.mime());
		img.addProperty("width", shot.width());
		img.addProperty("height", shot.height());
		img.addProperty("base64", Base64.getEncoder().encodeToString(shot.bytes()));
		out.add("image", img);
	}

	private static JsonObject inspect(JsonObject body) throws Exception {
		Capture c = lastLook;
		if (c == null) {
			return error("no picture to inspect yet; call mc2p_look first");
		}
		double x = body.get("x").getAsDouble(), y = body.get("y").getAsDouble();
		JsonObject out = new JsonObject();
		out.addProperty("inspect", onGameThread(() -> Vision.inspect(c, Minecraft.getInstance().level, x, y, lastPicW, lastPicH)));
		out.addProperty("pictureAgeSeconds", (System.currentTimeMillis() - c.timeMs) / 1000);
		return out;
	}

	/** List, or rearrange: {action: list|select|move|drop|swap|resync, slot, from, to, count}. Slots count from 1. */
	private static JsonObject inventory(JsonObject body) throws Exception {
		String action = body.has("action") ? body.get("action").getAsString() : "list";
		if (action.equals("put") || action.equals("take") || action.equals("container")) {
			// These ask the server before and after (Inventory.serverSlot), and its replies arrive on the game thread: wait here.
			CompletableFuture<String> pending = onGameThread(() -> Avatar.entity() == null ? CompletableFuture.completedFuture("no mannequin loaded")
				: switch (action) {
					case "take" -> Inventory.take(body.get("slot").getAsInt() - 1);
					case "put" -> Inventory.put(body.get("slot").getAsInt() - 1, body.has("to") ? body.get("to").getAsInt() - 1 : -1);
					default -> Hands.refreshContainer().thenApply(d -> "open container (read from the server): " + d);
				});
			String note;
			try {
				note = pending.get(12, TimeUnit.SECONDS);
			} catch (java.util.concurrent.TimeoutException e) {
				note = "no answer from the server about the container in 12 s; check it with container before trusting it";
			} catch (Exception e) {
				note = "the container move failed: " + plain(e);
			}
			final String done = note;
			return onGameThread(() -> {
				JsonObject out = Inventory.describe();
				out.addProperty("done", done);
				return out;
			});
		}
		return onGameThread(() -> {
			JsonObject out;
			if (Avatar.entity() == null) {
				out = new JsonObject();
				out.addProperty("error", "no mannequin loaded");
				return out;
			}
			String note = switch (action) {
				case "select" -> {
					Inventory.select(body.get("slot").getAsInt() - 1);
					yield "selected hotbar " + body.get("slot").getAsInt();
				}
				case "move" -> {
					int from = body.get("from").getAsInt() - 1, to = body.get("to").getAsInt() - 1;
					String locked = Inventory.bound(from) != null ? Inventory.bound(from) : Inventory.bound(to);
					if (locked != null) {
						yield locked;
					}
					Inventory.move(from, to);
					Inventory.refreshEquipment();
					yield "moved";
				}
				case "drop" -> Inventory.drop(body.has("count") ? body.get("count").getAsInt() : 1);
				case "swap" -> {
					Inventory.swapHands();
					yield "swapped hands";
				}
				case "enchant" -> Xp.enchant(body.get("slot").getAsInt());
				case "trade" -> Trading.trade(body.get("slot").getAsInt());
				case "smith" -> {
					try {
						yield Crafting.smith(body.get("slot").getAsInt() - 1, body.has("template") ? body.get("template").getAsString() : null,
							body.has("addition") ? body.get("addition").getAsString() : null);
					} catch (Exception e) {
						yield "smithing failed: " + e.getMessage();
					}
				}
				case "resync" -> {
					Inventory.resync();
					yield "re-reading the stored inventory";
				}
				default -> null;
			};
			out = Inventory.describe();
			if (note != null) {
				out.addProperty("done", note);
			}
			return out;
		});
	}

	/** An error as words, not as a Java exception chain ("ExecutionException: IllegalStateException: ..."). */
	static String plain(Throwable e) {
		while ((e instanceof java.util.concurrent.ExecutionException || e instanceof java.util.concurrent.CompletionException) && e.getCause() != null) {
			e = e.getCause();
		}
		return e.getMessage() != null && (e instanceof IllegalStateException || e instanceof IllegalArgumentException) ? e.getMessage() : e.toString();
	}

	/** Long poll: returns as soon as anything newer than {@code since} happens, or after {@code wait} seconds. */
	private static JsonObject events(JsonObject body) throws Exception {
		long since = body.has("since") ? body.get("since").getAsLong() : Events.latest();
		if (since > Events.latest()) {
			since = 0; // the asker is ahead of us: the game restarted and counts from 0 again, so all of ours are new to it
		}
		int wait = body.has("wait") ? Math.max(0, Math.min(body.get("wait").getAsInt(), 60)) : 0;
		JsonObject out = onGameThread(Bridge::status);
		boolean urgentOnly = body.has("urgentOnly") && body.get("urgentOnly").getAsBoolean();
		attachEvents(out, urgentOnly ? Events.awaitUrgent(since, wait * 1000L) : Events.await(since, wait * 1000L), true);
		return out;
	}

	/** Adds event lines, the cursor, and (when asked) the newest event picture. */
	private static void attachEvents(JsonObject out, java.util.List<Events.Event> list, boolean withImage) {
		com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
		Events.Event newestImage = null;
		long now = System.currentTimeMillis();
		com.google.gson.JsonArray instructions = new com.google.gson.JsonArray();
		com.google.gson.JsonArray seqs = new com.google.gson.JsonArray(); // one per line in "events", so the MCP server can skip what it already delivered
		com.google.gson.JsonArray urgent = new com.google.gson.JsonArray(); // which of them woke Claude (push mode)
		for (Events.Event e : list) {
			if (e.kind().equals("instruction")) {
				// Only Chat.onTyped makes these, from a line typed on this client; see Chat.
				JsonObject in = new JsonObject();
				in.addProperty("text", e.text());
				in.addProperty("secondsAgo", (now - e.timeMs()) / 1000);
				in.addProperty("seq", e.seq());
				if (e.note() != null) {
					in.addProperty("note", e.note());
				}
				instructions.add(in);
				continue;
			}
			arr.add(String.format(java.util.Locale.ROOT, "%ds ago: %s", (now - e.timeMs()) / 1000, e.text()));
			seqs.add(e.seq());
			urgent.add(e.urgent());
			if (e.png() != null) {
				newestImage = e;
			}
		}
		out.add("events", arr);
		out.add("seqs", seqs);
		out.add("urgent", urgent);
		if (!instructions.isEmpty()) {
			out.add("instructions", instructions);
		}
		out.addProperty("cursor", list.isEmpty() ? Events.latest() : list.getLast().seq());
		if (withImage && newestImage != null) {
			JsonObject img = new JsonObject();
			img.addProperty("mime", "image/png");
			img.addProperty("width", Watcher.W);
			img.addProperty("height", Watcher.H);
			img.addProperty("base64", Base64.getEncoder().encodeToString(newestImage.png()));
			img.addProperty("seq", newestImage.seq());
			out.add("image", img);
		}
	}

	/** After a spawn that teleports: waits up to 3 s for the client to see the mannequin more than 2 blocks from where it was summoned. */
	private static JsonObject waitForMove(net.minecraft.world.phys.Vec3 summonedAt) throws Exception {
		for (int i = 0; i < 60; i++) {
			Boolean moved = onGameThread(() -> Avatar.entity() != null && Avatar.entity().position().distanceTo(summonedAt) > 2.0);
			if (moved) {
				break;
			}
			Thread.sleep(50);
		}
		return onGameThread(Bridge::status);
	}

	private static JsonObject waitForAvatar() throws Exception {
		for (int i = 0; i < 40; i++) {
			JsonObject s = onGameThread(Bridge::status);
			if (s.has("mannequin")) {
				return s;
			}
			Thread.sleep(50);
		}
		JsonObject s = onGameThread(Bridge::status);
		s.addProperty("warning", "summon sent but the mannequin never showed up client-side; is the player OP?");
		return s;
	}

	/** Game thread only. */
	static JsonObject status() {
		Minecraft mc = Minecraft.getInstance();
		JsonObject o = new JsonObject();
		o.addProperty("inWorld", mc.level != null && mc.player != null);
		o.addProperty("name", Agent.displayName()); // the lead's comes from the settings (mc2p.hub.Settings)
		try {
			// Since 26.4 the game tries Vulkan before OpenGL (Video Settings > Graphics API); the captures were written for OpenGL.
			o.addProperty("graphics", com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo().backendName());
		} catch (RuntimeException ignored) {
			// no device yet
		}
		if (mc.isPaused()) {
			// Singleplayer freezes the world while paused (e.g. pauseOnLostFocus when the window loses focus):
			// commands still run but nothing moves until it's unpaused.
			o.addProperty("paused", true);
		}
		if (mc.player != null) {
			o.addProperty("user", mc.player.getName().getString()); // the local player's name, for mc2p_say's "to"
			if (mc.gameMode != null) {
				// The local player's game mode: creative allows flight, mc2p_command and subagent helpers.
				o.addProperty("userGameMode", mc.gameMode.getPlayerMode().getName());
			}
			o.addProperty("playerIsOp", mc.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER));
			o.addProperty("singleplayer", mc.hasSingleplayerServer());
			o.addProperty("yourUser", whereUser(mc));
		}
		o.addProperty("watching", Eyes.watching);
		o.addProperty("agent", Agent.name);
		o.addProperty("watcher", Watcher.enabled);
		UUID id = Avatar.uuid();
		if (id != null) {
			o.addProperty("uuid", id.toString());
		} else {
			o.addProperty("mannequinBound", Remember.unbound(mc));
		}
		Mannequin m = Avatar.entity();
		if (m != null) {
			JsonObject a = new JsonObject();
			Vec3 p = Motor.serverPos(m);
			a.addProperty("x", round(p.x));
			a.addProperty("y", round(p.y));
			a.addProperty("z", round(p.z));
			a.addProperty("yaw", round(wrap(Motor.yaw())));
			a.addProperty("pitch", round(Motor.pitch()));
			a.addProperty("facing", facing(Motor.yaw()));
			a.addProperty("onGround", m.onGround());
			if (Motor.sneakLocked) {
				a.addProperty("sneaking", "on until [sneakOff]");
			}
			a.addProperty("inWater", m.isInWater());
			a.addProperty("health", round(m.getHealth()));
			a.addProperty("holding", Inventory.held().isEmpty() ? "nothing" : Inventory.held().getCount() + " " + Inventory.name(Inventory.held()));
			a.addProperty("food", Hunger.describe());
			a.addProperty("experience", Xp.describe());
			a.addProperty("latencyTicks", round(Motor.latencyTicks));
			if (mc.player != null) {
				a.addProperty("distanceToPlayer", round(m.distanceTo(mc.player)));
				a.addProperty("simulated", Body.simulated(mc, m));
				a.addProperty("simulationDistance", Body.simulationDistance(mc));
			}
			String armed = ClaudeCommands.armedList();
			if (!armed.isEmpty()) {
				a.addProperty("activeCommandBlocks", armed); // repeating or always active; despawning switches them off
			}
			o.add("mannequin", a);
			Body.remember(a);
		} else if (id != null) {
			JsonObject last = Body.lastKnown();
			o.addProperty("mannequinNote", Body.outOfRange().replace("; nothing ran", "") + (last != null ? "; lastKnown is where it was" : ""));
			if (last != null) {
				last.remove("distanceToPlayer"); // as of then, beside a note that gives today's
				last.remove("simulated");
				o.add("lastKnown", last);
			}
		}
		return o;
	}

	/**
	 * Where the local player is: coordinates, and from the mannequin the distance, the way there and the yaw to face
	 * (2026-12-22: at any time, since the mannequin only plays near them anyway).
	 */
	static String whereUser(Minecraft mc) {
		Vec3 u = mc.player.position();
		String at = String.format(java.util.Locale.ROOT, "at %.0f %.0f %.0f", Math.floor(u.x), Math.floor(u.y), Math.floor(u.z));
		Mannequin m = Avatar.entity();
		if (m == null) {
			return at;
		}
		Vec3 d = u.subtract(Motor.serverPos(m));
		double flat = Math.hypot(d.x, d.z);
		String height = Math.abs(d.y) < 1 ? "" : String.format(java.util.Locale.ROOT, ", %.0f %s", Math.abs(d.y), d.y > 0 ? "up" : "down");
		if (flat < 1) {
			return at + ", right where you are" + height;
		}
		float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		return String.format(java.util.Locale.ROOT, "%s, %.0f blocks %s of you (yaw %.0f)%s", at, flat, facing(yaw).replaceFirst(" .*", ""), wrap(yaw), height);
	}

	static String facing(float yaw) {
		String[] names = {"south (+z)", "southwest", "west (-x)", "northwest", "north (-z)", "northeast", "east (+x)", "southeast"};
		int i = Math.floorMod(Math.round(wrap(yaw) / 45f), 8);
		return names[i];
	}

	private static float wrap(float yaw) {
		float y = yaw % 360f;
		if (y >= 180f) y -= 360f;
		if (y < -180f) y += 360f;
		return y;
	}

	private static double round(double v) {
		return Math.round(v * 100.0) / 100.0;
	}

	private static <T> T onGameThread(Supplier<T> task) throws Exception {
		return Minecraft.getInstance().submit(task).get(10, TimeUnit.SECONDS);
	}

	private static JsonObject error(String msg) {
		JsonObject o = new JsonObject();
		o.addProperty("error", msg);
		return o;
	}

	private static void reply(HttpExchange ex, int code, JsonObject body) throws IOException {
		byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		ex.sendResponseHeaders(code, bytes.length);
		try (OutputStream os = ex.getResponseBody()) {
			os.write(bytes);
		}
	}
}
