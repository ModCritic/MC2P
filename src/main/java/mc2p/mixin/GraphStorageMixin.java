package mc2p.mixin;

import net.minecraft.client.renderer.ViewArea;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * A capture's graph centers its octree on the mannequin's eyes (mc2p.hub.CaptureCull, 2026-12-16). The octree's order is
 * the draw order, and translucent blocks need it from the right camera.
 */
@Mixin(targets = "net.minecraft.client.renderer.SectionOcclusionGraph$GraphStorage")
public class GraphStorageMixin {
	@Redirect(method = "<init>", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ViewArea;getCameraSectionPos()Lnet/minecraft/core/SectionPos;"))
	private SectionPos mc2p$octreeCenter(ViewArea viewArea) {
		SectionPos center = mc2p.hub.CaptureCull.center();
		return center != null ? center : viewArea.getCameraSectionPos();
	}
}
