package mc2p.mixin;

import net.minecraft.world.entity.AgeableMob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Whether a kind of mob has a baby form (protected in AgeableMob; Frog, Parrot, CamelHusk and ZombieNautilus say no).
 * Those save no Age tag at all (AgeableMob.addAdditionalSaveData), so MobUses tests them for InLove alone.
 */
@Mixin(AgeableMob.class)
public interface AgeableMobAccessor {
	@Invoker("canBeABaby")
	boolean mc2p$canBeABaby();
}
