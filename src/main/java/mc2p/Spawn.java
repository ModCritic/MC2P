package mc2p;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Where the lead mannequin (re)spawns, as a player does (since 2026-12-10): at the world spawn, spread within
 * the respawn radius on safe ground (PlayerSpawnFinder; here /spreadplayers, which also lands on the surface and avoids
 * liquids, by its own random rule), until Claude has used a bed in the overworld or a charged respawn anchor in the
 * Nether. Then at that block, standing where vanilla stands a player up (AbstractBedBlock / RespawnAnchorBlock
 * .findStandUpPosition); an anchor spends a charge. A missing, empty or obstructed one sends it back to world spawn, as
 * for a player. The spawn point is saved per world in this agent's folder, so it outlasts a restart. Helpers don't use
 * it: they spawn beside Claude and don't respawn.
 */
final class Spawn {
	private Spawn() {}

	private static Path file() {
		return Agent.dir.resolve("spawn.json");
	}

	private static JsonObject all() {
		try {
			return Files.isRegularFile(file()) ? JsonParser.parseString(Files.readString(file())).getAsJsonObject() : new JsonObject();
		} catch (Exception e) {
			return new JsonObject();
		}
	}

	private static void save(JsonObject o) {
		try {
			Files.createDirectories(file().getParent());
			Files.writeString(file(), o.toString());
		} catch (Exception e) {
			Mc2pClient.LOG.warn("(MC)²P couldn't save the spawn point", e);
		}
	}

	/** Claude used a bed (overworld) or a charged anchor (Nether): its spawn point from now on. */
	static void set(ClientLevel level, BlockPos pos, String kind) {
		JsonObject o = all();
		JsonObject s = new JsonObject();
		s.addProperty("dim", level.dimension().identifier().toString());
		s.addProperty("x", pos.getX());
		s.addProperty("y", pos.getY());
		s.addProperty("z", pos.getZ());
		s.addProperty("kind", kind);
		o.add(Avatar.worldKey(), s);
		save(o);
	}

	/** The same world under a new key: its bed or anchor comes along. */
	static void adopt(String oldKey, String newKey) {
		JsonObject o = all();
		if (o.has(oldKey) && !o.has(newKey)) {
			o.add(newKey, o.get(oldKey));
			save(o);
		}
	}

	static boolean isSet(BlockPos pos) {
		JsonObject s = all().getAsJsonObject(Avatar.worldKey());
		return s != null && s.get("x").getAsInt() == pos.getX() && s.get("y").getAsInt() == pos.getY() && s.get("z").getAsInt() == pos.getZ();
	}

	private static void forget() {
		JsonObject o = all();
		o.remove(Avatar.worldKey());
		save(o);
	}

	/**
	 * Where a new lead mannequin goes: the commands that put it there once it's summoned at the local player's feet, and a note
	 * for Claude (null when nothing to say). The commands run after the summon. at: roughly where that is.
	 */
	record Place(String[] after, String where, @Nullable String note, Vec3 at, String dim) {}

	/**
	 * Whether the server would leave a body there standing still: another dimension than the local player's, or a chunk past
	 * the simulation distance around them (the rule Body.simulated goes by).
	 */
	private static boolean tooFar(String dim, Vec3 at) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null) {
			return false;
		}
		int sim = Body.simulationDistance(mc);
		return !mc.level.dimension().identifier().toString().equals(dim)
			|| sim > 0 && net.minecraft.world.level.ChunkPos.containing(BlockPos.containing(at)).getChessboardDistance(mc.player.chunkPosition()) > sim;
	}

	/** How far from the local player a creative spawn may land when the spawn point is out of reach. */
	private static final int NEAR = 20;

	/**
	 * In creative with the spawn point out of simulation distance (2026-12-22): a free spot within 20 blocks of the
	 * local player instead, one they can see if there is one, else any, else their own feet.
	 */
	private static Place nearUser(String uuid, String missed) {
		Vec3 at = spotNear(NEAR);
		return near(uuid, at != null ? at : Minecraft.getInstance().player.position(), missed);
	}

	private static boolean standable(ClientLevel level, BlockPos p) {
		BlockState floor = level.getBlockState(p.below());
		return floor.isFaceSturdy(level, p.below(), Direction.UP) && level.getFluidState(p).isEmpty() && !floor.is(Blocks.MAGMA_BLOCK)
			&& !floor.is(net.minecraft.tags.BlockTags.CAMPFIRES) && !level.getBlockState(p).is(net.minecraft.tags.BlockTags.FIRE);
	}

	/** The first place to stand, or water, straight down from the user (who may be flying); null over lava or nothing. */
	static @Nullable Vec3 spotBelow() {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		for (BlockPos p = mc.player.blockPosition(); p.getY() > level.getMinY(); p = p.below()) {
			if (level.getFluidState(p).is(net.minecraft.tags.FluidTags.LAVA)) {
				return null;
			}
			Vec3 at = Vec3.atBottomCenterOf(p);
			if (level.noCollision(EntityTypes.MANNEQUIN.getDimensions().makeBoundingBox(at))
				&& (standable(level, p) || level.getFluidState(p).is(net.minecraft.tags.FluidTags.WATER))) {
				return at;
			}
		}
		return null;
	}

	/** A free place to stand within this many blocks of the user, where they can see it when there is one; null for none. */
	static @Nullable Vec3 spotNear(double within) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		Vec3 you = mc.player.position(), eyes = mc.player.getEyePosition();
		var dims = EntityTypes.MANNEQUIN.getDimensions();
		Vec3 best = null;
		java.util.Random rnd = new java.util.Random();
		for (int i = 0; i < 400 && !(best != null && i > 200); i++) {
			double a = rnd.nextDouble() * Math.PI * 2, r = 2 + rnd.nextDouble() * (within - 3);
			int x = (int) Math.floor(you.x + Math.cos(a) * r), z = (int) Math.floor(you.z + Math.sin(a) * r);
			int down = (int) Math.sqrt(within * within - r * r) - 1;
			for (int dy = 0; dy <= 2 * down; dy++) { // the player's own height first, then outward
				BlockPos p = new BlockPos(x, (int) Math.floor(you.y) + (dy % 2 == 0 ? -dy / 2 : dy / 2 + 1), z);
				Vec3 at = Vec3.atBottomCenterOf(p);
				if (!level.noCollision(dims.makeBoundingBox(at)) || !standable(level, p)) {
					continue;
				}
				boolean inSight = level.clip(new net.minecraft.world.level.ClipContext(eyes, at.add(0, 1.6, 0), net.minecraft.world.level.ClipContext.Block.COLLIDER,
					net.minecraft.world.level.ClipContext.Fluid.NONE, mc.player)).getType() == net.minecraft.world.phys.HitResult.Type.MISS;
				if (inSight) {
					return at;
				}
				best = best == null ? at : best;
			}
		}
		return best;
	}

	private static Place near(String uuid, Vec3 at, String missed) {
		String dim = Minecraft.getInstance().level.dimension().identifier().toString();
		return new Place(new String[] {String.format(Locale.ROOT, "execute in %s run tp %s %.3f %.3f %.3f", dim, uuid, at.x, at.y, at.z)},
			String.format(Locale.ROOT, "%.0f blocks from your user", at.distanceTo(Minecraft.getInstance().player.position())),
			missed + " is out of the server's simulation distance of your user, who is in creative", at, dim);
	}

	static Place place(String uuid) {
		ClientLevel level = Minecraft.getInstance().level;
		JsonObject s = all().getAsJsonObject(Avatar.worldKey());
		String missing = null;
		if (s != null && level != null) {
			BlockPos pos = new BlockPos(s.get("x").getAsInt(), s.get("y").getAsInt(), s.get("z").getAsInt());
			String dim = s.get("dim").getAsString();
			// The client only knows the blocks loaded around the local player; elsewhere it trusts the saved point. A bed too
			// far away to be loaded reads as air, and used to be forgotten as missing (2026-12-22).
			boolean here = level.dimension().identifier().toString().equals(dim)
				&& level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false) != null;
			String kind = s.get("kind").getAsString().equals("bed") ? "bed" : "respawn anchor";
			if (Actions.creative() && tooFar(dim, Vec3.atCenterOf(pos))) {
				return nearUser(uuid, "your " + kind);
			}
			BlockState b = here ? level.getBlockState(pos) : null;
			Vec3 up = null;
			if (s.get("kind").getAsString().equals("bed")) {
				if (b == null || b.getBlock() instanceof AbstractBedBlock) {
					up = b == null ? Vec3.atBottomCenterOf(pos.above())
						: AbstractBedBlock.findStandUpPosition(EntityTypes.MANNEQUIN, level, pos, b.getValue(HorizontalDirectionalBlock.FACING), 0f).orElse(null);
				}
			} else if (b == null || b.is(Blocks.RESPAWN_ANCHOR) && b.getValue(RespawnAnchorBlock.CHARGE) > 0) {
				up = b == null ? Vec3.atBottomCenterOf(pos.above()) : RespawnAnchorBlock.findStandUpPosition(EntityTypes.MANNEQUIN, level, pos).orElse(null);
				if (up != null && b != null) {
					// ServerPlayer.findRespawnPositionAndUseSpawnBlock: a respawn spends a charge, with its sound.
					Avatar.send("execute in " + dim + " run setblock " + xyz(pos) + " " + BlockStateParser.serialize(b.setValue(RespawnAnchorBlock.CHARGE,
						b.getValue(RespawnAnchorBlock.CHARGE) - 1)));
					Avatar.send("execute in " + dim + " run playsound minecraft:block.respawn_anchor.deplete block @a " + xyz(pos));
				}
			}
			if (up != null) {
				return new Place(new String[] {String.format(Locale.ROOT, "execute in %s run tp %s %.3f %.3f %.3f", dim, uuid, up.x, up.y, up.z)},
					"at your " + kind, null, up, dim);
			}
			missing = "your " + s.get("kind").getAsString() + " was missing, out of charges or blocked, so you're back at the world spawn"
				+ " (\"You have no home bed or charged respawn anchor, or it was obstructed\")";
			forget();
		}
		var data = level.getRespawnData();
		Vec3 at = Vec3.atBottomCenterOf(data.pos());
		if (Actions.creative() && tooFar(data.dimension().identifier().toString(), at)) {
			Place p = nearUser(uuid, "the world spawn");
			return missing == null ? p : new Place(p.after(), p.where(), missing + "; " + p.note(), p.at(), p.dim());
		}
		return new Place(worldSpawn(uuid), "at the world spawn (within " + radius + " blocks of it)", missing, at, data.dimension().identifier().toString());
	}

	/** The world spawn, spread within the respawn radius on safe ground, in the spawn's dimension. */
	private static String[] worldSpawn(String uuid) {
		ClientLevel level = Minecraft.getInstance().level;
		var data = level.getRespawnData();
		BlockPos p = data.pos();
		String dim = data.dimension().identifier().toString();
		if (radius <= 0) {
			return new String[] {String.format(Locale.ROOT, "execute in %s run tp %s %.1f %d %.1f", dim, uuid, p.getX() + 0.5, p.getY(), p.getZ() + 0.5)};
		}
		return new String[] {
			String.format(Locale.ROOT, "execute in %s run tp %s %.1f %d %.1f", dim, uuid, p.getX() + 0.5, p.getY(), p.getZ() + 0.5),
			String.format(Locale.ROOT, "execute in %s run spreadplayers %d %d 0 %d false %s", dim, p.getX(), p.getZ(), radius, uuid)};
	}

	/** The respawn_radius gamerule (GameRules.RESPAWN_RADIUS), read when a world is joined; vanilla's default until then. */
	static int radius = 10;

	/** block_explosion_drop_decay and tnt_explosion_drop_decay (GameRules.java:30, :90, defaults true and false). */
	static volatile boolean blockDecay = true, tntDecay = false;

	/** The gamerules spawning and the blasts follow, read on bind. */
	static void readRadius() {
		rule("respawn_radius", v -> {
			try {
				radius = Integer.parseInt(v);
			} catch (NumberFormatException ignored) {
				// keep the default
			}
		});
		rule("block_explosion_drop_decay", v -> blockDecay = Boolean.parseBoolean(v));
		rule("tnt_explosion_drop_decay", v -> tntDecay = Boolean.parseBoolean(v));
	}

	private static void rule(String name, java.util.function.Consumer<String> value) {
		Feedback.expect("commands.gamerule.query", 3000).thenAccept(c -> {
			if (c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc && tc.getArgs().length >= 2) {
				Object[] a = tc.getArgs();
				String rule = a[0] instanceof net.minecraft.network.chat.Component cc ? cc.getString() : String.valueOf(a[0]);
				if (rule.endsWith(name)) {
					value.accept(a[1] instanceof net.minecraft.network.chat.Component cc ? cc.getString() : String.valueOf(a[1]));
				}
			}
		});
		Avatar.send("gamerule " + name);
	}

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	/**
	 * A bed used outside the overworld or a charged anchor outside the Nether: vanilla's bad-respawn-point explosion
	 * (BedBlock.java:55, RespawnAnchorBlock.java:168: power 5, fire, the block gone first). No command makes that
	 * explosion, so: the block goes; a primed TNT with explosion_power 5 at its center does the blocks, knockback and the
	 * damage to everything else; the mannequin is out of that blast (Invulnerable for the tick) and takes vanilla's
	 * explosion damage for its distance as bad_respawn_point instead, so its death says [Intentional Game Design]; and fire
	 * lands on about a third of the open, supported spots the blast reached, as explode(..., fire = true) does.
	 */
	static String explode(ClientLevel level, BlockPos center, BlockPos... gone) {
		Vec3 boom = Vec3.atCenterOf(center);
		// RespawnAnchorBlock.explode (:155-163): with water beside it that would flow, or above it, the anchor's own cell
		// resists like water, so the blast's rays die at once: no blocks broken and no fire, but the same hurt. A TNT
		// whose cell holds water does the same, so the anchor's cell gets flowing water instead of air.
		boolean wet = level.getBlockState(center).getBlock() instanceof RespawnAnchorBlock
			&& (Direction.Plane.HORIZONTAL.stream().anyMatch(d -> wouldFlow(level, center.relative(d)))
				|| level.getFluidState(center.above()).typeHolder().is(net.minecraft.tags.FluidTags.WATER));
		for (BlockPos g : gone) {
			Avatar.send("setblock " + xyz(g) + (wet && g.equals(center) ? " water[level=1]" : " air"));
		}
		// The rest once the client sees the block gone: vanilla removes it before the blast measures how much of each
		// entity it reaches (ServerExplosion.getSeenPercent), and a line from inside the block reads as fully hidden.
		Actions.later(2, () -> blast(boom, center, wet));
		return "it exploded: beds only work in the overworld, respawn anchors only in the Nether";
	}

	/** RespawnAnchorBlock.isWaterThatWouldFlow. */
	private static boolean wouldFlow(ClientLevel level, BlockPos p) {
		var fluid = level.getFluidState(p);
		if (!fluid.typeHolder().is(net.minecraft.tags.FluidTags.WATER)) {
			return false;
		}
		return fluid.isSource() || fluid.getAmount() >= 2 && !level.getFluidState(p.below()).typeHolder().is(net.minecraft.tags.FluidTags.WATER);
	}

	private static void blast(Vec3 boom, BlockPos center, boolean wet) {
		ClientLevel level = Minecraft.getInstance().level;
		var m = Avatar.entity();
		if (level == null) {
			return;
		}
		boolean shielded = m != null && !Actions.creative();
		float damage = 0;
		if (m != null) {
			// ServerExplosion.hurtEntities: impact = (1 - dist / (2 * power)) * seen; damage = (impact^2 + impact) / 2 * 7 * 2 * power + 1.
			double dist = Math.sqrt(m.distanceToSqr(boom)) / 10.0;
			if (dist <= 1.0) {
				double impact = (1.0 - dist) * net.minecraft.world.level.ServerExplosion.getSeenPercent(boom, m);
				damage = (float) ((impact * impact + impact) / 2.0 * 7.0 * 10.0 + 1.0);
				// DamageScaling.ALWAYS: scaled for difficulty as for a player (Player.hurtServer).
				damage = switch (level.getDifficulty()) {
					case PEACEFUL -> 0;
					case EASY -> Math.min(damage / 2.0f + 1.0f, damage);
					case NORMAL -> damage;
					case HARD -> damage * 1.5f;
				};
			}
		}
		if (shielded) {
			Avatar.send("data merge entity " + m.getUUID() + " {Invulnerable:1b}");
		}
		// Where vanilla's fire can go: the cells its rays reach, worked out before the TNT changes them.
		java.util.List<BlockPos> reached = wet ? java.util.List.of() : rays(level, boom, 5.0f);
		// Drops: the real blast is a BLOCK explosion, whose drops decay by block_explosion_drop_decay (each survives 1 in 5,
		// ExplosionCondition / ApplyExplosionDecay with radius 5); a TNT's follow tnt_explosion_drop_decay, off by default,
		// so the TNT's new item stacks are thinned to match afterward.
		var area = net.minecraft.world.phys.AABB.ofSize(boom, 24, 24, 24);
		java.util.Set<java.util.UUID> before = new java.util.HashSet<>();
		level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area).forEach(e -> before.add(e.getUUID()));
		// At the block's center: a TNT summoned at the block's foot sits on the floor and makes a crater of 9 blocks where the
		// anchor's own makes 48; at the center it makes 48 (measured 2026-12-10).
		// The TNT's owner: an ownerless TNT hurts others as `explosion`, "X blew up"; an owned one as `explosion.player`,
		// "X was blown up by <owner>" (DamageSources.explosion, DamageSource.getLocalizedDeathMessage), so the owner is a
		// stand-in named "[Intentional Game Design]" with vanilla's link (Body.intentionalGameDesign), and others die as
		// "X was blown up by [Intentional Game Design]". Vanilla's own is "was killed by"; same damage (all three types
		// scale "always"). An owner has to be living (PrimedTnt.owner), so it's an armor stand: invisible ones ignore
		// explosions (ArmorStand.ignoreExplosion :468), an invulnerable one is never seen as an enemy (so nothing it
		// "hurt" turns on it), and /kill removes it without a drop (:462). The link sits in a child of the name, since
		// getDisplayName puts its own hover on the outer component.
		UUID owner = UUID.randomUUID();
		String name = Body.snbt(level, Component.empty().append(Body.intentionalGameDesign("death.attack.badRespawnPoint")));
		if (name != null) {
			Avatar.send(String.format(Locale.ROOT, "summon minecraft:armor_stand %.3f %.3f %.3f {UUID:%s,Marker:1b,Invisible:1b,Invulnerable:1b,"
				+ "NoGravity:1b,Silent:1b,Tags:[\"mc2p_blast_owner\"],CustomName:%s}", boom.x, boom.y, boom.z, Uses.uuidNbt(owner), name));
		}
		// PrimedTnt.explode goes off at getY(0.0625), 0.06 above its feet (0.98 tall): summoned that much lower.
		Avatar.send(String.format(Locale.ROOT, "summon tnt %.3f %.3f %.3f {fuse:0,explosion_power:5.0f%s}", boom.x, boom.y - 0.06125, boom.z,
			name != null ? ",owner:" + Uses.uuidNbt(owner) : ""));
		if (name != null) {
			Actions.later(10, () -> Avatar.send("kill " + owner));
		}
		if (blockDecay && !tntDecay) {
			Actions.later(6, () -> {
				ClientLevel l = Minecraft.getInstance().level;
				if (l == null) {
					return;
				}
				var rand = l.getRandom();
				for (var item : l.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area)) {
					if (before.contains(item.getUUID())) {
						continue;
					}
					int n = item.getItem().getCount(), kept = 0;
					for (int i = 0; i < n; i++) {
						kept += rand.nextFloat() <= 0.2f ? 1 : 0;
					}
					if (kept == 0) {
						Avatar.send("kill " + item.getUUID());
					} else if (kept < n) {
						Avatar.send("data modify entity " + item.getUUID() + " Item.count set value " + kept);
					}
				}
			});
		}
		final float dmg = damage;
		Actions.later(3, () -> {
			if (shielded && Avatar.entity() != null) {
				Avatar.send("data merge entity " + Avatar.entity().getUUID() + " {Invulnerable:0b}");
				if (dmg > 0) {
					Avatar.send(String.format(Locale.ROOT, "damage %s %.2f minecraft:bad_respawn_point at %.2f %.2f %.2f",
						Avatar.entity().getUUID(), dmg, boom.x, boom.y, boom.z));
				}
			}
			ClientLevel l = Minecraft.getInstance().level;
			if (l != null) {
				var rand = l.getRandom();
				// ServerExplosion.createFire: a third of the reached cells that are air on a solid block.
				for (BlockPos p : reached) {
					if (rand.nextInt(3) == 0 && l.getBlockState(p).isAir() && l.getBlockState(p.below()).isSolidRender()) {
						Avatar.send("setblock " + xyz(p) + " fire");
					}
				}
			}
		});
	}

	/** ServerExplosion.calculateExplodedPositions with the default damage calculator, on the client's blocks. */
	private static java.util.List<BlockPos> rays(ClientLevel level, Vec3 center, float radius) {
		java.util.Set<BlockPos> out = new java.util.HashSet<>();
		var rand = level.getRandom();
		for (int xx = 0; xx < 16; xx++) {
			for (int yy = 0; yy < 16; yy++) {
				for (int zz = 0; zz < 16; zz++) {
					if (xx != 0 && xx != 15 && yy != 0 && yy != 15 && zz != 0 && zz != 15) {
						continue;
					}
					double xd = xx / 15.0F * 2.0F - 1.0F, yd = yy / 15.0F * 2.0F - 1.0F, zd = zz / 15.0F * 2.0F - 1.0F;
					double d = Math.sqrt(xd * xd + yd * yd + zd * zd);
					xd /= d;
					yd /= d;
					zd /= d;
					float power = radius * (0.7F + rand.nextFloat() * 0.6F);
					double xp = center.x, yp = center.y, zp = center.z;
					while (power > 0.0F) {
						BlockPos pos = BlockPos.containing(xp, yp, zp);
						if (!level.isInWorldBounds(pos)) {
							break;
						}
						BlockState block = level.getBlockState(pos);
						var fluid = level.getFluidState(pos);
						if (!block.isAir() || !fluid.isEmpty()) {
							power -= (Math.max(block.getBlock().getExplosionResistance(), fluid.getExplosionResistance()) + 0.3F) * 0.3F;
						}
						if (power > 0.0F) {
							out.add(pos.immutable());
						}
						xp += xd * 0.3F;
						yp += yd * 0.3F;
						zp += zd * 0.3F;
						power -= 0.22500001F;
					}
				}
			}
		}
		return new java.util.ArrayList<>(out);
	}

	static @Nullable Identifier dimension() {
		ClientLevel level = Minecraft.getInstance().level;
		return level == null ? null : level.dimension().identifier();
	}
}
