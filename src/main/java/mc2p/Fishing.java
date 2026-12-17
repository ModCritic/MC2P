package mc2p;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Fishing. A real hook discards itself without a player owner
 * (FishingHook.tick), so the mod casts a stand-in: an item entity nobody can pick up, thrown like a hook
 * (FishingHook's constructor: 0.6 along the look plus a little scatter), which falls, lands and floats on water by
 * itself. On water the mod runs vanilla's timing (FishingHook.catchingFish: 100-600 ticks to lure, less 5 s a Lure
 * level, faster in rain, slower under a roof; then 20-80 ticks as the fish swims in; then a bite of 20-40 ticks).
 * Reeling in during the bite rolls vanilla's own fishing loot table on the server (`/loot spawn ... fish`, with the
 * rod for Luck of the Sea and Lure), the catch flies to the mannequin as it would to a player, and XP drops.
 * `[waitBite]` in a chain waits for the bite, so the reel-in right after it lands in time.
 *
 * The stand-in draws as a hook would: a red-over-white float on an invisible carrier, and a line from the rod hand.
 */
final class Fishing {
	static final String BOBBER_ITEM = "minecraft:snowball";
	private static final RandomSource RAND = RandomSource.create();
	private static @Nullable UUID bobber;
	private static @Nullable Vec3 bobberAt;
	private static int lured, hooked, nibble, sitTicks;
	private static float fishAngle;
	private static int lureTicks, luck;
	/** The hook's own velocity while it flies (FishingHook.tick: 0.92 drag, 0.03 gravity); null once it lands or floats. */
	private static @Nullable Vec3 flight;
	private static final Set<UUID> SEEN_ITEMS = new HashSet<>();

	private Fishing() {}

	/** The stand-in bobber, which Inventory must never pick up. */
	static boolean isBobber(Entity e) {
		return bobber != null && bobber.equals(e.getUUID());
	}

	static boolean out() {
		return bobber != null;
	}

	static boolean biting() {
		return nibble > 0;
	}

	/** Right click with a rod: cast, or reel in if the bobber is out (FishingRodItem.use). */
	static String use(Mannequin m, ClientLevel level, ItemStack rod, boolean creative) {
		if (bobber != null) {
			return reel(m, level, rod, creative);
		}
		lureTicks = (int) (5 * 20 * Hands.enchantLevel(level, Enchantments.LURE, rod)); // fishing_time_reduction: 5 s a level
		luck = Hands.enchantLevel(level, Enchantments.LUCK_OF_THE_SEA, rod);
		float yaw = Motor.yaw(), pitch = Motor.pitch();
		float yCos = Mth.cos(-yaw * Mth.DEG_TO_RAD - Mth.PI), ySin = Mth.sin(-yaw * Mth.DEG_TO_RAD - Mth.PI);
		float xCos = -Mth.cos(-pitch * Mth.DEG_TO_RAD), xSin = Mth.sin(-pitch * Mth.DEG_TO_RAD);
		Vec3 start = new Vec3(m.getX() - ySin * 0.3, m.getEyeY(), m.getZ() - yCos * 0.3);
		Vec3 v = new Vec3(-ySin, Math.clamp(-(xSin / xCos), -5f, 5f), -yCos);
		double dist = v.length();
		v = v.multiply(0.6 / dist + RAND.triangle(0.5, 0.0103365), 0.6 / dist + RAND.triangle(0.5, 0.0103365), 0.6 / dist + RAND.triangle(0.5, 0.0103365));
		UUID id = UUID.randomUUID();
		int[] u = net.minecraft.core.UUIDUtil.uuidToIntArray(id);
		// The carrier floats and flies like a bobber but draws nothing (item_model minecraft:air has no elements); the float
		// riding it is red over white, the hook's colors; the line is a thin display from the rod hand (updateLine).
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:item %.3f %.3f %.3f {UUID:[I;%d,%d,%d,%d],Item:{id:\"%s\",count:1,"
			+ "components:{\"minecraft:item_model\":\"minecraft:air\"}},PickupDelay:32767s,Age:-32768s,Motion:[%.4fd,%.4fd,%.4fd],Passengers:[%s,%s]}",
			start.x, start.y, start.z, u[0], u[1], u[2], u[3], BOBBER_ITEM, v.x, v.y, v.z, half("red_concrete", 0.19f), half("white_concrete", 0.10f)));
		lineId = UUID.randomUUID();
		int[] l = net.minecraft.core.UUIDUtil.uuidToIntArray(lineId);
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:block_display %.3f %.3f %.3f {UUID:[I;%d,%d,%d,%d],block_state:\"minecraft:black_concrete\","
			+ "teleport_duration:1,interpolation_duration:1,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[0f,0f,0f]}}",
			start.x, start.y, start.z, l[0], l[1], l[2], l[3]));
		lineFrom = lineTo = null;
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.fishing_bobber.throw neutral @a %.2f %.2f %.2f 0.5 %.2f", m.getX(), m.getY(), m.getZ(),
			0.4f / (RAND.nextFloat() * 0.4f + 0.8f)));
		bobber = id;
		bobberAt = start;
		flight = v;
		lured = hooked = nibble = sitTicks = 0;
		return "cast the line";
	}

	/** FishingHook.retrieve: during a bite the catch comes in; otherwise the line comes back empty. */
	private static String reel(Mannequin m, ClientLevel level, ItemStack rod, boolean creative) {
		Vec3 at = bobberAt;
		boolean bite = nibble > 0;
		boolean ground = false;
		Entity e = find(level);
		if (e != null) {
			at = e.position();
			ground = e.onGround();
		}
		remove();
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.fishing_bobber.retrieve neutral @a %.2f %.2f %.2f 1 %.2f", m.getX(), m.getY(), m.getZ(),
			0.4f / (RAND.nextFloat() * 0.4f + 0.8f)));
		int wear = ground ? 2 : 0;
		String result = "reeled in; nothing on the line";
		if (bite && at != null) {
			wear = 1;
			Vec3 p = at;
			// The fishing table needs the rod as the tool: run as the mannequin, whose main hand is the rod.
			// The fishing spot is a block position (LootCommand's BlockPosArgument): decimals there are a parse error, and
			// nothing gets caught (found 2026-12-02).
			BlockPos spot = BlockPos.containing(p);
			Avatar.send(String.format(Locale.ROOT, "execute as %s run loot spawn %.2f %.2f %.2f fish minecraft:gameplay/fishing %d %d %d mainhand",
				m.getUUID(), p.x, p.y, p.z, spot.getX(), spot.getY(), spot.getZ()));
			Avatar.send(String.format(Locale.ROOT, "summon minecraft:experience_orb %.2f %.2f %.2f {Value:%ds}", m.getX(), m.getY() + 0.5, m.getZ() + 0.5, RAND.nextInt(6) + 1));
			catchAt = p;
			catchTicks = 10;
			catchRod = rod.copyWithCount(1);
			result = "reeled in during the bite";
		}
		if (wear > 0 && !creative) {
			Inventory.damageHeld(wear, level);
		}
		return result;
	}

	private static @Nullable Vec3 catchAt;
	private static int catchTicks;
	private static ItemStack catchRod = ItemStack.EMPTY;

	private static @Nullable Entity find(ClientLevel level) {
		for (Entity e : level.entitiesForRendering()) {
			if (e.getUUID().equals(bobber)) {
				return e;
			}
		}
		return null;
	}

	/**
	 * Half of the float: a block display 0.18 across and 0.09 tall, from `up` above where it rides (the carrier's top,
	 * 0.25 above it). A floating item sits lower in water than a hook (0.3 to 0.55 into the block), so the float rides
	 * high: white across the waterline, red above it. block_state is a plain string (BlockState.CODEC): a {Name:...}
	 * compound reads as air and nothing shows (seen 2026-12-02).
	 */
	private static String half(String block, float up) {
		return String.format(Locale.ROOT, "{id:\"minecraft:block_display\",block_state:\"minecraft:%s\",transformation:{left_rotation:[0f,0f,0f,1f],"
			+ "right_rotation:[0f,0f,0f,1f],translation:[-0.09f,%.3ff,-0.09f],scale:[0.18f,0.09f,0.18f]}}", block, up);
	}

	private static @Nullable UUID lineId;
	private static @Nullable Vec3 lineFrom, lineTo;

	/**
	 * The line, as FishingHookRenderer draws it for a player seen from outside: from the rod hand (0.35 to the side, 0.8
	 * forward, 0.45 below the eyes, by the body's yaw) to the top of the float. A block display 0.02 thick
	 * stood at the hand and turned along the line; sent again only when either end has moved.
	 */
	private static void updateLine(Mannequin m, Entity carrier) {
		if (lineId == null) {
			return;
		}
		float yaw = Motor.yaw() * Mth.DEG_TO_RAD;
		double sin = Mth.sin(yaw), cos = Mth.cos(yaw);
		Vec3 from = m.getEyePosition().add(-cos * 0.35 - sin * 0.8, (Motor.sneak ? -0.1875 : 0) - 0.45, -sin * 0.35 + cos * 0.8);
		Vec3 to = carrier.position().add(0, 0.25 + 0.28, 0); // the top of the float riding it
		if (lineFrom != null && lineFrom.distanceTo(from) < 0.03 && lineTo.distanceTo(to) < 0.03) {
			return;
		}
		lineFrom = from;
		lineTo = to;
		Vec3 d = to.subtract(from);
		float len = (float) d.length();
		if (len < 0.01f) {
			return;
		}
		org.joml.Quaternionf q = new org.joml.Quaternionf().rotationTo(0f, 0f, 1f, (float) (d.x / len), (float) (d.y / len), (float) (d.z / len));
		org.joml.Vector3f c = q.transform(new org.joml.Vector3f(-0.01f, -0.01f, 0f)); // the thin box centered on the line
		Avatar.send(String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", lineId, from.x, from.y, from.z));
		Avatar.send(String.format(Locale.ROOT, "data merge entity %s {start_interpolation:0,transformation:{left_rotation:[%.5ff,%.5ff,%.5ff,%.5ff],"
			+ "right_rotation:[0f,0f,0f,1f],translation:[%.4ff,%.4ff,%.4ff],scale:[0.02f,0.02f,%.3ff]}}", lineId, q.x, q.y, q.z, q.w, c.x, c.y, c.z, len));
	}

	private static void remove() {
		if (bobber != null) {
			Avatar.send("execute as " + bobber + " on passengers run kill @s"); // the float riding the carrier
			Avatar.send("kill " + bobber);
		}
		if (lineId != null) {
			Avatar.send("kill " + lineId);
			lineId = null;
		}
		bobber = null;
		flight = null;
		nibble = 0;
	}

	static void tick(Minecraft mc) {
		ClientLevel level = mc.level;
		Mannequin m = Avatar.entity();
		if (level == null || m == null) {
			return;
		}
		tickCatch(level, m);
		if (bobber == null) {
			return;
		}
		// FishingHook.shouldStopFishing: no rod in hand, or over 32 blocks away.
		if (!Inventory.held().is(net.minecraft.world.item.Items.FISHING_ROD) || bobberAt != null && bobberAt.distanceTo(m.position()) > 32) {
			remove();
			Events.add("the fishing line snapped back (rod put away or too far)", null);
			return;
		}
		Entity e = find(level);
		if (Boolean.getBoolean("mc2p.dev") && mc.level.getGameTime() % 20 == 0) {
			Mc2pClient.LOG.info(String.format(Locale.ROOT, "fishing: bobber %s at %s, sit %d, lured %d, hooked %d, nibble %d",
				e == null ? "not seen" : "seen", e == null ? "-" : e.blockPosition().toShortString(), sitTicks, lured, hooked, nibble));
		}
		if (e == null) {
			return;
		}
		bobberAt = e.position();
		updateLine(m, e);
		BlockPos pos = e.blockPosition();
		if (flight != null) {
			// An item entity keeps more of its speed than a hook (0.98 drag, 0.04 gravity), so while it flies the mod sets
			// the hook's motion each tick; it'd land three times as far otherwise.
			if (e.onGround() || e.isInWater() || e.horizontalCollision) {
				flight = null;
			} else {
				flight = flight.scale(0.92).add(0, -0.03, 0);
				Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", bobber, flight.x, flight.y, flight.z));
				return;
			}
		}
		if (!level.getFluidState(pos).isSource() && !level.getBlockState(pos).is(Blocks.WATER) && !level.getBlockState(pos.below()).is(Blocks.WATER)) {
			sitTicks = 0;
			return; // not floating on water: no fish come
		}
		if (++sitTicks < 10) {
			return;
		}
		catching(level, e);
	}

	/** FishingHook.catchingFish, with particles and sounds by command. */
	private static void catching(ClientLevel level, Entity e) {
		BlockPos above = e.blockPosition().above();
		int speed = 1;
		if (RAND.nextFloat() < 0.25f && level.isRainingAt(above)) {
			speed++;
		}
		if (RAND.nextFloat() < 0.5f && !level.canSeeSky(above)) {
			speed--;
		}
		if (nibble > 0) {
			if (--nibble <= 0) {
				lured = hooked = 0;
				Events.add("the fish got away (the bite is over)", null);
			}
		} else if (hooked > 0) {
			hooked -= speed;
			if (hooked <= 0) {
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.fishing_bobber.splash neutral @a %.2f %.2f %.2f 0.25 %.2f", e.getX(), e.getY(), e.getZ(),
					1f + (RAND.nextFloat() - RAND.nextFloat()) * 0.4f));
				Avatar.send(String.format(Locale.ROOT, "particle minecraft:fishing %.2f %.2f %.2f 0.25 0 0.25 0.2 6", e.getX(), e.getY() + 0.5, e.getZ()));
				Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [0d,-0.25d,0d]", bobber)); // the bobber dips
				nibble = Mth.nextInt(RAND, 20, 40);
				Events.add("a fish is biting: reel in now ([use])", null);
			} else if (RAND.nextFloat() < 0.3f) {
				fishAngle += (float) RAND.triangle(0, 9.188);
				double fx = e.getX() + Mth.sin(fishAngle * Mth.DEG_TO_RAD) * hooked * 0.1, fz = e.getZ() + Mth.cos(fishAngle * Mth.DEG_TO_RAD) * hooked * 0.1;
				Avatar.send(String.format(Locale.ROOT, "particle minecraft:fishing %.2f %.2f %.2f 0 0 0 0 1", fx, Math.floor(e.getY()) + 1.0, fz));
			}
		} else if (lured > 0) {
			lured -= speed;
			if (lured <= 0) {
				fishAngle = Mth.nextFloat(RAND, 0, 360);
				hooked = Mth.nextInt(RAND, 20, 80);
			}
		} else {
			lured = Math.max(1, Mth.nextInt(RAND, 100, 600) - lureTicks);
		}
	}

	/** The catch: new items at the bobber fly to the mannequin (FishingHook.retrieve), and fishing_rod_hooked fires. */
	private static void tickCatch(ClientLevel level, Mannequin m) {
		if (catchAt == null) {
			return;
		}
		List<ItemStack> caught = new ArrayList<>();
		for (ItemEntity it : level.getEntitiesOfClass(ItemEntity.class, new AABB(catchAt, catchAt).inflate(1.5), x -> x.tickCount < 20 && !SEEN_ITEMS.contains(x.getUUID())
				&& !x.getItem().is(net.minecraft.world.item.Items.SNOWBALL))) {
			SEEN_ITEMS.add(it.getUUID());
			double xa = m.getX() - it.getX(), ya = m.getY() - it.getY(), za = m.getZ() - it.getZ();
			Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", it.getUUID(), xa * 0.1,
				ya * 0.1 + Math.sqrt(Math.sqrt(xa * xa + ya * ya + za * za)) * 0.08, za * 0.1));
			caught.add(it.getItem().copy());
		}
		if (!caught.isEmpty()) {
			Advancements.fishingRodHooked(catchRod, caught);
			Events.add("you caught " + String.join(", ", caught.stream().map(s -> s.getCount() + " " + Inventory.name(s)).toList()), null);
			catchAt = null;
		} else if (--catchTicks <= 0) {
			catchAt = null;
		}
		if (SEEN_ITEMS.size() > 64) {
			SEEN_ITEMS.clear();
		}
	}
}
