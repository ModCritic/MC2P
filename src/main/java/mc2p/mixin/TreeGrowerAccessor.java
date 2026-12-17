package mc2p.mixin;

import net.minecraft.resources.ResourceKey;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.level.block.grower.TreeGrower;
import net.minecraft.world.level.levelgen.feature.Feature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads which trees a sapling can grow into, so bone meal picks the same one vanilla would. */
@Mixin(TreeGrower.class)
public interface TreeGrowerAccessor {
	@Accessor("trees")
	WeightedList<ResourceKey<Feature>> mc2p$trees();

	@Accessor("megaTrees")
	WeightedList<ResourceKey<Feature>> mc2p$megaTrees();

	@Accessor("flowerTrees")
	WeightedList<ResourceKey<Feature>> mc2p$flowerTrees();
}
