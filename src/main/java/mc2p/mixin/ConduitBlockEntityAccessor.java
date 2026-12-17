package mc2p.mixin;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * A conduit's frame blocks, which its client tick keeps up to date too (ConduitBlockEntity.clientTick runs updateShape
 * every 40 ticks): 16 or more make it active, and frames / 7 x 16 is its range (Effects).
 */
@Mixin(ConduitBlockEntity.class)
public interface ConduitBlockEntityAccessor {
	@Accessor("effectBlocks")
	List<BlockPos> mc2p$effectBlocks();
}
