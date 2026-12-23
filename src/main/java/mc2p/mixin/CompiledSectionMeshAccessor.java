package mc2p.mixin;

import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CompiledSectionMesh.class)
public interface CompiledSectionMeshAccessor {
	/** When the task that made this mesh was created (Util.getNanos). */
	@Accessor("compileTaskStartTimeNs")
	long mc2p$askedAt();
}
