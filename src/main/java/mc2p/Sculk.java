package mc2p;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipBlockStateContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SculkSensorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SculkSensorPhase;
import net.minecraft.world.level.gameevent.vibrations.VibrationSystem;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The vibrations a player's switching would make, for sculk sensors (since 2026-12-10). The mod switches blocks
 * with /setblock, which emits no game event, and no command emits one (VibrationSystem's frequencies: a switch turning
 * on, a note block, a door or container opening = 10; turning off or closing = 9; a daylight detector = 11). So the mod
 * works out which sensors would have heard it and sets them off itself, as SculkSensorBlock.activate does: idle sensors
 * within 8 blocks (a calibrated one 16, and only for its tuned frequency, the signal into its back), not cut off by wool
 * (VibrationSystem.isOccluded), after the vibration's travel time (1 block per tick), with the power for the distance
 * (getRedstoneStrengthForDistance) and the frequency a comparator reads; then cooldown and idle on vanilla's timings.
 * Not covered: wardens, shriekers (they need a player as the source), allays, amethyst resonance.
 */
final class Sculk {
	private Sculk() {}

	static void vibrate(BlockPos source, int frequency) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		Vec3 from = Vec3.atCenterOf(source);
		for (BlockPos p : BlockPos.betweenClosed(source.offset(-16, -16, -16), source.offset(16, 16, 16))) {
			BlockState s = level.getBlockState(p);
			boolean calibrated = s.is(Blocks.CALIBRATED_SCULK_SENSOR);
			if (!calibrated && !s.is(Blocks.SCULK_SENSOR) || s.getValue(SculkSensorBlock.PHASE) != SculkSensorPhase.INACTIVE) {
				continue;
			}
			BlockPos at = p.immutable();
			Vec3 to = Vec3.atCenterOf(at);
			double distance = from.distanceTo(to);
			int radius = calibrated ? 16 : 8;
			if (distance > radius || occluded(level, from, to)) {
				continue;
			}
			if (calibrated) {
				// CalibratedSculkSensorBlockEntity.getBackSignal (:42-45): the side opposite its facing.
				Direction back = s.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
				int tuned = level.getSignal(at.relative(back), back);
				if (tuned != 0 && tuned != frequency) {
					continue;
				}
			}
			int power = VibrationSystem.getRedstoneStrengthForDistance((float) distance, radius);
			Actions.later(Math.max(1, Mth.floor(distance)), () -> activate(at, calibrated, power, frequency));
		}
	}

	/** VibrationSystem.isOccluded: a line from block center to block center, nudged off each face, blocked by wool. */
	private static boolean occluded(ClientLevel level, Vec3 from, Vec3 to) {
		Vec3 start = new Vec3(Mth.floor(from.x) + 0.5, Mth.floor(from.y) + 0.5, Mth.floor(from.z) + 0.5);
		Vec3 end = new Vec3(Mth.floor(to.x) + 0.5, Mth.floor(to.y) + 0.5, Mth.floor(to.z) + 0.5);
		for (Direction d : Direction.values()) {
			Vec3 nudged = start.relative(d, 1.0E-5F);
			if (level.isBlockInLine(new ClipBlockStateContext(nudged, end, st -> st.is(BlockTags.OCCLUDES_VIBRATION_SIGNALS))).getType()
				!= HitResult.Type.BLOCK) {
				return false;
			}
		}
		return true;
	}

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	/**
	 * SculkSensorBlock.activate: active, with the power, and the block below hearing it too (updateNeighbours: pos and
	 * pos.below()). Going on, it's set directly: placed over a different block type with power, onPlace resets the power
	 * to 0 when no tick is pending (SculkSensorBlock.onPlace), so the switches' stand-in trick can't be used here; the
	 * block below is swapped for a moment instead, so what it powers hears it. Going off, the stand-in trick works (power 0
	 * has nothing to reset): replacing the active sensor runs its removal updates for both.
	 */
	private static void activate(BlockPos p, boolean calibrated, int power, int frequency) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		BlockState now = level.getBlockState(p);
		if (!now.is(calibrated ? Blocks.CALIBRATED_SCULK_SENSOR : Blocks.SCULK_SENSOR) || now.getValue(SculkSensorBlock.PHASE) != SculkSensorPhase.INACTIVE) {
			return; // changed, or set off by something else meanwhile
		}
		Avatar.send("setblock " + xyz(p) + " " + BlockStateParser.serialize(now.setValue(SculkSensorBlock.PHASE, SculkSensorPhase.ACTIVE)
			.setValue(BlockStateProperties.POWER, power)) + "{last_vibration_frequency:" + frequency + "}");
		nudgeBelow(level, p);
		if (!now.getValue(BlockStateProperties.WATERLOGGED)) {
			Avatar.send(String.format(java.util.Locale.ROOT, "playsound minecraft:block.sculk_sensor.clicking block @a %s 1 %.2f",
				xyz(p), 0.8f + level.getRandom().nextFloat() * 0.4f));
		}
		int activeTicks = calibrated ? 10 : SculkSensorBlock.ACTIVE_TICKS; // CalibratedSculkSensorBlock.getActiveTicks
		Actions.later(activeTicks, () -> {
			BlockState a = level.getBlockState(p);
			if (a.getBlock() == now.getBlock() && a.getValue(SculkSensorBlock.PHASE) == SculkSensorPhase.ACTIVE) {
				set(p, a, calibrated, SculkSensorPhase.COOLDOWN, 0, frequency);
				if (!a.getValue(BlockStateProperties.WATERLOGGED)) {
					Avatar.send(String.format(java.util.Locale.ROOT, "playsound minecraft:block.sculk_sensor.clicking_stop block @a %s 1 %.2f",
						xyz(p), 0.8f + level.getRandom().nextFloat() * 0.2f));
				}
				Actions.later(SculkSensorBlock.COOLDOWN_TICKS, () -> {
					BlockState c = level.getBlockState(p);
					if (c.getBlock() == now.getBlock() && c.getValue(SculkSensorBlock.PHASE) == SculkSensorPhase.COOLDOWN) {
						Avatar.send("setblock " + xyz(p) + " " + BlockStateParser.serialize(c.setValue(SculkSensorBlock.PHASE, SculkSensorPhase.INACTIVE))
							+ "{last_vibration_frequency:" + frequency + "}");
					}
				});
			}
		});
	}

	/**
	 * The block under the sensor swapped and back in one tick, so its neighbors recheck the strong power the sensor gives it
	 * (as updateNeighbours' pos.below() would make them). Only a plain conducting block: one with a block entity would lose
	 * its contents, and a non-conductor passes nothing on. An observer watching it would see the swap.
	 */
	private static void nudgeBelow(ClientLevel level, BlockPos p) {
		BlockPos b = p.below();
		BlockState bs = level.getBlockState(b);
		if (bs.isAir() || bs.hasBlockEntity() || !bs.isRedstoneConductor(level, b)) {
			return;
		}
		Avatar.send("setblock " + xyz(b) + " " + (bs.is(Blocks.STONE) ? "cobblestone" : "stone"));
		Avatar.send("setblock " + xyz(b) + " " + BlockStateParser.serialize(bs));
	}

	private static void set(BlockPos p, BlockState now, boolean calibrated, SculkSensorPhase phase, int power, int frequency) {
		BlockState other = (calibrated ? Blocks.SCULK_SENSOR : Blocks.CALIBRATED_SCULK_SENSOR).defaultBlockState()
			.setValue(SculkSensorBlock.PHASE, phase).setValue(BlockStateProperties.POWER, power)
			.setValue(BlockStateProperties.WATERLOGGED, now.getValue(BlockStateProperties.WATERLOGGED));
		BlockState real = now.setValue(SculkSensorBlock.PHASE, phase).setValue(BlockStateProperties.POWER, power);
		Avatar.send("setblock " + xyz(p) + " " + BlockStateParser.serialize(other));
		Avatar.send("setblock " + xyz(p) + " " + BlockStateParser.serialize(real) + "{last_vibration_frequency:" + frequency + "}");
	}
}
