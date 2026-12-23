package mc2p.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.decoration.Mannequin;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The line under a mannequin's name (synced, unlike its tags): "(MC)2P" on the ones this mod summoned. */
@Mixin(Mannequin.class)
public interface MannequinAccessor {
	@Invoker("getDescription")
	@Nullable Component mc2p$description();
}
