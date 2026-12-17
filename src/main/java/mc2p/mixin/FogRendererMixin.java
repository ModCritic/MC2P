package mc2p.mixin;

import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Under water the fog color brightens by the local player's water vision, and by a full 1 for any other camera
 * (FogRenderer.computeFogColor: `brightenFactor = 1.0F`, the method's third 1.0F constant, checked with javap on the
 * 26.4 jar). While the camera is the mannequin, Sight gives its own water vision instead.
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
	@ModifyConstant(method = "computeFogColor", constant = @Constant(floatValue = 1.0F, ordinal = 2))
	private float mc2p$mannequinsWaterVision(float full) {
		return mc2p.hub.Hub.waterFogBrighten(full);
	}
}
