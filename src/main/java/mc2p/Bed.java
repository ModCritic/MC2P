package mc2p;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sleeping, as AbstractBedBlock.useWithoutItem and ServerPlayer.startSleepInBed run it for a player: the bed within 3
 * blocks across and 2 up or down, room above both halves, the
 * respawn point set even when it's too light to sleep, then dark or a thunderstorm, and no monster within 8 across and
 * 5 up or down. Lying down is `sleeping_pos` on the mannequin, which gives it the pose and puts it on the bed
 * (LivingEntity.readAdditionalSaveData). It gets up at daybreak (Player.tick) or when Claude does anything else.
 * Claude sleeping doesn't skip the night: only players count for that.
 *
 * The respawn point is Spawn's: the lead mannequin comes back by the bed after a death, if it's still there.
 */
final class Bed {
	private static @Nullable BlockPos sleeping;

	private Bed() {}

	static boolean asleep() {
		return sleeping != null;
	}

	/** Right click on a bed: sleep, or say why not. Null when it isn't a bed. */
	static @Nullable String use(Mannequin m, ClientLevel level, BlockPos pos, BlockState state) {
		if (!(state.getBlock() instanceof AbstractBedBlock bed)) {
			return null;
		}
		Direction facing = state.getValue(HorizontalDirectionalBlock.FACING);
		BedPart part = state.getValue(AbstractBedBlock.PART);
		BlockPos head = part == BedPart.HEAD ? pos : pos.relative(facing);
		BlockState headState = level.getBlockState(head);
		BlockPos foot = head.relative(facing.getOpposite());
		if (!headState.is(bed) || !level.getBlockState(foot).is(bed)) {
			return "that's only half a bed";
		}
		BedRule rule = bed.getBedRule(level, head);
		if (rule.destroyOnUse()) {
			return Spawn.explode(level, head, head, foot);
		}
		if (headState.getValue(BlockStateProperties.OCCUPIED)) {
			return "the bed is occupied";
		}
		if (sleeping != null) {
			return "already asleep";
		}
		if (!reachable(m, head) && !reachable(m, foot)) {
			return "too far from the bed to lie down (within 3 blocks across and 2 up or down)";
		}
		if (!free(level, head.above()) || !free(level, foot.above())) {
			return "something above the bed is in the way";
		}
		String spawn = "";
		if (rule.canSetSpawn(level)) {
			if (!Spawn.isSet(head)) {
				spawn = "; respawn point set";
			}
			Spawn.set(level, head, "bed");
		}
		if (!rule.canSleep(level)) {
			return "you can sleep only at night or in a thunderstorm" + spawn;
		}
		if (!Actions.creative()) {
			Vec3 c = Vec3.atBottomCenterOf(head);
			AABB box = new AABB(c.x - 8, c.y - 5, c.z - 8, c.x + 8, c.y + 5, c.z + 8);
			// Monster.isPreventingPlayerRest: every monster, except a zombified piglin that isn't angry.
			var near = level.getEntitiesOfClass(Monster.class, box, x -> x.isAlive() && !(x instanceof NeutralMob && !x.isAggressive()));
			if (!near.isEmpty()) {
				return "you may not rest now; there are monsters nearby (" + Body.who(near.getFirst()) + ")" + spawn;
			}
		}
		sleeping = head.immutable();
		Avatar.send(String.format(Locale.ROOT, "data merge entity %s {sleeping_pos:[I;%d,%d,%d]}", m.getUUID(), head.getX(), head.getY(), head.getZ()));
		// LivingEntity.startSleeping marks the bed taken.
		Avatar.send("setblock " + xyz(head) + " " + BlockStateParser.serialize(headState.setValue(BlockStateProperties.OCCUPIED, true)));
		Hands.markAction(head);
		if (rule.canSetSpawn(level)) {
			Advancements.sleptInBed();
		}
		return "lay down in the bed" + spawn + "; anything you do next gets you up";
	}

	/** Gets up: off the bed to where vanilla stands a player up (AbstractBedBlock.findStandUpPosition). */
	static void wake(String why) {
		BlockPos head = sleeping;
		sleeping = null;
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		if (head == null || m == null || level == null) {
			return;
		}
		Avatar.send("data remove entity " + m.getUUID() + " sleeping_pos");
		BlockState s = level.getBlockState(head);
		if (s.getBlock() instanceof AbstractBedBlock && s.hasProperty(BlockStateProperties.OCCUPIED)) {
			Avatar.send("setblock " + xyz(head) + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.OCCUPIED, false)));
			Direction facing = s.getValue(HorizontalDirectionalBlock.FACING);
			Vec3 up = AbstractBedBlock.findStandUpPosition(EntityTypes.MANNEQUIN, level, head, facing, m.getYRot())
				.orElse(Vec3.atBottomCenterOf(head.above()));
			Avatar.send(String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", m.getUUID(), up.x, up.y, up.z));
		}
		Events.add("you got out of bed (" + why + ")", null);
	}

	/** Player.tick: a sleeper wakes when it's light outside; and the bed may be gone. */
	static void tick(Minecraft mc) {
		if (sleeping == null || mc.level == null) {
			return;
		}
		if (Avatar.entity() == null) {
			sleeping = null;
			return;
		}
		if (!(mc.level.getBlockState(sleeping).getBlock() instanceof AbstractBedBlock)) {
			wake("the bed is gone");
		} else if (!mc.level.isDarkOutside() && !mc.level.isThundering()) {
			wake("morning");
		}
	}

	private static boolean reachable(Mannequin m, BlockPos p) {
		Vec3 c = Vec3.atBottomCenterOf(p);
		return Math.abs(m.getX() - c.x) <= 3 && Math.abs(m.getY() - c.y) <= 2 && Math.abs(m.getZ() - c.z) <= 3;
	}

	/** Player.freeAt. */
	private static boolean free(ClientLevel level, BlockPos p) {
		return !level.getBlockState(p).isSuffocating(level, p);
	}

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}
}
