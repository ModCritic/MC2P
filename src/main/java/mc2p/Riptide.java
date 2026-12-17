package mc2p;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * A Riptide trident let go after drawing it back (TridentItem.releaseUsing, TridentItem.java:61-107): in water or rain
 * and not riding, the trident takes 1 wear and stays in hand, and the thrower is pushed along where it looks at the
 * enchantment's strength (riptide.json trident_spin_attack_strength: 1.5 + 0.75 a level past the first); standing on
 * the ground it's first moved 1.2 up. Then 20 ticks of spin attack (LivingEntity.startAutoSpinAttack(20, 8)): the
 * first living thing it touches takes a hit of base damage 8 as a swing would deal it (Player.attack with
 * autoSpinAttackDmg), and the push turns around at 0.2 (checkAutoSpinAttack). Out of water and rain nothing happens,
 * as for a player.
 * The spin's look is a synced entity flag (LivingEntity flags bit 4, isAutoSpinAttack) that only the server sets, and a
 * mannequin's pose can't be spin_attack (Mannequin.VALID_POSES), so the flag is set on this client's copy for the 20
 * ticks: the renderer turns the body along the flight and spins it, with the riptide swirl (SpinAttackEffectLayer), on
 * this screen. Other players on a server see the mannequin fly without it.
 */
final class Riptide {
	private static int spinTicks;
	private static AABB lastBox;

	private Riptide() {}

	static String launch(Mannequin m, ClientLevel level, ItemStack trident, boolean creative) {
		int lv = Hands.enchantLevel(level, Enchantments.RIPTIDE, trident);
		if (!m.isInWaterOrRain() || m.isPassenger()) {
			return "nothing happened: Riptide only launches you in water or rain, and not while riding";
		}
		if (!creative) {
			Inventory.damageHeld(1, level); // hurtWithoutBreaking: one about to break was refused before the draw
		}
		float strength = 1.5f + 0.75f * (lv - 1);
		float yRot = Motor.yaw() * Mth.DEG_TO_RAD, xRot = Motor.pitch() * Mth.DEG_TO_RAD;
		float xd = -Mth.sin(yRot) * Mth.cos(xRot), yd = -Mth.sin(xRot), zd = Mth.cos(yRot) * Mth.cos(xRot);
		float dist = Mth.sqrt(xd * xd + yd * yd + zd * zd);
		xd *= strength / dist;
		yd *= strength / dist;
		zd *= strength / dist;
		if (m.onGround()) {
			// player.move(MoverType.SELF, 0 1.2 0): as far up as the blocks above let it.
			Vec3 up = Entity.collideBoundingBox(m, new Vec3(0, 1.1999999, 0), m.getBoundingBox().move(Motor.serverPos(m).subtract(m.position())), level, java.util.List.of());
			if (up.y > 0) {
				Avatar.send(String.format(Locale.ROOT, "tp %s ~ ~%.4f ~", m.getUUID(), up.y));
			}
		}
		Motor.push(xd, yd, zd);
		spinTicks = 20;
		lastBox = null;
		spinLook(m, true);
		Vec3 at = Motor.serverPos(m);
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.trident.riptide_%d player @a %.2f %.2f %.2f", Math.min(lv, 3), at.x, at.y, at.z));
		return String.format(Locale.ROOT, "Riptide launched you along your look (strength %.2f)", strength);
	}

	private static void spinLook(Mannequin m, boolean on) {
		((mc2p.mixin.LivingEntityAccessor) m).mc2p$setLivingEntityFlag(4, on);
	}

	/** Every tick while spinning: LivingEntity.checkAutoSpinAttack over the box swept since the last tick. */
	static void tick(Mannequin m, ClientLevel level) {
		if (spinTicks <= 0) {
			return;
		}
		spinTicks--;
		spinLook(m, spinTicks > 0); // set again every tick: an entity data update from the server would clear it
		AABB box = m.getBoundingBox().move(Motor.serverPos(m).subtract(m.position()));
		AABB swept = lastBox == null ? box : box.minmax(lastBox);
		lastBox = box;
		for (Entity e : level.getEntities(m, swept, x -> x instanceof LivingEntity && x.isAlive() && !x.isSpectator() && x != Minecraft.getInstance().player)) {
			String r = Hands.spinHit(m, level, e);
			spinTicks = 0;
			spinLook(m, false);
			Motor.scaleVelocity(-0.2);
			Events.add("the Riptide spin " + r, null);
			return;
		}
	}
}
