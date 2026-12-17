package mc2p.mixin;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** For a capture's own occlusion graph (mc2p.hub.CaptureCull). */
@Mixin(SectionOcclusionGraph.class)
public interface SectionOcclusionGraphAccessor {
	@Accessor("currentGraph")
	AtomicReference<Object> mc2p$currentGraph();

	@Accessor("needsFrustumUpdate")
	AtomicBoolean mc2p$needsFrustumUpdate();

	@Accessor("emptySections")
	LongOpenHashSet mc2p$emptySections();

	@Accessor("loadedChunks")
	LongOpenHashSet mc2p$loadedChunks();
}
