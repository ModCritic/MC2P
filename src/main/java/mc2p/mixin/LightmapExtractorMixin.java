package mc2p.mixin;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The lightmap takes Darkness, Night Vision and Conduit Power's water vision from the local player whoever the camera
 * is (LightmapRenderStateExtractor.extract). While the camera is the mannequin, Sight puts the mannequin's own in
 * their place. A Sight hook also forces the update for a capture frame (the extractor redoes it once a tick).
 */
@Mixin(LightmapRenderStateExtractor.class)
public abstract class LightmapExtractorMixin implements mc2p.hub.LightmapNeedsUpdate {
	@Shadow
	private boolean needsUpdate;

	@Inject(method = "extract", at = @At("TAIL"))
	private void mc2p$mannequinsOwnEffects(LightmapRenderState renderState, float partialTicks, CallbackInfo ci) {
		if (renderState.needsUpdate) {
			mc2p.hub.Hub.lightmap(renderState, partialTicks);
		}
	}

	@Override
	public void mc2p$needsUpdate() {
		this.needsUpdate = true;
	}
}
