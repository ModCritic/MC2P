package mc2p.mixin;

import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
	@Accessor("globalSettingsUniform")
	GlobalSettingsUniform mc2p$globalSettings();

	@Accessor("lightmap")
	Lightmap mc2p$lightmap();

	@Accessor("lightmapRenderStateExtractor")
	LightmapRenderStateExtractor mc2p$lightmapExtractor();

	@Accessor("fogRenderer")
	net.minecraft.client.renderer.fog.FogRenderer mc2p$fogRenderer();
}
