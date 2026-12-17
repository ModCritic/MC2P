package mc2p.mixin;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Mob;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * A mob's idle sound, for SoundSim (the getter is protected). Its own file because an invoker only finds
 * methods its target class declares, and Mob declares this one, not LivingEntity.
 */
@Mixin(Mob.class)
public interface MobAccessor {
	@Invoker("getAmbientSound")
	@Nullable SoundEvent mc2p$ambientSound();

	/** The XP a kill by a player would drop before gear (Mob.getBaseExperienceReward), for Xp.onKill. */
	@org.spongepowered.asm.mixin.gen.Accessor("xpReward")
	int mc2p$xpReward();
}
