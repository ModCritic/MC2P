package mc2p;

import java.util.Locale;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Elytra gliding (since 2026-12-08). Most of it is the server's own, since a mob can glide in vanilla.
 * The glide is the shared flag 7, which LivingEntity reads from the FallFlying tag (LivingEntity.java:820). Each tick
 * the server's LivingEntity.travelFallFlying glides it along its rotation, which Motor sends. updateFallFlying ends the
 * glide on the ground, riding, levitating, or without a glider that has a use left (LivingEntity.java:3180-3211). What
 * the mod adds is a player's part:
 * - starting: Player.tryToStartFallFlying, jump pressed in the air, not flying, not in water;
 * - wear on the mod's own copy of the elytra, 1 every 20 ticks of gliding as the server wears its copy (the server's
 *   copy is replaced from storage whenever the equipment is refreshed);
 * - a firework while gliding: FireworkRocketEntity pushes the entity it's attached to every tick of its life
 *   (FireworkRocketEntity.java:128-136), for 10 x (1 + flight duration) + 0-5 + 0-6 ticks.
 * Motor leaves the motion alone while the mannequin glides.
 */
final class Glide {
	private static int glideTicks;
	private static int boostTicks;
	/** The server position over the last 4 ticks, oldest first. */
	private static final Vec3[] PAST = new Vec3[4];
	/** During a boost, the motion the server has after the last push and its glide; null when not boosting. */
	private static @org.jspecify.annotations.Nullable Vec3 boostV;

	private Glide() {}

	/** [glide]: jump in the air with an elytra on. */
	static String start(Mannequin m) {
		if (m.isFallFlying()) {
			return "already gliding";
		}
		if (Motor.flying()) {
			return "you can't glide while flying ([stopFlying] first)";
		}
		if (m.onGround()) {
			return "you glide from the air: jump or drop first";
		}
		if (m.isInWater() || m.isPassenger() || Travel.hasEffect("minecraft:levitation")) {
			return "you can't glide in water, riding or levitating";
		}
		ItemStack chest = Inventory.get(38);
		if (!chest.has(DataComponents.GLIDER) || chest.nextDamageWillBreak()) {
			return "wear an elytra with some durability left to glide";
		}
		glideTicks = 0;
		Avatar.send("data merge entity " + m.getUUID() + " {FallFlying:1b}");
		return "gliding: it goes where you look (pitch down to speed up, up to climb and slow)";
	}

	/** Uses.start: a firework rocket used while gliding boosts instead of flying off. Null when it doesn't apply. */
	static String rocket(Mannequin m, ItemStack held, boolean creative) {
		if (!held.is(Items.FIREWORK_ROCKET) || !m.isFallFlying()) {
			return null;
		}
		var fw = held.get(DataComponents.FIREWORKS);
		int flight = 1 + (fw != null ? fw.flightDuration() : 0);
		boostTicks = 10 * flight + m.getRandom().nextInt(6) + m.getRandom().nextInt(7);
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.firework_rocket.launch ambient @a %.2f %.2f %.2f 3 1", m.getX(), m.getY(), m.getZ()));
		return String.format(Locale.ROOT, "fired a rocket: a boost for %.1f s", boostTicks / 20.0);
	}

	/** Every tick from Motor: true while gliding (Motor then sends no motion of its own). */
	static boolean tick(Mannequin m, ClientLevel level) {
		Vec3 pos = Motor.serverPos(m);
		Vec3 old = PAST[0];
		System.arraycopy(PAST, 1, PAST, 0, PAST.length - 1);
		PAST[PAST.length - 1] = pos;
		if (!m.isFallFlying()) {
			glideTicks = 0;
			boostTicks = 0;
			boostV = null;
			return false;
		}
		if (++glideTicks % 20 == 0 && !Actions.creative()) {
			ItemStack chest = Inventory.get(38);
			// Gliding stops at the last point of durability rather than breaking the elytra (canGlideUsing).
			if (chest.has(DataComponents.GLIDER) && chest.getDamageValue() + 2 < chest.getMaxDamage()) {
				Inventory.damageWorn(38, 1, level);
			}
		}
		if (boostTicks > 0) {
			boostTicks--;
			if (boostV == null) {
				// The speed when the rocket fires, from positions 4 ticks apart: the server sends a position every 2
				// ticks, with jitter, so one tick's change reads 0 or double. Reading every tick made the boost
				// anywhere from 22 to 44 blocks a second from one launch to the next (2026-12-08).
				boostV = old == null ? Vec3.ZERO : pos.subtract(old).scale(1.0 / PAST.length);
			}
			Vec3 look = Hands.look();
			Vec3 v = boostV;
			Vec3 nv = v.add(look.x * 0.1 + (look.x * 1.5 - v.x) * 0.5, look.y * 0.1 + (look.y * 1.5 - v.y) * 0.5,
				look.z * 0.1 + (look.z * 1.5 - v.z) * 0.5);
			Avatar.send("data merge entity " + m.getUUID() + " {Motion:[" + Avatar.fmt(nv.x) + "d," + Avatar.fmt(nv.y) + "d," + Avatar.fmt(nv.z) + "d]}");
			double gravity = nv.y <= 0 && Travel.hasEffect("minecraft:slow_falling") ? 0.01 : 0.08; // getEffectiveGravity
			boostV = boostTicks > 0 ? glidePhysics(nv, look, gravity) : null;
		}
		return true;
	}

	/**
	 * What the server's glide does to a motion in one tick (LivingEntity.updateFallFlyingMovement, LivingEntity.java:2587),
	 * so the next push starts from the motion the server will have, as the rocket's does (FireworkRocketEntity.java:133).
	 */
	private static Vec3 glidePhysics(Vec3 movement, Vec3 look, double gravity) {
		double lean = Math.asin(Math.clamp(-look.y, -1.0, 1.0)); // the pitch in radians: look.y is -sin(pitch)
		double lookHor = Math.sqrt(look.x * look.x + look.z * look.z);
		double moveHor = movement.horizontalDistance();
		double lift = Mth.square(Math.cos(lean));
		movement = movement.add(0.0, gravity * (-1.0 + lift * 0.75), 0.0);
		if (movement.y < 0.0 && lookHor > 0.0) {
			double convert = movement.y * -0.1 * lift;
			movement = movement.add(look.x * convert / lookHor, convert, look.z * convert / lookHor);
		}
		if (lean < 0.0 && lookHor > 0.0) {
			double convert = moveHor * -Math.sin(lean) * 0.04;
			movement = movement.add(-look.x * convert / lookHor, convert * 3.2, -look.z * convert / lookHor);
		}
		if (lookHor > 0.0) {
			movement = movement.add((look.x / lookHor * moveHor - movement.x) * 0.1, 0.0, (look.z / lookHor * moveHor - movement.z) * 0.1);
		}
		return movement.multiply(0.99, 0.98, 0.99);
	}
}
