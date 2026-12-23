package mc2p.mixin;

import java.util.concurrent.atomic.AtomicReference;
import mc2p.hub.MeshAge;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps track of how old the drawn mesh of a section is (MeshAge), and never lets an older mesh replace a newer one.
 *
 * Finished meshes wait in a hash map for the end of a frame (UberGpuBuffer.stagedAllocations), and the upload goes through
 * it in hash order; an empty mesh skips the wait altogether. So when a section changes in two frames running, the first
 * change's mesh can arrive after the second's, and the section keeps showing blocks that are gone until something else in
 * it changes (read in the 26.4 source, 2026-12-24).
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin implements MeshAge {
	/** Just before the newest compile task was made, and the same for the mesh that's drawn (Util.getNanos). */
	@Unique
	private volatile long mc2p$asked;
	@Unique
	private volatile long mc2p$drawn;

	@Shadow
	public abstract boolean hasCompileTaskScheduled();

	@Override
	public boolean mc2p$waiting() {
		return hasCompileTaskScheduled() || mc2p$drawn < mc2p$asked;
	}

	@Inject(method = "createCompileTask", at = @At("HEAD"))
	private void mc2p$ask(CallbackInfoReturnable<?> cir) {
		mc2p$asked = Util.getNanos();
	}

	/** Moved to another place in the grid, or cleared: nothing made before this belongs here. */
	@Inject(method = "reset", at = @At("HEAD"))
	private void mc2p$forget(CallbackInfo ci) {
		mc2p$asked = mc2p$drawn = Util.getNanos();
	}

	/**
	 * Vanilla's callers release the mesh this returns, the one replaced: for a mesh that came in too late, that's the mesh
	 * itself. The check and the swap are one step, since an empty mesh comes from a compile thread at any time (checked
	 * first and swapped after, a section still kept its old blocks once in 44 changes, 2026-12-24). An empty mesh is one shared
	 * object with no time of its own: it answers what was asked by now.
	 */
	@Redirect(method = "setSectionMesh", at = @At(value = "INVOKE",
		target = "Ljava/util/concurrent/atomic/AtomicReference;getAndSet(Ljava/lang/Object;)Ljava/lang/Object;"))
	private Object mc2p$keepNewer(AtomicReference<Object> drawn, Object mesh) {
		synchronized (drawn) {
			long asked = mesh instanceof CompiledSectionMesh made ? ((CompiledSectionMeshAccessor) made).mc2p$askedAt() : mc2p$asked;
			if (asked < mc2p$drawn) {
				MeshAge.LATE.incrementAndGet();
				if (MeshAge.Dev.keepOrder) {
					return mesh;
				}
			}
			mc2p$drawn = asked;
			return drawn.getAndSet(mesh);
		}
	}
}
