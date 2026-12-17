package mc2p.mixin;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
	@org.spongepowered.asm.mixin.Shadow
	@org.spongepowered.asm.mixin.Final
	private com.mojang.blaze3d.pipeline.RenderTarget mainRenderTarget;

	/**
	 * The first-person hand and the underwater/fire/in-block overlays are extracted from the local
	 * player whoever the camera is. While the camera is the mannequin (a capture, or watch mode),
	 * drop them so the view shows what the mannequin sees and not the player's arm.
	 */
	@Inject(method = "extract", at = @At("TAIL"))
	private void mc2p$hidePlayerHandFromMannequinView(CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		if (mc2p.hub.Hub.cameraAgent() != null) {
			var state = ((GameRenderer) (Object) this).gameRenderState().levelRenderState;
			state.playerRenderState.reset();
			mc2p.hub.Hub.nausea(state.playerRenderState, state.worldPartialTicks); // the mannequin's own Nausea warps its view
		}
	}

	/**
	 * render3dHud clears the main depth buffer before drawing the hand. During a capture there is no
	 * hand to draw and the depth is what Claude's block list is built from, so the clear is skipped;
	 * every normal frame clears as usual. Since 26.4, with a post effect on (spectating a creeper, spider
	 * or enderman), it clears a separate hud3DTarget instead and merges that into the main depth
	 * afterwards (GameRenderer.render3dHud, integrate3DHudDepth): that clear must still happen, or the
	 * player's last hand depth would be merged into the capture. Only the main depth's clear is skipped.
	 */
	@Redirect(
		method = "render3dHud",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearDepthTexture(Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"
		)
	)
	private void mc2p$keepDepthDuringCapture(CommandEncoder encoder, GpuTexture texture, double value) {
		if (!mc2p.hub.Hub.capturing() || texture != this.mainRenderTarget.getDepthTexture()) {
			encoder.clearDepthTexture(texture, value);
		}
	}
}
