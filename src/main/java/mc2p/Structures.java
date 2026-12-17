package mc2p;

import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.Level;

/**
 * Inside a Nether fortress or a bastion, judged on the client from what the mannequin stands on, so nothing waits on
 * the server (since 2026-12-01). In the Nether, standing on the structure's own blocks (nether bricks for a
 * fortress; blackstone or a brick for a bastion) with at least 40 more of them within 5 blocks, none of it placed by the
 * mannequin itself, so a floor it laid down doesn't count. End cities, strongholds and trial chambers get the same count
 * in their own dimension (the last two only below y 50). A /locate radius check can't stand in, since its answers
 * didn't come back while the player was in the Nether (tried 2026-12-02).
 */
final class Structures {
	private Structures() {}

	static boolean inside(Mannequin m, String structure) {
		var level = Minecraft.getInstance().level;
		boolean overworld = structure.equals("stronghold") || structure.equals("trial_chambers");
		if (level == null || level.dimension() != (structure.equals("end_city") ? Level.END : overworld ? Level.OVERWORLD : Level.NETHER)) {
			return false;
		}
		if (overworld && m.getY() > 50) {
			return false; // both generate underground; a stone brick house on the surface isn't one
		}
		Predicate<String> part = structure.equals("end_city") ? id -> id.contains("purpur") || id.contains("end_stone_brick")
			: structure.equals("stronghold") ? id -> id.contains("stone_brick") && !id.contains("end_stone") && !id.contains("deepslate")
			: structure.equals("trial_chambers") ? id -> id.contains("tuff") || id.contains("copper")
			: structure.equals("fortress") ? id -> id.contains("nether_brick")
			: id -> id.contains("polished_blackstone") || id.contains("gilded_blackstone") || id.contains("blackstone_brick");
		// Plain blackstone doesn't count: whole veins of it lie in ordinary Nether rock, and counting it awarded a
		// bastion on a vein (2026-12-02).
		BlockPos under = m.getOnPos();
		int count = 0;
		for (BlockPos p : BlockPos.betweenClosed(under.offset(-5, -5, -5), under.offset(5, 5, 5))) {
			if (part.test(id(level, p)) && !Memory.placedByUs(p)) {
				count++;
			}
		}
		if (Boolean.getBoolean("mc2p.dev") && System.currentTimeMillis() % 3000 < 60) {
			Mc2pClient.LOG.info(String.format(java.util.Locale.ROOT, "structures: %s check at %s, on %s, %d matching within 5, biome %s", structure,
				m.blockPosition().toShortString(), id(level, under), count, level.getBiome(m.blockPosition()).unwrapKey().map(k -> k.identifier().getPath()).orElse("?")));
		}
		return part.test(id(level, under)) && !Memory.placedByUs(under) && count > 40;
	}

	private static String id(net.minecraft.client.multiplayer.ClientLevel level, BlockPos p) {
		return BuiltInRegistries.BLOCK.getKey(level.getBlockState(p).getBlock()).getPath();
	}
}
