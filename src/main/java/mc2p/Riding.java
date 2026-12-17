package mc2p;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ItemSteerable;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Riding, with vanilla's player rules copied.
 *
 * `/ride` seats the mannequin, but only a player steers: a boat or a pig or strider is controlled by its first passenger
 * when that's a Player (AbstractBoat.getControllingPassenger, Pig/Strider.getControllingPassenger), and the player's own
 * client moves it. So the mod moves the vehicle the way Motor moves the mannequin: each tick it writes the Motion that
 * vanilla's ridden movement would give, and the server does the rest of the physics.
 *
 * - Pigs and striders (with a carrot or warped fungus on a stick in either hand): Mob.travelRidden. They walk forward
 *   all the time, where the rider looks, at getRiddenSpeed (strider: movement speed x 0.55, x 0.35 out of lava; pig
 *   x 0.225; both times the boost). While the mod steers one, a movement speed modifier of x0 keeps the mob's own AI
 *   from walking it somewhere else.
 * - Boats: AbstractBoat.controlBoat with the mannequin's W/A/S/D. The server floats and moves a boat without a player
 *   at the controls by its Motion (AbstractBoat.tick), so only the paddling is added.
 * - [use] with the stick while riding boosts like FoodOnAStickItem.use and wears the stick (1 for warped, 7 for carrot).
 * - Getting off: [sneak], as the sneak key does.
 * - Triggers: started_riding whenever the vehicle gains a rider (Entity.startRiding fires it for every player already on
 *   board), ride_entity_in_lava like ServerPlayer.trackEnteredOrExitedLavaOnVehicle.
 */
final class Riding {
	private static final RandomSource RAND = RandomSource.create();
	/** The modifier that stops a steered mob's own walking (removed when the mod stops steering it). */
	private static final Identifier STEERED = Identifier.fromNamespaceAndPath("mc2p", "steered");

	private static @Nullable Entity vehicle;
	private static final Set<UUID> ABOARD = new HashSet<>();
	private static boolean dismountSent;
	/** The mob whose walking the mod switched off, to switch it back on. */
	private static @Nullable UUID steeredMob;
	/** Our estimate of the vehicle's stored horizontal velocity after its last server tick (as Motor's vx, vz). */
	private static double svx, svz;
	private static float boatYaw, boatTurn;
	private static boolean boosting;
	private static int boostTime, boostTotal;
	private static @Nullable Vec3 enteredLava;

	private Riding() {}

	static boolean riding() {
		Mannequin m = Avatar.entity();
		return m != null && m.isPassenger();
	}

	// ---- getting on ----

	/**
	 * Uses.start: right click on an entity. The vehicle's own answer to a player (Boat/Minecart.interact,
	 * Pig/Strider.mobInteract): a free seat and not sneaking. Null when this isn't something to get on.
	 */
	static @Nullable String mount(Mannequin m, Entity target, ItemStack held) {
		return mount(m, target, held, false);
	}

	/** The nautilus asks after the held item's own use (MobUses), so Uses.start asks again with afterItem set. */
	static @Nullable String mount(Mannequin m, Entity target, ItemStack held, boolean afterItem) {
		if (Motor.sneak || m.isPassenger() || afterItem != target instanceof net.minecraft.world.entity.animal.nautilus.AbstractNautilus) {
			return null;
		}
		boolean seat;
		if (target instanceof AbstractBoat boat) {
			seat = boat.getPassengers().size() < (boat instanceof net.minecraft.world.entity.vehicle.boat.AbstractChestBoat ? 1 : 2);
		} else if (target instanceof Minecart cart) {
			seat = !cart.isVehicle();
		} else if (target instanceof Pig || target instanceof Strider) {
			Mob mob = (Mob) target;
			// Pig/Strider.mobInteract: food in hand feeds it instead; saddled, nobody on it already.
			if (((net.minecraft.world.entity.animal.Animal) mob).isFood(held) || !mob.isSaddled()) {
				return null;
			}
			seat = !mob.isVehicle();
		} else if (target instanceof net.minecraft.world.entity.animal.nautilus.AbstractNautilus n) {
			// AbstractNautilus.mobInteract: a tamed grown one, after its food and item uses (MobUses), carries you.
			if (!n.isTame() || n.isBaby() || n.isFood(held)) {
				return null;
			}
			seat = !n.isVehicle();
		} else {
			return null;
		}
		if (!seat) {
			return "there's no room on the " + Body.who(target);
		}
		// RideCommand forces the mount (startRiding(vehicle, true, true)), so the seat check above is ours to make.
		Avatar.send("ride " + m.getUUID() + " mount " + target.getUUID());
		return "got on the " + Body.who(target);
	}

	// ---- each tick ----

	/** Motor.tick, after turning: true while the mannequin rides, and then Motor leaves walking alone. */
	static boolean tick(Mannequin m) {
		Entity now = m.getVehicle();
		ClientLevel level = Minecraft.getInstance().level;
		if (now != vehicle) {
			if (vehicle != null) {
				stopSteering();
				Events.add("you got off the " + Body.who(vehicle), null);
			}
			vehicle = now;
			ABOARD.clear();
			svx = svz = 0;
			boatTurn = 0;
			boosting = false;
			enteredLava = null;
			dismountSent = false;
			if (now != null) {
				boatYaw = now.getYRot();
				Events.add("you're riding the " + Body.who(now) + (now instanceof Pig || now instanceof Strider
					? " (it goes where you look while you hold a " + (now instanceof Pig ? "carrot" : "warped fungus") + " on a stick; [use] it for a burst of speed)"
					: now instanceof AbstractBoat ? " (forward, back, left and right paddle it)" : "") + "; [sneak] gets off", null);
			}
		}
		if (now == null || level == null) {
			return false;
		}
		// Entity.startRiding: everyone aboard hears started_riding when anyone gets on, the mannequin included.
		Set<UUID> aboard = new HashSet<>();
		now.getRootVehicle().getIndirectPassengers().forEach(e -> aboard.add(e.getUUID()));
		if (ABOARD.isEmpty() || !ABOARD.containsAll(aboard)) {
			Advancements.startedRiding();
		}
		ABOARD.clear();
		ABOARD.addAll(aboard);

		if (Motor.sneak) {
			if (!dismountSent) {
				Avatar.send("ride " + m.getUUID() + " dismount");
				dismountSent = true;
			}
			return true;
		}

		// ServerPlayer.trackEnteredOrExitedLavaOnVehicle.
		if (now.isInLava()) {
			if (enteredLava == null) {
				enteredLava = m.position();
			} else {
				Advancements.rideInLava(enteredLava);
			}
		} else {
			enteredLava = null;
		}

		if (now instanceof AbstractBoat boat) {
			paddle(boat);
		} else if ((now instanceof Pig || now instanceof Strider) && ((Mob) now).isSaddled() && holdingStick(now)) {
			steer((Mob) now, level);
		} else {
			stopSteering();
		}
		return true;
	}

	private static boolean holdingStick(Entity mob) {
		var stick = mob instanceof Pig ? Items.CARROT_ON_A_STICK : Items.WARPED_FUNGUS_ON_A_STICK;
		return Inventory.held().is(stick) || Inventory.get(Inventory.OFFHAND).is(stick);
	}

	/** Mob.travelRidden for a pig or strider: forward where the rider looks, as LivingEntity.travelInAir moves it. */
	private static void steer(Mob mob, ClientLevel level) {
		String id = mob.getUUID().toString();
		if (!mob.getUUID().equals(steeredMob)) {
			stopSteering();
			Avatar.send("attribute " + id + " minecraft:movement_speed modifier add " + STEERED + " -1 add_multiplied_total");
			steeredMob = mob.getUUID();
		}
		// ItemBasedSteering.tickBoost and boostFactor.
		float boost = 1f;
		if (boosting) {
			if (boostTime++ > boostTotal) {
				boosting = false;
			} else {
				boost = 1f + 1.15f * Mth.sin((float) boostTime / boostTotal * (float) Math.PI);
			}
		}
		double speed = movementSpeed(mob) * (mob instanceof Strider s ? (s.isSuffocating() ? 0.35 : 0.55) : 0.225) * boost;
		float yaw = Motor.yaw();
		boolean onGround = mob.onGround();
		float friction = onGround ? level.getBlockState(BlockPos.containing(mob.getX(), mob.getBoundingBox().minY - 0.5000001, mob.getZ())).getBlock().getFriction() : 1f;
		// getFrictionInfluencedSpeed: on the ground speed x 0.216 / friction^3; in the air the default flying speed.
		double accel = onGround ? speed * (0.21600002 / (friction * friction * friction)) : 0.02;
		double mx = svx - Mth.sin(yaw * Mth.DEG_TO_RAD) * accel;
		double mz = svz + Mth.cos(yaw * Mth.DEG_TO_RAD) * accel;
		Avatar.send("data modify entity " + id + " Motion[0] set value " + Avatar.fmt(mx) + "d");
		Avatar.send("data modify entity " + id + " Motion[2] set value " + Avatar.fmt(mz) + "d");
		// tickRidden: the mob faces where the rider looks, its pitch half the rider's.
		Avatar.send("rotate " + id + " " + Avatar.fmt(yaw) + " " + Avatar.fmt(Motor.pitch() * 0.5f));
		svx = mx * friction * 0.91;
		svz = mz * friction * 0.91;
	}

	/** The mob's movement speed as the server sees it without our x0 (AttributeInstance.calculateValue's order). */
	private static double movementSpeed(Mob mob) {
		AttributeInstance a = mob.getAttribute(Attributes.MOVEMENT_SPEED);
		if (a == null) {
			return 0;
		}
		double v = a.getBaseValue();
		for (AttributeModifier mod : a.getModifiers()) {
			if (mod.operation() == AttributeModifier.Operation.ADD_VALUE && !mod.id().equals(STEERED)) {
				v += mod.amount();
			}
		}
		double base = v;
		for (AttributeModifier mod : a.getModifiers()) {
			if (mod.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_BASE && !mod.id().equals(STEERED)) {
				v += base * mod.amount();
			}
		}
		for (AttributeModifier mod : a.getModifiers()) {
			if (mod.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL && !mod.id().equals(STEERED)) {
				v *= 1 + mod.amount();
			}
		}
		return a.getAttribute().value().sanitizeValue(v);
	}

	private static void stopSteering() {
		if (steeredMob != null) {
			Avatar.send("attribute " + steeredMob + " minecraft:movement_speed modifier remove " + STEERED);
			steeredMob = null;
			svx = svz = 0;
		}
	}

	/**
	 * AbstractBoat.controlBoat with the mannequin's keys. The server's floatBoat multiplies the boat's motion by its
	 * friction before moving it, where the controlling client adds the paddling after; adding acceleration / friction
	 * here comes to the same motion.
	 */
	private static void paddle(AbstractBoat boat) {
		boolean up = Motor.forward, down = Motor.back, left = Motor.left, right = Motor.right;
		float f = boat.isInWater() ? 0.9f : boat.onGround() ? landFriction(boat) : 0.9f;
		if (left) {
			boatTurn--;
		}
		if (right) {
			boatTurn++;
		}
		float accel = 0f;
		if (right != left && !up && !down) {
			accel += 0.005f;
		}
		if (up) {
			accel += 0.04f;
		}
		if (down) {
			accel -= 0.005f;
		}
		String id = boat.getUUID().toString();
		if (Math.abs(boatTurn) > 0.01f) {
			boatYaw += boatTurn;
			Avatar.send("rotate " + id + " " + Avatar.fmt(boatYaw) + " 0");
			Motor.shiftYaw(boatTurn); // AbstractBoat.positionRider turns the passengers with the boat
		}
		if (accel != 0f) {
			double ax = Mth.sin(-boatYaw * Mth.DEG_TO_RAD) * accel / f, az = Mth.cos(boatYaw * Mth.DEG_TO_RAD) * accel / f;
			Avatar.send("data modify entity " + id + " Motion[0] set value " + Avatar.fmt(svx + ax) + "d");
			Avatar.send("data modify entity " + id + " Motion[2] set value " + Avatar.fmt(svz + az) + "d");
			svx = (svx + ax) * f;
			svz = (svz + az) * f;
		} else {
			svx *= f;
			svz *= f;
		}
		boatTurn *= f;
	}

	/** AbstractBoat.getGroundFriction, roughly: the friction of the block under the boat's middle. */
	private static float landFriction(AbstractBoat boat) {
		ClientLevel level = Minecraft.getInstance().level;
		return level == null ? 0.6f : level.getBlockState(BlockPos.containing(boat.getX(), boat.getBoundingBox().minY - 0.001, boat.getZ())).getBlock().getFriction();
	}

	// ---- the stick's own use ----

	/**
	 * Uses.start: FoodOnAStickItem.use while riding the mob it steers, before anything else the item could do. Starts
	 * a boost (ItemBasedSteering.boost: 140-700 ticks, none while one runs) and wears the stick. Null when it isn't that.
	 */
	static @Nullable String boost(Mannequin m, ItemStack held, boolean creative) {
		Entity v = m.getVehicle();
		boolean match = held.is(Items.WARPED_FUNGUS_ON_A_STICK) && v instanceof Strider || held.is(Items.CARROT_ON_A_STICK) && v instanceof Pig;
		if (!match || !(v instanceof ItemSteerable)) {
			return null;
		}
		if (boosting) {
			return "it's already going as fast as it can";
		}
		boosting = true;
		boostTime = 0;
		boostTotal = RAND.nextInt(561) + 140; // ItemBasedSteering.boost: 140-700 ticks
		if (v instanceof Pig) {
			Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.pig.saddle neutral @a %.2f %.2f %.2f 0.5 1", v.getX(), v.getY(), v.getZ()));
		}
		if (!creative) {
			// hurtAndConvertOnBreak: a worn-out stick turns back into a fishing rod.
			Inventory.damageHeldConverting(held.is(Items.CARROT_ON_A_STICK) ? 7 : 1, Minecraft.getInstance().level, new ItemStack(Items.FISHING_ROD));
		}
		return "the " + Body.who(v) + " speeds up";
	}
}
