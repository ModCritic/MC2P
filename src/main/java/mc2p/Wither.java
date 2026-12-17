package mc2p;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.state.pattern.BlockPattern;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The wither and the beacon, by vanilla's own pattern and level rules.
 *
 * A wither only spawns when a skull is placed by an item or a dispenser (WitherSkullBlock.setPlacedBy calls checkSpawn;
 * the mod places blocks with /setblock, which doesn't). So after the mannequin places a wither skeleton skull, the mod
 * runs checkSpawn's test with vanilla's own pattern; on a match it clears the pattern and summons the wither where
 * vanilla would, with its 220-tick charge-up (WitherBoss.makeInvulnerable), and fires summoned_entity.
 *
 * A beacon fires construct_beacon only for players within 10 blocks across and 5 up or down when it turns on
 * (BeaconBlockEntity.tick). The mod watches beacons near the mannequin the same way and counts the pyramid's levels.
 */
final class Wither {
	private static @Nullable Vec3 pendingWither;
	private static long pendingMs;
	private static final Map<BlockPos, Integer> BEACON_LEVELS = new HashMap<>();
	private static int ticks;

	private Wither() {}

	/** Hands.place: a skull went down at p. Checked once the client has the block. */
	static void skullPlaced(BlockPos p) {
		Actions.later(4, () -> {
			ClientLevel level = Minecraft.getInstance().level;
			if (level == null || level.getDifficulty() == Difficulty.PEACEFUL) {
				return;
			}
			var s = level.getBlockState(p);
			if (!s.is(Blocks.WITHER_SKELETON_SKULL) && !s.is(Blocks.WITHER_SKELETON_WALL_SKULL)) {
				return;
			}
			BlockPattern.BlockPatternMatch match = pattern().find(level, p);
			if (match == null) {
				return;
			}
			// CarvedPumpkinBlock.clearPatternBlocks: every block of the pattern goes, with its break particles.
			for (int x = 0; x < match.getWidth(); x++) {
				for (int y = 0; y < match.getHeight(); y++) {
					BlockPos b = match.getBlock(x, y, 0).getPos();
					if (!level.getBlockState(b).isAir()) {
						Avatar.send(String.format(Locale.ROOT, "setblock %d %d %d air destroy", b.getX(), b.getY(), b.getZ()));
					}
				}
			}
			BlockPos at = match.getBlock(1, 2, 0).getPos();
			float yaw = match.getForwards().getAxis() == Direction.Axis.X ? 0f : 90f;
			Avatar.send(String.format(Locale.ROOT, "summon minecraft:wither %.1f %.2f %.1f {Invul:220,Health:100f,Rotation:[%.0ff,0f]}",
				at.getX() + 0.5, at.getY() + 0.55, at.getZ() + 0.5, yaw));
			pendingWither = new Vec3(at.getX() + 0.5, at.getY() + 0.55, at.getZ() + 0.5);
			pendingMs = System.currentTimeMillis();
			Events.add("the wither is forming", null);
		});
	}

	private static @Nullable BlockPattern pattern;

	/** WitherSkullBlock.getOrCreateWitherFull (private there): three skulls on a T of soul sand or soul soil, air beside the stem. */
	private static BlockPattern pattern() {
		if (pattern == null) {
			pattern = net.minecraft.world.level.block.state.pattern.BlockPatternBuilder.start()
				.aisle("^^^", "###", "~#~")
				.where('#', b -> b.getState().is(BlockTags.WITHER_SUMMON_BASE_BLOCKS))
				.where('^', b -> b.getState().is(Blocks.WITHER_SKELETON_SKULL) || b.getState().is(Blocks.WITHER_SKELETON_WALL_SKULL))
				.where('~', b -> b.getState().isAir())
				.build();
		}
		return pattern;
	}

	/** Advancements.onEntityLoad: the wither the mod just summoned showed up (summoned_entity, within 50 blocks). */
	static void onEntityLoad(Entity e) {
		Mannequin m = Avatar.entity();
		if (e instanceof WitherBoss && pendingWither != null && System.currentTimeMillis() - pendingMs < 5000 && e.position().distanceTo(pendingWither) < 2
				&& m != null && m.distanceTo(e) <= 50 + 3) {
			pendingWither = null;
			Advancements.summoned(e);
		}
	}

	/** Every 20 ticks: beacons around the mannequin that just turned on. */
	static void tick(Minecraft mc) {
		Mannequin m = Avatar.entity();
		if (m == null || mc.level == null || ++ticks % 20 != 0) {
			return;
		}
		BlockPos c = m.blockPosition();
		for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -5, -10), c.offset(10, 9, 10))) {
			if (!(mc.level.getBlockEntity(p) instanceof BeaconBlockEntity)) {
				continue;
			}
			BlockPos key = p.immutable();
			int now = mc.level.canSeeSky(p.above()) ? levels(mc.level, p) : 0;
			Integer before = BEACON_LEVELS.put(key, now);
			// The trigger's box: 10 across and 5 up or down around the beacon and the 4 blocks under it.
			boolean near = Math.abs(m.getX() - (p.getX() + 0.5)) <= 10.5 && Math.abs(m.getZ() - (p.getZ() + 0.5)) <= 10.5
				&& m.getY() >= p.getY() - 9 && m.getY() <= p.getY() + 6;
			if (before != null && before == 0 && now > 0 && near) {
				Advancements.beacon(now);
			}
		}
	}

	/** BeaconBlockEntity.updateBase: full square layers of beacon base blocks under it, up to 4. */
	static int levels(ClientLevel level, BlockPos p) {
		int levels = 0;
		for (int step = 1; step <= 4; levels = step++) {
			int y = p.getY() - step;
			if (y < level.getMinY()) {
				break;
			}
			for (int x = p.getX() - step; x <= p.getX() + step; x++) {
				for (int z = p.getZ() - step; z <= p.getZ() + step; z++) {
					if (!level.getBlockState(new BlockPos(x, y, z)).is(BlockTags.BEACON_BASE_BLOCKS)) {
						return levels;
					}
				}
			}
		}
		return levels;
	}
}
