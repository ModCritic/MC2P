package mc2p.mixin;

import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelExtractor.class)
public class LevelExtractorMixin {
	/**
	 * A capture's extract leaves the dirty-section ring centered on the player (mc2p.hub.CaptureCull, 2026-12-16): every
	 * cell it moves is marked dirty (SectionUpdateTracker.SectionDirtyState.setSectionNode), twice per capture.
	 */
	@Redirect(method = "extract", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/SectionUpdateTracker;repositionCamera(Lnet/minecraft/core/SectionPos;)V"))
	private void mc2p$keepTrackerCenter(SectionUpdateTracker tracker, SectionPos cameraSectionPos) {
		if (!mc2p.hub.CaptureCull.active) {
			tracker.repositionCamera(cameraSectionPos);
		}
	}
}
