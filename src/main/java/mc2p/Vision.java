package mc2p;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Turns a Capture into what Claude is told. Visible blocks come from the depth buffer: each pixel's
 * world point is nudged a hair further along its ray, and the block that lands in is the block that
 * pixel shows. Only blocks some pixel actually lands on count, so "unobscured" is exact.
 */
public final class Vision {
	public static final double RANGE = 100.0;
	public static final int NEAREST = 40;

	/** {@code dark}: standing where vanilla's raw brightness is 4 or less, e.g. outdoors at night or in an unlit cave. */
	public record Mob(int id, String type, @Nullable String name, Vec3 pos, double dist, AABB box, boolean dark) {}

	/** A pixel's block, which face of it the pixel is on (0-5), and its distance from the eye. */
	public record Hit(BlockPos pos, int face, double dist, Vec3 point) {}

	private Vision() {}

	// ---- per pixel ----

	public static @Nullable Hit hitAt(Capture c, int px, int py) {
		Vec3 p = c.pointAt(px, py);
		if (p == null) {
			return null;
		}
		Vec3 ray = p.subtract(c.camPos);
		double dist = ray.length();
		if (dist > RANGE || dist < 1e-4) {
			return null;
		}
		Vec3 inside = p.add(ray.scale(0.002 / dist));
		BlockPos pos = BlockPos.containing(inside);
		double fx = p.x - pos.getX(), fy = p.y - pos.getY(), fz = p.z - pos.getZ();
		double[] gaps = {fx, 1 - fx, fy, 1 - fy, fz, 1 - fz};
		int face = 0;
		for (int i = 1; i < 6; i++) {
			if (Math.abs(gaps[i]) < Math.abs(gaps[face])) {
				face = i;
			}
		}
		return new Hit(pos, face, dist, p);
	}

	// ---- look text ----

	/** Client thread only: it reads block states. Samples a gridW x gridH grid of pixels. */
	public static String describe(Capture c, ClientLevel level, int gridW, int gridH) {
		return describe(c, level, gridW, gridH, false);
	}

	/**
	 * fight: the short look Focus asks for while a fight is on. The same header, then only the blocks
	 * within 2 of the feet (where to step, back off or pillar) and the mobs in view.
	 */
	public static String describe(Capture c, ClientLevel level, int gridW, int gridH, boolean fight) {
		Map<BlockPos, Double> seen = new HashMap<>();
		for (int gy = 0; gy < gridH; gy++) {
			int py = (int) ((gy + 0.5) * c.height / gridH);
			for (int gx = 0; gx < gridW; gx++) {
				int px = (int) ((gx + 0.5) * c.width / gridW);
				Hit h = hitAt(c, px, py);
				if (h != null) {
					seen.merge(h.pos(), h.dist(), Math::min);
				}
			}
		}
		record Seen(BlockPos pos, BlockState state, double dist) {}
		List<Seen> blocks = new ArrayList<>();
		for (Map.Entry<BlockPos, Double> e : seen.entrySet()) {
			BlockState state = level.getBlockState(e.getKey());
			if (!state.isAir()) {
				blocks.add(new Seen(e.getKey(), state, e.getValue()));
			}
		}
		blocks.sort(Comparator.comparingDouble(Seen::dist));

		StringBuilder out = new StringBuilder();
		lastFrame = c; // [aimAt] measures from the view Claude was last given (Hands.aimAt)
		BlockPos feet = feetBlock(c);
		out.append(String.format(Locale.ROOT, "facing %s (yaw %.0f), looking %s, feet at %d %d %d%n",
			Bridge.facing(c.yaw), Mth.wrapDegrees(c.yaw), pitchWords(c.pitch), feet.getX(), feet.getY(), feet.getZ()));
		out.append(currentLine(level, feet, c.yaw));
		out.append(Drops.line(c, level));
		out.append(String.format(Locale.ROOT, "%d distinct blocks visible within %.0f (sampled %dx%d). Offsets: f forward, r right, u up, from your feet.%n",
			blocks.size(), RANGE, gridW, gridH));

		if (fight) {
			out.append("short look while you fight (mc2p_look gives the full view); blocks within 2:\n ");
			int shown = 0;
			for (Seen s : blocks) {
				double[] o = offsets(c, s.pos());
				if (Math.abs(o[0]) <= 2.5 && Math.abs(o[1]) <= 2.5 && o[2] >= -1 && o[2] <= 2 && shown++ < 30) {
					out.append(' ').append(offset(c, s.pos())).append(' ').append(blockId(s.state())).append(',');
				}
			}
			out.setLength(out.length() - (shown > 0 ? 1 : 0));
			out.append(shown == 0 ? " none\n" : "\n");
			out.append(mobsLine(c));
			return out.toString();
		}

		out.append("nearest:\n");
		int n = Math.min(NEAREST, blocks.size());
		for (int i = 0; i < n; i++) {
			Seen s = blocks.get(i);
			out.append("  ").append(offset(c, s.pos())).append(' ').append(stateString(s.state())).append('\n');
		}

		if (blocks.size() > n) {
			record Group(String id, List<Seen> members) {}
			Map<String, List<Seen>> byType = blocks.subList(n, blocks.size()).stream()
				.collect(Collectors.groupingBy(s -> blockId(s.state()), LinkedHashMap::new, Collectors.toList()));
			List<Group> groups = byType.entrySet().stream().map(e -> new Group(e.getKey(), e.getValue()))
				.sorted(Comparator.comparingInt((Group g) -> -g.members().size())).toList();
			out.append("beyond (type count, nearest, extent):\n");
			int shown = 0;
			for (Group g : groups) {
				if (shown++ == 40) {
					out.append(String.format(Locale.ROOT, "  ...and %d more types%n", groups.size() - 40));
					break;
				}
				double[] lo = {1e9, 1e9, 1e9}, hi = {-1e9, -1e9, -1e9};
				for (Seen s : g.members()) {
					double[] o = offsets(c, s.pos());
					for (int k = 0; k < 3; k++) {
						lo[k] = Math.min(lo[k], o[k]);
						hi[k] = Math.max(hi[k], o[k]);
					}
				}
				out.append(String.format(Locale.ROOT, "  %s %d, nearest %s, f%s..%s r%s..%s u%s..%s%n", g.id(), g.members().size(),
					offset(c, g.members().getFirst().pos()), num(lo[0]), num(hi[0]), num(lo[1]), num(hi[1]), num(lo[2]), num(hi[2])));
			}
		}

		out.append(mobsLine(c));
		out.append(itemsLine(c, level, Avatar.entity()));
		out.append(nameTagsLine(c, level, Avatar.entity()));
		return out.toString();
	}

	/**
	 * Dropped items Claude could see (since 2026-12-12): on screen and with a clear line from the eyes, the
	 * rule mobs use, within 32 blocks (an item is small), nearest first, at most 12. Same offsets as everything else, so
	 * Claude can walk to them; without this line a felled tree's logs show only in the picture.
	 */
	public static String itemsLine(Capture c, ClientLevel level, @Nullable Entity self) {
		record Seen(String text, double dist) {}
		List<Seen> found = new ArrayList<>();
		for (Entity e : level.entitiesForRendering()) {
			if (!(e instanceof net.minecraft.world.entity.item.ItemEntity item) || !e.isAlive() || item.getItem().isEmpty()) {
				continue;
			}
			Vec3 mid = e.getBoundingBox().getCenter();
			double dist = mid.distanceTo(c.camPos);
			if (dist > 32 || c.project(mid) == null) {
				continue;
			}
			BlockHitResult r = level.clip(new ClipContext(c.camPos, mid, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, self));
			if (r.getType() != HitResult.Type.MISS && r.getLocation().distanceTo(c.camPos) < dist - 0.3) {
				continue; // behind a block
			}
			found.add(new Seen(item.getItem().getCount() + " " + BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).getPath()
				+ " " + offset(c, e.position()), dist));
		}
		if (found.isEmpty()) {
			return "";
		}
		found.sort(Comparator.comparingDouble(Seen::dist));
		return "items on the ground: " + found.stream().limit(12).map(Seen::text).collect(Collectors.joining(" | "))
			+ (found.size() > 12 ? " | " + (found.size() - 12) + " more" : "") + "\n";
	}

	/**
	 * Players hidden from view whose name tag a player in the mannequin's place would still see, drawn through blocks (since 2026-12-03).
	 * Vanilla's rules, with the mannequin as the one looking:
	 * - closer to the camera than the player's own name_tag_distance attribute (64 unless changed;
	 *   EntityRenderer.extractNameTags measures camera to feet);
	 * - standing up: a crouched player's tag isn't drawn through blocks and only shows within 32
	 *   (EntityRenderer.submitNameTag's see-through flag is !isDiscrete, LivingEntityRenderer.shouldShowName);
	 * - LivingEntityRenderer.shouldShowName: with a team, its name tag visibility against the mannequin's team (an
	 *   invisible one shows only to a teammate whose team sees friendly invisibles); without one, not invisible and
	 *   not carrying a passenger;
	 * - the tag (the NAME_TAG attachment) inside the picture.
	 * A tag's place on screen is exact, its size only says roughly how far: so the direction is given in degrees off
	 * the crosshair and the distance as a band that doubles (a tag looks half as big at twice the distance).
	 * Not copied: chunk sections the renderer culls as unreachable hide entities and their tags too.
	 */
	public static String nameTagsLine(Capture c, ClientLevel level, @org.jspecify.annotations.Nullable Entity self) {
		List<String> out = new ArrayList<>();
		java.util.Set<Integer> seen = c.mobs.stream().map(Mob::id).collect(Collectors.toSet());
		for (TagSeen t : hiddenTags(level, self, c.camPos, v -> c.project(v) != null, seen)) {
			net.minecraft.world.entity.player.Player p = t.player();
			Vec3 tag = t.tag();
			float[] a = Hands.anglesTo(c.camPos, tag);
			double right = Mth.wrapDegrees(a[0] - c.yaw), down = a[1] - c.pitch;
			String side = Math.abs(right) < 1.5 ? "straight ahead" : String.format(Locale.ROOT, "%.0f° %s", Math.abs(right), right > 0 ? "right" : "left");
			String vert = Math.abs(down) < 1.5 ? "level" : String.format(Locale.ROOT, "%.0f° %s", Math.abs(down), down > 0 ? "down" : "up");
			out.add(String.format(Locale.ROOT, "%s (%s, %s of the crosshair, %s)", Body.who(p), side, vert, distanceBand(tag.distanceTo(c.camPos))));
		}
		return out.isEmpty() ? "" : "name tags seen through blocks: " + String.join(" | ", out) + "\n";
	}

	/** A player whose name tag shows through blocks, and where the tag is. */
	public record TagSeen(net.minecraft.world.entity.player.Player player, Vec3 tag) {}

	/** The players nameTagsLine lists: not among the ones seen outright, their tag showing and on screen. */
	static List<TagSeen> hiddenTags(ClientLevel level, @org.jspecify.annotations.Nullable Entity self, Vec3 cam,
			java.util.function.Predicate<Vec3> onScreen, java.util.Set<Integer> seenOutright) {
		List<TagSeen> out = new ArrayList<>();
		for (net.minecraft.world.entity.player.Player p : level.players()) {
			if (p == self || !p.isAlive() || p.isSpectator() || seenOutright.contains(p.getId()) || !nameTagShows(p, self, cam)) {
				continue;
			}
			Vec3 at = p.getAttachments().getNullable(net.minecraft.world.entity.EntityAttachment.NAME_TAG, 0, p.getYRot());
			if (at != null && onScreen.test(p.position().add(at))) {
				out.add(new TagSeen(p, p.position().add(at)));
			}
		}
		return out;
	}

	/** hiddenTags for a facing that wasn't rendered ([scan]), with visibleMobsFacing's angle test for "on screen". */
	public static List<TagSeen> hiddenTagsFacing(ClientLevel level, Entity self, Vec3 eye, float yaw, float pitch) {
		net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
		double vHalf = mc.options.fov().get() / 2.0;
		double aspect = (double) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
		double hHalf = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(vHalf)) * aspect));
		java.util.Set<Integer> seen = visibleMobsFacing(level, self, eye, yaw, pitch).stream().map(Mob::id).collect(Collectors.toSet());
		return hiddenTags(level, self, eye, t -> {
			float[] a = Hands.anglesTo(eye, t);
			return Math.abs(Mth.wrapDegrees(a[0] - yaw)) < hHalf && Math.abs(a[1] - pitch) < vHalf;
		}, seen);
	}

	/** "under 8 blocks", "8-16 blocks", "16-32 blocks", ... */
	static String distanceBand(double d) {
		if (d < 8) {
			return "under 8 blocks";
		}
		int lo = 8;
		while (d >= lo * 2) {
			lo *= 2;
		}
		return lo + "-" + lo * 2 + " blocks";
	}

	/** LivingEntityRenderer.shouldShowName and the distance and see-through rules, with the mannequin as the viewer. */
	static boolean nameTagShows(net.minecraft.world.entity.player.Player p, @org.jspecify.annotations.Nullable Entity viewer, Vec3 cam) {
		double max = p.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.NAME_TAG_DISTANCE);
		if (cam.distanceToSqr(p.position()) >= max * max || p.isDiscrete()) {
			return false;
		}
		net.minecraft.world.scores.Team team = p.getTeam(), mine = viewer != null ? viewer.getTeam() : null;
		// Entity.isInvisibleTo, for a viewer that isn't a player: a teammate who sees friendly invisibles sees it.
		boolean visible = !p.isInvisible() || team != null && mine == team && team.canSeeFriendlyInvisibles();
		if (team != null) {
			return switch (team.getNameTagVisibility()) {
				case ALWAYS -> visible;
				case NEVER -> false;
				case HIDE_FOR_OTHER_TEAMS -> mine == null ? visible : team.isAlliedTo(mine) && (team.canSeeFriendlyInvisibles() || visible);
				case HIDE_FOR_OWN_TEAM -> mine == null ? visible : !team.isAlliedTo(mine) && visible;
			};
		}
		return visible && !p.isVehicle();
	}

	/**
	 * Which way flowing water or lava at the feet or body pushes (since 2026-12-12): the fluid's flow vector,
	 * the one FlowingFluid.getFlow gives the entity push. Still water and no fluid say nothing.
	 */
	static String currentLine(ClientLevel level, BlockPos feet, float yaw) {
		for (BlockPos p : new BlockPos[] {feet, feet.above()}) {
			var fluid = level.getFluidState(p);
			if (fluid.isEmpty()) {
				continue;
			}
			Vec3 flow = fluid.getFlow(level, p);
			if (flow.horizontalDistanceSqr() < 1.0E-4) {
				continue;
			}
			float flowYaw = (float) Math.toDegrees(Math.atan2(-flow.x, flow.z));
			String rel = Hearing.direction(Vec3.ZERO.add(flow.normalize().scale(10)), Vec3.ZERO, yaw);
			return "in flowing " + (fluid.typeHolder().is(net.minecraft.tags.FluidTags.LAVA) ? "lava" : "water") + ": the current pushes you "
				+ Bridge.facing(flowYaw).replaceFirst(" \\(.*", "") + " (" + rel + ")\n";
		}
		return "";
	}

	public static String mobsLine(Capture c) {
		if (c.mobs.isEmpty()) {
			return "mobs in view: none\n";
		}
		return "mobs in view: " + c.mobs.stream()
			.map(m -> String.format(Locale.ROOT, "%s%s %s (%.0f m%s)", m.type(), m.name() != null ? " \"" + m.name() + "\"" : "",
				offset(c, m.pos()), m.dist(), m.dark() ? ", in darkness" : ""))
			.collect(Collectors.joining(" | ")) + "\n";
	}

	/** What a pixel of the last picture shows, in picture coordinates. Client thread only. */
	public static String inspect(Capture c, ClientLevel level, double x, double y, int picW, int picH) {
		int px = Math.clamp((int) (x * c.width / picW), 0, c.width - 1);
		int py = Math.clamp((int) (y * c.height / picH), 0, c.height - 1);
		Vec3 dir = c.dirAt(px, py);
		Hit h = hitAt(c, px, py);
		double blockDist = h != null ? h.dist() : Double.MAX_VALUE;
		for (Mob m : c.mobs) {
			var hit = m.box().inflate(0.1).clip(c.camPos, c.camPos.add(dir.scale(RANGE)));
			if (hit.isPresent() && hit.get().distanceTo(c.camPos) < blockDist) {
				return String.format(Locale.ROOT, "pixel %.0f,%.0f: %s%s at %s, %.1f m away", x, y, m.type(),
					m.name() != null ? " \"" + m.name() + "\"" : "", offset(c, m.pos()), m.dist());
			}
		}
		if (h == null) {
			return String.format(Locale.ROOT, "pixel %.0f,%.0f: sky, or farther than %.0f blocks", x, y, RANGE);
		}
		BlockState state = level.getBlockState(h.pos());
		String[] faces = {"west", "east", "bottom", "top", "north", "south"};
		return String.format(Locale.ROOT, "pixel %.0f,%.0f: %s, %s face, at %s, %.1f m away (block %d %d %d)", x, y, stateString(state),
			faces[h.face()], offset(c, h.pos()), h.dist(), h.pos().getX(), h.pos().getY(), h.pos().getZ());
	}

	// ---- mobs ----

	/**
	 * Client thread only. Living things within range that are on screen and that a line from the eyes
	 * reaches (head, middle or feet) without a block in the way. VISUAL shapes let glass through.
	 */
	public static List<Mob> visibleMobs(Capture probe, ClientLevel level, Entity self) {
		return visibleMobs(level, self, probe.camPos, t -> probe.project(t) != null);
	}

	/**
	 * The same rule for a facing that wasn't rendered ([scan] turning past it): "on screen" is the angle test
	 * Hands.inView uses (vertical FOV option, window aspect for the width) instead of the frame's projection.
	 */
	public static List<Mob> visibleMobsFacing(ClientLevel level, Entity self, Vec3 eye, float yaw, float pitch) {
		net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
		double vHalf = mc.options.fov().get() / 2.0;
		double aspect = (double) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
		double hHalf = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(vHalf)) * aspect));
		return visibleMobs(level, self, eye, t -> {
			float[] a = Hands.anglesTo(eye, t);
			return Math.abs(Mth.wrapDegrees(a[0] - yaw)) < hHalf && Math.abs(a[1] - pitch) < vHalf;
		});
	}

	private static List<Mob> visibleMobs(ClientLevel level, Entity self, Vec3 camPos, java.util.function.Predicate<Vec3> onScreen) {
		List<Mob> out = new ArrayList<>();
		for (Entity e : level.entitiesForRendering()) {
			if (e == self || !(e instanceof LivingEntity living) || !living.isAlive() || e.isInvisible()) {
				continue;
			}
			AABB box = e.getBoundingBox();
			Vec3 mid = box.getCenter();
			double dist = mid.distanceTo(camPos);
			if (dist > RANGE) {
				continue;
			}
			// Any part of it on screen and not hidden counts: a mob close at the frame's edge shows only a side, and its
			// eyes, middle and feet can all be off screen while the picture shows it (the list said "none" on 2026-11-28).
			java.util.List<Vec3> targets = new java.util.ArrayList<>(java.util.List.of(e.getEyePosition(), mid, new Vec3(mid.x, box.minY + 0.1, mid.z)));
			targets.addAll(java.util.List.of(Hands.boxPoints(box)));
			targets.removeIf(t -> !onScreen.test(t));
			if (targets.isEmpty()) {
				continue;
			}
			boolean seen = false;
			for (Vec3 t : targets) {
				BlockHitResult r = level.clip(new ClipContext(camPos, t, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, self));
				if (r.getType() == HitResult.Type.MISS || r.getLocation().distanceTo(camPos) >= t.distanceTo(camPos) - 0.3) {
					seen = true;
					break;
				}
			}
			if (seen) {
				String type = e instanceof net.minecraft.world.entity.Mob || e instanceof net.minecraft.world.entity.player.Player
					? Body.who(e) : BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath(); // "zombie 2", "player Steve"
				String name = e.hasCustomName() && e.getCustomName() != null ? e.getCustomName().getString() : null;
				boolean dark = level.getMaxLocalRawBrightness(BlockPos.containing(e.getEyePosition())) <= 4;
				out.add(new Mob(e.getId(), type, name, e.position(), dist, box, dark));
			}
		}
		out.sort(Comparator.comparingDouble(Mob::dist));
		return out;
	}

	// ---- edge-and-depth image ----

	/**
	 * Grayscale: white near, dark gray at RANGE, black for sky and anything farther. A 1-pixel black
	 * line wherever the next pixel right or below lands on a different block face. No level access,
	 * so it can run off the client thread.
	 */
	public static byte[] edgeDepth(Capture c, int ow, int oh) {
		long[] pos = new long[ow * oh];
		byte[] face = new byte[ow * oh];
		float[] dist = new float[ow * oh];
		for (int y = 0; y < oh; y++) {
			int py = (int) ((y + 0.5) * c.height / oh);
			for (int x = 0; x < ow; x++) {
				int px = (int) ((x + 0.5) * c.width / ow);
				Hit h = hitAt(c, px, py);
				int i = y * ow + x;
				if (h == null) {
					dist[i] = -1;
				} else {
					pos[i] = h.pos().asLong();
					face[i] = (byte) h.face();
					dist[i] = (float) h.dist();
				}
			}
		}
		byte[] gray = new byte[ow * oh];
		for (int y = 0; y < oh; y++) {
			for (int x = 0; x < ow; x++) {
				int i = y * ow + x;
				if (dist[i] < 0) {
					continue; // stays black
				}
				boolean edge = false;
				if (x + 1 < ow) {
					edge |= dist[i + 1] < 0 || pos[i + 1] != pos[i] || face[i + 1] != face[i];
				}
				if (y + 1 < oh) {
					edge |= dist[i + ow] < 0 || pos[i + ow] != pos[i] || face[i + ow] != face[i];
				}
				gray[i] = edge ? 0 : (byte) Math.round(255 - dist[i] / RANGE * 215);
			}
		}
		return gray;
	}

	/** Fraction of pixels whose gray value moved by more than 24 of 255. */
	public static double changed(byte[] a, byte[] b) {
		if (a == null || b == null || a.length != b.length) {
			return 1.0;
		}
		int n = 0;
		for (int i = 0; i < a.length; i++) {
			if (Math.abs((a[i] & 0xFF) - (b[i] & 0xFF)) > 24) {
				n++;
			}
		}
		return n / (double) a.length;
	}

	public static byte[] grayPng(byte[] gray, int w, int h) {
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
		img.getRaster().setDataElements(0, 0, w, h, gray);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			ImageIO.write(img, "png", out);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		return out.toByteArray();
	}

	// ---- words ----

	/** f, r, u relative to the center of the feet block; f and r rotate with the facing, so they're whole numbers facing a cardinal direction. */
	/** The view the latest look described; null until the first look. */
	static volatile Capture lastFrame;

	/**
	 * The block the feet are in: u0 is that block for the look and for [aimAt] alike. The capture's
	 * feet come from the camera minus eye height, which can land a hair under a whole block (63
	 * + 1.62 - 1.62 = 62.999...), so round with a little slack or every u comes out one too high.
	 */
	static BlockPos feetBlock(Capture c) {
		return BlockPos.containing(c.feet.x, c.feet.y + 1e-4, c.feet.z);
	}

	static double[] offsets(Capture c, BlockPos b) {
		return offsets(c, new Vec3(b.getX() + 0.5, b.getY(), b.getZ() + 0.5));
	}

	static double[] offsets(Capture c, Vec3 p) {
		double dx = p.x - (Math.floor(c.feet.x) + 0.5), dz = p.z - (Math.floor(c.feet.z) + 0.5);
		double sin = Mth.sin(c.yaw * Mth.DEG_TO_RAD), cos = Mth.cos(c.yaw * Mth.DEG_TO_RAD);
		double f = dx * -sin + dz * cos;
		double r = dx * -cos + dz * -sin;
		double u = Math.floor(p.y) - feetBlock(c).getY();
		return new double[] {f, r, u};
	}

	static String offset(Capture c, BlockPos b) {
		double[] o = offsets(c, b);
		return "f" + num(o[0]) + " r" + num(o[1]) + " u" + num(o[2]);
	}

	static String offset(Capture c, Vec3 p) {
		double[] o = offsets(c, p);
		return "f" + num(o[0]) + " r" + num(o[1]) + " u" + num(o[2]);
	}

	static String num(double v) {
		double r = Math.round(v * 10) / 10.0;
		if (r == Math.rint(r)) {
			return Long.toString(Math.round(r));
		}
		return String.format(Locale.ROOT, "%.1f", r);
	}

	static String blockId(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
	}

	static String stateString(BlockState state) {
		String props = state.getValues().map(v -> v.property().getName() + "=" + v.valueName()).collect(Collectors.joining(","));
		return props.isEmpty() ? blockId(state) : blockId(state) + "[" + props + "]";
	}

	static String pitchWords(float pitch) {
		if (Math.abs(pitch) < 1) {
			return "straight ahead";
		}
		return String.format(Locale.ROOT, "%.0f° %s", Math.abs(pitch), pitch > 0 ? "down" : "up");
	}

	/** Debug check: the block at the center pixel by depth, and by raycast. They should match. */
	public static String centerCheck(Capture c, ClientLevel level) {
		String[] center = depthVsRay(c, level, c.width / 2, c.height / 2);
		// Off-center points too: the center alone can't catch a picture read upside down or mirrored (a backend that
		// returns rows the other way round), since the center maps to itself (checked 2026-12-14).
		int[][] pts = {{c.width / 2, c.height / 4}, {c.width / 2, c.height * 3 / 4}, {c.width / 4, c.height / 2}, {c.width * 3 / 4, c.height / 2}};
		int agree = 0;
		StringBuilder off = new StringBuilder();
		for (int[] p : pts) {
			String[] s = depthVsRay(c, level, p[0], p[1]);
			if (s[0].equals(s[1])) {
				agree++;
			} else {
				off.append(String.format(Locale.ROOT, "; at %d,%d depth %s, raycast %s", p[0], p[1], s[0], s[1]));
			}
		}
		return "center by depth " + center[0] + ", by raycast " + center[1] + "; off-center " + agree + " of " + pts.length + " agree" + off;
	}

	private static String[] depthVsRay(Capture c, ClientLevel level, int px, int py) {
		Hit h = hitAt(c, px, py);
		Vec3 dir = c.dirAt(px, py);
		BlockHitResult r = level.clip(new ClipContext(c.camPos, c.camPos.add(dir.scale(RANGE)), ClipContext.Block.OUTLINE,
			ClipContext.Fluid.ANY, Minecraft.getInstance().player));
		return new String[] {h == null ? "none" : h.pos().toShortString(), r.getType() == HitResult.Type.MISS ? "none" : r.getBlockPos().toShortString()};
	}
}
