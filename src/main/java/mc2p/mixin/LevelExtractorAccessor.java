package mc2p.mixin;

import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelExtractor.class)
public interface LevelExtractorAccessor {
	/** LevelExtractor only re-culls sections when rotation changes; NaN never equals anything, so this forces it. */
	@Accessor("prevCamRotX")
	void mc2p$setPrevCamRotX(double value);
}
