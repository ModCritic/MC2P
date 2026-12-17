package mc2p.mixin;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A living entity's hurt and death sounds and their volume, for SoundSim (the getters are protected), and its flags. */
@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {
	@Invoker("getHurtSound")
	@Nullable SoundEvent mc2p$hurtSound(DamageSource source);

	@Invoker("getDeathSound")
	@Nullable SoundEvent mc2p$deathSound();

	@Invoker("getSoundVolume")
	float mc2p$soundVolume();

	/** Bit 4 is the Riptide spin (isAutoSpinAttack), which the renderer draws; Riptide sets it on the client's copy. */
	@Invoker("setLivingEntityFlag")
	void mc2p$setLivingEntityFlag(int flag, boolean value);
}
