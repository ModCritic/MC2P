package mc2p.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The spyglass's zoom in the mannequin's view. Camera.tickFov takes the FOV modifier from the camera entity only when
 * it's a client player (AbstractClientPlayer.getFieldOfViewModifier: 0.1 while scoping in first person), and the
 * mannequin isn't one. So while it looks through a spyglass, and for the look right after (Uses.zoomed), the camera's
 * FOV is cut the same way whenever the mannequin is the camera: Claude's captures, and watch mode.
 */
@Mixin(Camera.class)
public abstract class CameraMixin {
	@Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
	private void mc2p$spyglassZoom(float partialTicks, CallbackInfoReturnable<Float> cir) {
		if (mc2p.hub.Hub.zoomed()) {
			cir.setReturnValue(cir.getReturnValueF() * 0.1f);
		}
	}
}
