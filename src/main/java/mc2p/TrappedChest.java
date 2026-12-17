package mc2p;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * A trapped chest Claude has open (since 2026-12-10). Its signal counts the players who have it open
 * (TrappedChestBlock.getSignal: weak to all six sides; getDirectSignal: strong into the block below), and the mannequin
 * isn't one, so the mod switches what a power-1 signal reaches directly, as each block's own neighborChanged would:
 * the chest's neighbors, and the neighbors of the block below when that block conducts. Doors, trapdoors and fence gates
 * open, lamps light, note blocks play, TNT primes, copper bulbs flip. On close they go back unless the client's view shows
 * other power. Dust, repeaters, comparators, pistons, dispensers, droppers and rails need a real signal and aren't covered.
 */
final class TrappedChest {
	private TrappedChest() {}

	private static BlockPos open;
	/** What the mod switched on, to switch back on close. */
	private static final List<BlockPos> SWITCHED = new ArrayList<>();

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	private static String id(BlockState s) {
		return Vision.blockId(s);
	}

	/** The door, trapdoor or gate sound set vanilla's BlockSetType/WoodType would pick, from the block's id. */
	private static String kind(BlockState s, String what) {
		String id = id(s);
		String set = id.contains("iron") ? "iron" : id.contains("copper") ? "copper" : id.contains("cherry") ? "cherry_wood"
			: id.contains("bamboo") ? "bamboo_wood" : id.contains("crimson") || id.contains("warped") ? "nether_wood" : "wooden";
		if (what.equals("fence_gate")) {
			return set.equals("wooden") || set.equals("iron") || set.equals("copper") ? "fence_gate" : set + "_fence_gate";
		}
		return set + "_" + what;
	}

	static void opened(ClientLevel level, BlockPos chest) {
		closed(level); // one at a time, as one player's screen
		open = chest;
		Set<BlockPos> reached = new LinkedHashSet<>();
		for (Direction d : Direction.values()) {
			reached.add(chest.relative(d));
		}
		BlockPos below = chest.below();
		if (level.getBlockState(below).isRedstoneConductor(level, below)) {
			for (Direction d : Direction.values()) {
				if (d != Direction.UP) {
					reached.add(below.relative(d)); // strongly powered: it powers its neighbors
				}
			}
		}
		for (BlockPos p : reached) {
			if (switchOn(level, p)) {
				SWITCHED.add(p);
			}
		}
	}

	private static boolean switchOn(ClientLevel level, BlockPos p) {
		BlockState s = level.getBlockState(p);
		String at = xyz(p);
		if (s.getBlock() instanceof DoorBlock && !s.getValue(BlockStateProperties.POWERED)) {
			BlockPos other = s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER ? p.above() : p.below();
			BlockState os = level.getBlockState(other);
			Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.OPEN, true).setValue(BlockStateProperties.POWERED, true)));
			if (os.is(s.getBlock())) {
				Avatar.send("setblock " + xyz(other) + " " + BlockStateParser.serialize(os.setValue(BlockStateProperties.OPEN, true).setValue(BlockStateProperties.POWERED, true)));
			}
			if (!s.getValue(BlockStateProperties.OPEN)) {
				Avatar.send("playsound minecraft:block." + kind(s, "door") + ".open block @a " + at);
				Sculk.vibrate(p, 10); // BLOCK_OPEN
			}
			return true;
		}
		if ((s.getBlock() instanceof TrapDoorBlock || s.getBlock() instanceof FenceGateBlock) && !s.getValue(BlockStateProperties.POWERED)) {
			Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.OPEN, true).setValue(BlockStateProperties.POWERED, true)));
			if (!s.getValue(BlockStateProperties.OPEN)) {
				Avatar.send("playsound minecraft:block." + kind(s, s.getBlock() instanceof TrapDoorBlock ? "trapdoor" : "fence_gate") + ".open block @a " + at);
				Sculk.vibrate(p, 10);
			}
			return true;
		}
		if (s.getBlock() instanceof RedstoneLampBlock && !s.getValue(BlockStateProperties.LIT)) {
			Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.LIT, true)));
			return true;
		}
		if (s.getBlock() instanceof NoteBlock && !s.getValue(BlockStateProperties.POWERED)) {
			Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.POWERED, true)));
			Hands.playNote(level, p, s);
			return true;
		}
		if (s.getBlock() instanceof CopperBulbBlock && !s.getValue(BlockStateProperties.POWERED)) {
			BlockState n = s.cycle(BlockStateProperties.LIT).setValue(BlockStateProperties.POWERED, true); // CopperBulbBlock.checkAndFlip
			Avatar.send("setblock " + at + " " + BlockStateParser.serialize(n));
			Avatar.send("playsound minecraft:block.copper_bulb.turn_" + (n.getValue(BlockStateProperties.LIT) ? "on" : "off") + " block @a " + at);
			return true;
		}
		if (s.is(Blocks.TNT)) {
			// TntBlock.prime: the block goes, a primed TNT with the 80-tick fuse, its sound and PRIME_FUSE.
			Avatar.send("setblock " + at + " air");
			Avatar.send(String.format(java.util.Locale.ROOT, "summon tnt %.1f %d %.1f {fuse:80}", p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
			Avatar.send("playsound minecraft:entity.tnt.primed block @a " + at);
			Sculk.vibrate(p, 10);
		}
		return false;
	}

	/** Claude's chest closed: what the mod switched goes back, unless something else powers it now. */
	static void closed(ClientLevel level) {
		if (open == null) {
			return;
		}
		open = null;
		for (BlockPos p : SWITCHED) {
			BlockState s = level.getBlockState(p);
			String at = xyz(p);
			boolean other = level.hasNeighborSignal(p); // the client counts no opener, so the chest gives nothing here
			if (s.getBlock() instanceof DoorBlock && s.getValue(BlockStateProperties.POWERED)) {
				BlockPos o = s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER ? p.above() : p.below();
				if (other || level.hasNeighborSignal(o)) {
					continue;
				}
				BlockState os = level.getBlockState(o);
				Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.OPEN, false).setValue(BlockStateProperties.POWERED, false)));
				if (os.is(s.getBlock())) {
					Avatar.send("setblock " + xyz(o) + " " + BlockStateParser.serialize(os.setValue(BlockStateProperties.OPEN, false).setValue(BlockStateProperties.POWERED, false)));
				}
				Avatar.send("playsound minecraft:block." + kind(s, "door") + ".close block @a " + at);
				Sculk.vibrate(p, 9); // BLOCK_CLOSE
			} else if ((s.getBlock() instanceof TrapDoorBlock || s.getBlock() instanceof FenceGateBlock) && s.getValue(BlockStateProperties.POWERED) && !other) {
				Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.OPEN, false).setValue(BlockStateProperties.POWERED, false)));
				Avatar.send("playsound minecraft:block." + kind(s, s.getBlock() instanceof TrapDoorBlock ? "trapdoor" : "fence_gate") + ".close block @a " + at);
				Sculk.vibrate(p, 9);
			} else if (s.getBlock() instanceof RedstoneLampBlock && s.getValue(BlockStateProperties.LIT) && !other) {
				// RedstoneLampBlock goes out 4 ticks after it loses power.
				Actions.later(4, () -> {
					BlockState l = level.getBlockState(p);
					if (l.getBlock() instanceof RedstoneLampBlock && l.getValue(BlockStateProperties.LIT) && !level.hasNeighborSignal(p)) {
						Avatar.send("setblock " + at + " " + BlockStateParser.serialize(l.setValue(BlockStateProperties.LIT, false)));
					}
				});
			} else if ((s.getBlock() instanceof NoteBlock || s.getBlock() instanceof CopperBulbBlock) && s.getValue(BlockStateProperties.POWERED) && !other) {
				Avatar.send("setblock " + at + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.POWERED, false)));
			}
		}
		SWITCHED.clear();
	}
}
