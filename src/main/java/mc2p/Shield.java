package mc2p;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlocksAttacks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * A raised shield. Only code can make an entity block
 * (LivingEntity.startUsingItem), so the mod blocks ahead of the server: while the shield has been up for its block
 * delay (5 ticks), an arrow that will reach the mannequin within 3 ticks from within 90 degrees of where it faces
 * (LivingEntity.applyItemBlocking) is stopped at the shield and sent back at a tenth of its speed, as vanilla's
 * blocked arrow bounces (ProjectileDeflection.REVERSE at 0.2). The shield's block sound plays and it takes vanilla's
 * wear for the damage it stopped. Piercing arrows go through shields, as in vanilla. Melee hits aren't blocked yet.
 */
final class Shield {
	private static @Nullable ItemStack raised;
	private static int heldTicks;
	private static final Set<UUID> BLOCKED = new HashSet<>();

	private Shield() {}

	private static long raisedMs;

	/** Each tick of the hold. A chain cut off mid-hold stops calling it, which lowers the shield (tick). */
	static void raise(ItemStack shield, int ticks) {
		raised = shield;
		heldTicks = ticks;
		raisedMs = System.currentTimeMillis();
	}

	static void lower() {
		raised = null;
		heldTicks = 0;
	}

	static void tick(Minecraft mc) {
		Mannequin m = Avatar.entity();
		if (raised != null && System.currentTimeMillis() - raisedMs > 200) {
			lower();
		}
		if (raised == null || m == null || mc.level == null) {
			return;
		}
		BlocksAttacks blocks = raised.get(DataComponents.BLOCKS_ATTACKS);
		if (blocks == null || heldTicks < blocks.blockDelayTicks()) {
			return;
		}
		AABB body = m.getBoundingBox().inflate(0.3);
		for (AbstractArrow a : mc.level.getEntitiesOfClass(AbstractArrow.class, m.getBoundingBox().inflate(12),
				x -> x.isAlive() && x.getPierceLevel() == 0 && !BLOCKED.contains(x.getUUID()) && !Uses.ours(x))) {
			Vec3 v = a.getDeltaMovement();
			if (v.lengthSqr() < 0.01) {
				continue; // stuck or spent
			}
			Vec3 from = a.position(), to = from.add(v.scale(3));
			var hit = body.contains(from) ? java.util.Optional.of(from) : body.clip(from, to);
			if (hit.isEmpty()) {
				continue;
			}
			// The angle from where the mannequin faces to where the arrow is, flat (LivingEntity.applyItemBlocking).
			Vec3 to2 = hit.get().subtract(m.position());
			Vec3 flat = new Vec3(to2.x, 0, to2.z).normalize();
			float yaw = Motor.yaw() * Mth.DEG_TO_RAD;
			Vec3 view = new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw));
			if (Math.acos(Math.clamp(flat.dot(view), -1, 1)) > Math.PI / 2) {
				continue; // from the side or behind: the shield doesn't cover it
			}
			BLOCKED.add(a.getUUID());
			Vec3 stop = hit.get().subtract(v.normalize().scale(0.2));
			Vec3 back = v.scale(-0.1);
			Avatar.send(String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", a.getUUID(), stop.x, stop.y, stop.z));
			Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", a.getUUID(), back.x, back.y, back.z));
			blocks.blockSound().ifPresent(s -> Avatar.send(String.format(Locale.ROOT, "playsound %s player @a %.2f %.2f %.2f 1 %.2f",
				s.value().location(), m.getX(), m.getY(), m.getZ(), 0.8f + (float) Math.random() * 0.4f)));
			// AbstractArrow.onHitEntity's damage: speed times 2, rounded up (a crit's bonus isn't known here).
			float damage = Mth.ceil(v.length() * 2.0);
			int wear = blocks.itemDamage().apply(damage);
			if (wear > 0 && !Actions.creative()) {
				Inventory.damageHeld(wear, mc.level);
			}
			Advancements.blocked(mc.level.damageSources().arrow(a, a.getOwner()), damage);
			Events.add("your shield stopped an arrow", null);
		}
		if (BLOCKED.size() > 64) {
			BLOCKED.clear();
		}
	}
}
