package mc2p.mixin;

import net.minecraft.client.renderer.WeatherEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leaves rain and snow out of the watcher's check frames, where they read as the view changing. */
@Mixin(WeatherEffectRenderer.class)
public abstract class WeatherEffectRendererMixin {
	@Inject(method = "render", at = @At("HEAD"), cancellable = true) // 26.4: one render(state, pass, OitStage) draws both passes
	private void mc2p$skipWeatherInChecks(CallbackInfo ci) {
		if (mc2p.hub.Hub.capturing() && mc2p.hub.Hub.noWeather()) {
			ci.cancel();
		}
	}
}
