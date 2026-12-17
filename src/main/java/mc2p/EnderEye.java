package mc2p;

import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockPattern;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Eyes of ender (EnderEyeItem). Into an empty end portal frame: the frame takes the eye, and a full ring opens the
 * portal (EndPortalFrameBlock's pattern). Thrown: the server finds the nearest stronghold for a player
 * (findNearestMapStructure); the mod asks /locate for the same answer, keeps it to itself, and flies a summoned eye with
 * EyeOfEnder's own steering (a summoned eye has no target and would hang). After 80 ticks it drops back as an item 4 times
 * in 5, or shatters, as vanilla's does. Claude only sees which way it went.
 */
final class EnderEye {
	private static final RandomSource RAND = RandomSource.create();
	private static @Nullable UUID flying;
	private static @Nullable Vec3 target;
	private static int life;
	private static boolean survives;

	private EnderEye() {}

	/** Into a frame. Null when the crosshair isn't on an empty frame. */
	static @Nullable String intoFrame(ClientLevel level, ItemStack held, BlockHitResult hit, boolean creative) {
		BlockPos p = hit.getBlockPos();
		BlockState s = level.getBlockState(p);
		if (!s.is(Blocks.END_PORTAL_FRAME) || s.getValue(EndPortalFrameBlock.HAS_EYE)) {
			return null;
		}
		BlockState with = s.setValue(EndPortalFrameBlock.HAS_EYE, true);
		Avatar.send("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + BlockStateParser.serialize(with));
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:block.end_portal_frame.fill block @a %d %d %d", p.getX(), p.getY(), p.getZ()));
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		// The ring as it will be: this frame with its eye, the rest as the client has them.
		Actions.later(3, () -> {
			BlockPattern.BlockPatternMatch match = EndPortalFrameBlock.getOrCreatePortalShape().find(level, p);
			if (match != null) {
				BlockPos origin = match.getFrontTopLeft().offset(-3, 0, -3);
				Avatar.send(String.format(Locale.ROOT, "fill %d %d %d %d %d %d end_portal", origin.getX(), origin.getY(), origin.getZ(), origin.getX() + 2,
					origin.getY(), origin.getZ() + 2));
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:block.end_portal.spawn master @a %d %d %d 1 1", p.getX(), p.getY(), p.getZ()));
				Events.add("the portal opened", null);
			}
		});
		return "put the eye of ender in the frame";
	}

	/** Thrown up and away toward the nearest stronghold. */
	static String throwEye(Mannequin m, ItemStack held, boolean creative) {
		if (flying != null) {
			return "an eye is already in the air";
		}
		Feedback.expectAny(java.util.Set.of("commands.locate.structure.success", "commands.locate.structure.not_found"), 8000).whenComplete((r, err) ->
			Minecraft.getInstance().execute(() -> {
				Mannequin mm = Avatar.entity();
				if (r == null || mm == null || !(BlockUses.first(r).getContents() instanceof TranslatableContents tc)
					|| !tc.getKey().equals("commands.locate.structure.success")) {
					Events.add("the eye of ender went up and fell straight back: no stronghold anywhere near", null);
					return;
				}
				String at = ((Component) tc.getArgs()[1]).getString();
				String[] xyz = at.replaceAll("[\\[\\]]", "").split(",\\s*");
				Vec3 dest = new Vec3(Double.parseDouble(xyz[0]), mm.getY(), Double.parseDouble(xyz[2]));
				// EyeOfEnder.signalTo: over 12 blocks away it heads for a point 12 out and 8 up.
				Vec3 delta = dest.subtract(mm.position());
				double hd = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
				target = hd > 12 ? mm.position().add(delta.x / hd * 12, 8, delta.z / hd * 12) : dest;
				survives = RAND.nextInt(5) > 0;
				life = 0;
				flying = UUID.randomUUID();
				int[] u = net.minecraft.core.UUIDUtil.uuidToIntArray(flying);
				Vec3 eye = mm.getEyePosition();
				Avatar.send(String.format(Locale.ROOT, "summon eye_of_ender %.3f %.3f %.3f {UUID:[I;%d,%d,%d,%d],Item:{id:\"minecraft:ender_eye\",count:1}}",
					eye.x, eye.y - 0.3, eye.z, u[0], u[1], u[2], u[3]));
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.ender_eye.launch neutral @a %.2f %.2f %.2f 0.5 %.2f", mm.getX(), mm.getY(),
					mm.getZ(), 0.4F / (RAND.nextFloat() * 0.4F + 0.8F)));
			}));
		Avatar.send("locate structure #minecraft:eye_of_ender_located");
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		return "threw an eye of ender";
	}

	/** Each tick: EyeOfEnder.updateDeltaMovement toward the target, and its 80-tick life. */
	static void tick(ClientLevel level) {
		if (flying == null || target == null) {
			return;
		}
		Entity e = null;
		for (Entity x : level.entitiesForRendering()) {
			if (x.getUUID().equals(flying)) {
				e = x;
				break;
			}
		}
		if (e == null) {
			if (++life > 100) {
				flying = null; // never showed up here
			}
			return;
		}
		life++;
		if (life >= 79) {
			Vec3 at = e.position();
			if (survives) {
				Avatar.send("kill " + flying);
				Avatar.send(String.format(Locale.ROOT, "summon item %.2f %.2f %.2f {Item:{id:\"minecraft:ender_eye\",count:1}}", at.x, at.y, at.z));
				Events.add("the eye of ender dropped back down", null);
			} else {
				Events.add("the eye of ender shattered", null);
			}
			flying = null;
			return;
		}
		Vec3 old = e.getDeltaMovement(), pos = e.position();
		Vec3 h = new Vec3(target.x - pos.x, 0, target.z - pos.z);
		double hl = h.length();
		double speed = Mth.lerp(0.0025, old.horizontalDistance(), hl);
		double my = old.y;
		if (hl < 1.0) {
			speed *= 0.8;
			my *= 0.8;
		}
		double wantY = pos.y - old.y < target.y ? 1.0 : -1.0;
		Vec3 v = (hl > 1e-6 ? h.scale(speed / hl) : Vec3.ZERO).add(0, my + (wantY - my) * 0.015, 0);
		Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", flying, v.x, v.y, v.z));
	}
}
