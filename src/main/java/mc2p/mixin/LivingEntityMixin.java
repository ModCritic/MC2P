package mc2p.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The server tells clients what hurt an entity (ClientboundDamageEventPacket); keep it for the mannequin's damage events. */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
	@Inject(method = "handleDamageEvent", at = @At("HEAD"))
	private void mc2p$noteDamage(DamageSource source, CallbackInfo ci) {
		mc2p.hub.Hub.onDamageEvent((LivingEntity) (Object) this, source);
	}

}
