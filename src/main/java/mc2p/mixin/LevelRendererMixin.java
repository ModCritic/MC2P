package mc2p.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** A capture's frame leaves the player's section bookkeeping alone (mc2p.hub.CaptureCull, 2026-12-16). */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
	/** The view grid stays centered on the player: moving it to the mannequin reset meshes at the far edge of the player's view. */
	@Redirect(method = "repositionCamera", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ViewArea;repositionCamera(Lnet/minecraft/core/SectionPos;)Z"))
	private boolean mc2p$keepGridCenter(ViewArea viewArea, SectionPos cameraSectionPos) {
		return !mc2p.hub.CaptureCull.active && viewArea.repositionCamera(cameraSectionPos);
	}

	/**
	 * Only the chunk loads the capture's extract collected reach the graph. A rebuild started here from the mannequin's
	 * camera would finish later on a background thread and replace the player's graph.
	 */
	@Redirect(method = "render", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;update(Lnet/minecraft/client/renderer/state/level/CameraRenderState;ILnet/minecraft/client/renderer/state/level/ChunkLoadingRenderState;)V"))
	private void mc2p$updateGraph(SectionOcclusionGraph graph, CameraRenderState camera, int fov, ChunkLoadingRenderState chunks) {
		if (mc2p.hub.CaptureCull.active) {
			graph.updateLoadedChunks(chunks.addedLoadedChunks, chunks.removedLoadedChunks);
			graph.updateEmptySections(chunks.addedEmptySections, chunks.removedEmptySections);
		} else {
			graph.update(camera, fov, chunks);
		}
	}
}
