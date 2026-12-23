package mc2p;

import java.util.Arrays;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jspecify.annotations.Nullable;

/**
 * Left and right click. Every effect is a vanilla command; the rules (reach, mining time, cooldowns,
 * harvest tools) are a player's, computed here from vanilla's own formulas.
 */
public final class Hands {
	public static final double BLOCK_REACH = 4.5, ENTITY_REACH = 3.0; // a player's block/entity_interaction_range defaults (Player.java:138-139)

	private Hands() {}

	public record Target(@Nullable BlockHitResult block, @Nullable Entity entity) {}

	static Vec3 look() {
		float yaw = Motor.yaw() * Mth.DEG_TO_RAD, pitch = Motor.pitch() * Mth.DEG_TO_RAD;
		return new Vec3(-Mth.sin(yaw) * Mth.cos(pitch), -Mth.sin(pitch), Mth.cos(yaw) * Mth.cos(pitch));
	}

	/**
	 * Where a line from the eyes meets something's hitbox, by ProjectileUtil.getEntityHitResult's rule: with the eyes inside
	 * it, right there. A line that starts inside a box never enters it, so a zombie standing exactly in the mannequin's
	 * place couldn't be hit (2026-12-23).
	 */
	static java.util.Optional<Vec3> meets(Entity e, double least, Vec3 eye, Vec3 end) {
		AABB box = e.getBoundingBox().inflate(Math.max(e.getPickRadius(), least));
		if (box.contains(eye)) {
			return e.canBePickedFromInside() ? java.util.Optional.of(eye) : java.util.Optional.empty();
		}
		return box.clip(eye, end);
	}

	/** What is under the crosshair: the nearest block within 4.5 and the nearest living thing within 3 in front of it. */
	static Target target(Mannequin m, ClientLevel level) {
		Vec3 eye = m.getEyePosition(), dir = look();
		BlockHitResult bh = level.clip(new ClipContext(eye, eye.add(dir.scale(BLOCK_REACH)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, m));
		double limit = bh.getType() == HitResult.Type.BLOCK ? Math.min(ENTITY_REACH, bh.getLocation().distanceTo(eye)) : ENTITY_REACH;
		Entity best = null;
		for (Entity e : level.getEntities(m, m.getBoundingBox().expandTowards(dir.scale(ENTITY_REACH)).inflate(1.0), Hands::pickable)) {
			var hit = meets(e, 0, eye, eye.add(dir.scale(ENTITY_REACH)));
			if (hit.isPresent() && hit.get().distanceTo(eye) < limit) {
				limit = hit.get().distanceTo(eye);
				best = e;
			}
		}
		return new Target(bh.getType() == HitResult.Type.BLOCK ? bh : null, best);
	}

	/**
	 * What the crosshair can land on, as vanilla's pick asks Entity.isPickable: living things (not spectators), the
	 * dragon's parts rather than the dragon itself (EnderDragon.isPickable is false), end crystals, item frames and
	 * paintings.
	 */
	static boolean pickable(Entity e) {
		if (e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart p) {
			return p.parentMob.isAlive() && !Dragon.dying(p.parentMob);
		}
		if (e instanceof LivingEntity l) {
			return l.isAlive() && !e.isSpectator() && e.isPickable(); // spectators can't be picked, as in vanilla
		}
		// Boats and minecarts too: vanilla's crosshair takes anything pickable (EntitySelector.CAN_BE_PICKED), to get in or to break.
		return (e instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal || e instanceof net.minecraft.world.entity.decoration.HangingEntity
			|| e instanceof net.minecraft.world.entity.vehicle.VehicleEntity
			|| e.typeHolder().is(EntityTypeTags.REDIRECTABLE_PROJECTILE)) && e.isAlive() && e.isPickable();
	}

	// ---- aiming ----

	/** Turns to look at the middle of the block at f r u (offsets from the feet block, as in a look). */
	static String aimAt(Mannequin m, ClientLevel level, double f, double r, double u) {
		// Offsets come from a look, so read them in that look's frame: where the mannequin stood and
		// which way it faced then. Measuring from the current facing made every aim after the first
		// in a chain drift, since the first one had already turned it.
		Capture frame = Vision.lastFrame;
		double yaw = (frame != null ? frame.yaw : Motor.yaw()) * Mth.DEG_TO_RAD;
		double dx = -f * Math.sin(yaw) - r * Math.cos(yaw);
		double dz = f * Math.cos(yaw) - r * Math.sin(yaw);
		BlockPos feet = frame != null ? Vision.feetBlock(frame) : BlockPos.containing(m.position().add(0, 1e-4, 0));
		Vec3 t = new Vec3(feet.getX() + 0.5 + dx, feet.getY() + u + 0.5, feet.getZ() + 0.5 + dz);
		return aimAtPoint(m, level, t, "f" + Vision.num(f) + " r" + Vision.num(r) + " u" + Vision.num(u));
	}

	/** [aimAtBlock] x y z: the block at those world coordinates, as mc2p_inspect reports them. */
	static String aimAtBlock(Mannequin m, ClientLevel level, int x, int y, int z) {
		return aimAtPoint(m, level, new Vec3(x + 0.5, y + 0.5, z + 0.5), "block " + x + " " + y + " " + z);
	}

	/** The block the last aim was at: [mine] breaks only that one until the view changes (Actions clears it). */
	static @Nullable BlockPos aimedBlock;

	/**
	 * Why the last aim failed, until an aim succeeds or the view changes (Actions clears it with aimedBlock). While set,
	 * [mine] and [use] on blocks refuse: after "can't see block ...", the crosshair is still wherever it was, and without
	 * this [mine] broke that block and [use] placed planks there (2026-12-11/12).
	 */
	static @Nullable String failedAim;

	static @Nullable String aimAtPoint(Mannequin m, ClientLevel level, Vec3 t, String what) {
		// A block smaller than its cell (button, lever, carpet, slab): aim at the block itself, the way a
		// player points at a button and not at the empty air above it. An aim already inside it stays.
		BlockPos cellPos = BlockPos.containing(t);
		var shape = level.getBlockState(cellPos).getShape(level, cellPos);
		Vec3 local = t.subtract(Vec3.atLowerCornerOf(cellPos));
		if (!shape.isEmpty() && shape.toAabbs().stream().noneMatch(bx -> bx.inflate(1e-4).contains(local))) {
			t = Vec3.atLowerCornerOf(cellPos).add(shape.bounds().getCenter());
		}
		Vec3 eye = m.getEyePosition();
		// The center first; if something is in the way, the middle of each face that points toward the
		// eyes, where a player would aim: the top of a ground block (whose center hides under the blocks
		// in front of it), the near side of a wall.
		List<Vec3> tries = new ArrayList<>(List.of(t));
		if (!shape.isEmpty()) {
			AABB box = shape.bounds().move(cellPos);
			Vec3 c = box.getCenter();
			double in = 0.02;
			if (eye.y > box.maxY) tries.add(new Vec3(c.x, box.maxY - in, c.z));
			if (eye.y < box.minY) tries.add(new Vec3(c.x, box.minY + in, c.z));
			if (eye.x < box.minX) tries.add(new Vec3(box.minX + in, c.y, c.z));
			if (eye.x > box.maxX) tries.add(new Vec3(box.maxX - in, c.y, c.z));
			if (eye.z < box.minZ) tries.add(new Vec3(c.x, c.y, box.minZ + in));
			if (eye.z > box.maxZ) tries.add(new Vec3(c.x, c.y, box.maxZ - in));
		}
		// First a point whose ray lands on this very block. Only if none does, one whose ray stops within 0.75 of it (an edge
		// or a leaf in the way). Taking the tolerant test first aimed at a floor block 2 blocks out through the top of the
		// nearer floor cell, so [use] placed one cell short (2026-12-11).
		Vec3 aim = null;
		for (int pass = 0; pass < 2 && aim == null; pass++) {
			for (Vec3 p : tries) {
				BlockHitResult seen = level.clip(new ClipContext(eye, p, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, m));
				boolean exact = seen.getType() != HitResult.Type.BLOCK || seen.getBlockPos().equals(cellPos);
				if (exact || pass == 1 && seen.getLocation().distanceTo(eye) >= p.distanceTo(eye) - 0.75) {
					aim = p;
					break;
				}
			}
		}
		if (aim == null) {
			failedAim = "can't see " + what + " from here";
			return failedAim;
		}
		failedAim = null;
		t = aim;
		aimedBlock = cellPos;
		Vec3 d = t.subtract(eye);
		float wantYaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		float wantPitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
		Motor.turnTo(wantYaw, wantPitch);
		return null;
	}

	// ---- mining ----

	private static BlockPos miningPos;
	private static float progress;
	private static int reaims;

	static void stopMining(ClientLevel level, Mannequin m) {
		if (miningPos != null && level != null && m != null) {
			level.destroyBlockProgress(m.getId(), miningPos, -1);
		}
		miningPos = null;
		progress = 0;
	}

	/** One tick of holding left click. Returns null while still mining, else what happened. */
	static String mineTick(Mannequin m, ClientLevel level, boolean creative, int tick) {
		if (failedAim != null) {
			stopMining(level, m);
			return "your last aim failed (" + failedAim + "); nothing broken";
		}
		Target t = target(m, level);
		BlockPos aimed = aimedBlock;
		if (tick <= 1) {
			reaims = 0;
		}
		if (aimed != null && (t.block() == null || !t.block().getBlockPos().equals(aimed))) {
			BlockState there = level.getBlockState(aimed);
			// Moving while holding the button (the plan tools walk on through their aims): the eyes have moved since
			// the aim, so the same angles now point at a neighbor. A player keeps the crosshair on the block, and so
			// does this, for a few ticks. Without it, [breakFloor] stopped at a random cell in 2 of 5 full test runs.
			if (!there.isAir() && !there.liquid() && reaims < 10) {
				reaims++;
				if (miningPos != null && !miningPos.equals(aimed)) {
					stopMining(level, m);
				}
				String err = aimAtBlock(m, level, aimed.getX(), aimed.getY(), aimed.getZ());
				if (Boolean.getBoolean("mc2p.dev")) {
					Mc2pClient.LOG.info("mine: the crosshair drifted to {} off the aimed {}; aimed again: {}",
						t.block() != null ? t.block().getBlockPos().toShortString() : "nothing", aimed.toShortString(), err == null ? "ok" : err);
				}
				if (err == null) {
					return null;
				}
			}
			// After an aim, [mine] breaks that block only: digging on into whatever is behind it
			// (often the floor) was never what was meant.
			stopMining(level, m);
			return there.isAir() || there.liquid() ? "the block you aimed at is already gone; nothing broken"
				: "something is in the way of the block you aimed at" + (t.block() != null ? " (" + Vision.blockId(level.getBlockState(t.block().getBlockPos())) + ")" : "") + "; nothing broken";
		}
		if (t.block() == null) {
			stopMining(level, m);
			return "no block under the crosshair within 4.5 blocks";
		}
		BlockPos pos = t.block().getBlockPos();
		BlockState state = level.getBlockState(pos);
		if (!pos.equals(miningPos)) {
			stopMining(level, m);
			miningPos = pos;
		}
		if (state.is(Blocks.DRAGON_EGG) && !creative) {
			stopMining(level, m); // DragonEggBlock.attack: the first hit teleports it; only creative breaks it
			return Dragon.eggTeleport(level, pos);
		}
		float hardness = state.getDestroySpeed(level, pos);
		if (hardness < 0) {
			stopMining(level, m);
			return "can't break " + Vision.blockId(state);
		}
		ItemStack tool = Inventory.held();
		boolean harvests = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
		progress = creative ? 1f : progress + destroyProgress(m, level, state, hardness, tool, harvests);
		if (tick % 4 == 0) {
			m.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false); // your screen only
		}
		level.destroyBlockProgress(m.getId(), pos, Math.min(9, (int) (progress * 10) - 1)); // your screen only
		if (progress < 1f) {
			return null;
		}
		String what = Vision.stateString(state);
		breakBlock(m, level, pos, state, harvests && !creative, creative);
		// Vanilla Item.mineBlock: wear comes from the Tool component (2 per block for swords, none for
		// items without one) and only for blocks that aren't instant to break.
		var toolInfo = tool.get(DataComponents.TOOL);
		if (!creative && hardness != 0 && toolInfo != null && toolInfo.damagePerBlock() > 0) {
			Inventory.damageHeld(toolInfo.damagePerBlock(), level);
		}
		Hunger.exhaust(0.005f);
		stopMining(level, m);
		return "broke " + what + (harvests || creative ? "" : " (wrong tool: no drops)");
	}

	/** Vanilla's BlockBehaviour.getDestroyProgress with Player.getDestroySpeed's rules (Player.java:583-609). */
	private static float destroyProgress(Mannequin m, ClientLevel level, BlockState state, float hardness, ItemStack tool, boolean harvests) {
		if (hardness == 0) {
			return 1f;
		}
		float speed = tool.getDestroySpeed(state);
		if (speed > 1f) {
			speed += (float) Stats.value(Attributes.MINING_EFFICIENCY); // Efficiency: level squared + 1
		}
		// Haste or Conduit Power, the stronger one (MobEffectUtil.getDigSpeedAmplification): 20% a level.
		int haste = Math.max(Stats.effectLevel("minecraft:haste"), Stats.effectLevel("minecraft:conduit_power"));
		if (haste > 0) {
			speed *= 1f + haste * 0.2f;
		}
		int fatigue = Stats.effectLevel("minecraft:mining_fatigue");
		if (fatigue > 0) {
			speed *= (float) Math.pow(0.3, fatigue);
		}
		speed *= (float) Stats.value(Attributes.BLOCK_BREAK_SPEED);
		if (m.isEyeInFluid(FluidTags.WATER)) {
			speed *= (float) Stats.value(Attributes.SUBMERGED_MINING_SPEED); // 0.2, or 1 with Aqua Affinity
		}
		if (!m.onGround()) {
			speed /= 5f;
		}
		return speed / hardness / (harvests ? 30 : 100);
	}

	/**
	 * The break, as tested: tool-correct drops from /loot (run as the mannequin, before the block
	 * goes), then /setblock destroy for vanilla's particles, sound and game event, with destroy's own
	 * tool-less drops removed. Containers use plain destroy so their contents spill.
	 */
	private static void breakBlock(Mannequin m, ClientLevel level, BlockPos p, BlockState state, boolean drops, boolean creative) {
		markAction(p);
		Memory.removed(p);
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		String cell = "x=" + p.getX() + ",y=" + p.getY() + ",z=" + p.getZ() + ",dx=0,dy=0,dz=0";
		if (state.getBlock() instanceof net.minecraft.world.level.block.BeehiveBlock) {
			// BeehiveBlock.playerDestroy fires bee_nest_destroyed with the bees inside; read them before the block goes.
			ItemStack tool = Inventory.held().copy();
			Feedback.expect("commands.data.block.query", 3000).thenAccept(reply -> Minecraft.getInstance().execute(() -> {
				Object[] args = ((TranslatableContents) find(reply).getContents()).getArgs();
				int bees = 0;
				try {
					Tag t = TagParser.parseCompoundFully("{v:" + ((Component) args[args.length - 1]).getString() + "}").get("v");
					bees = t instanceof net.minecraft.nbt.ListTag l ? l.size() : 0;
				} catch (Exception e) {
					Mc2pClient.LOG.warn("mc2p: couldn't read the bees in a hive", e);
				}
				Advancements.beeNestDestroyed(state, tool, bees);
			}));
			Avatar.send("data get block " + xyz + " bees");
		}
		if (level.getBlockEntity(p) instanceof BaseContainerBlockEntity) {
			Avatar.send("setblock " + xyz + " air destroy");
			return;
		}
		if (drops) {
			Avatar.send(String.format(Locale.ROOT, "execute as %s run loot spawn %.2f %.2f %.2f mine %s mainhand",
				m.getUUID(), p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, xyz));
		}
		// setblock's destroy breaks with no tool, so an ore drops its experience whatever the tool. A player gets none
		// from a block the tool can't harvest or in creative (ServerPlayerGameMode.destroyBlock only runs playerDestroy
		// then), and none with Silk Touch (silk_touch.json sets block_experience to 0, the only enchantment that has
		// that effect): those orbs go with the tool-less drops.
		boolean noXp = !drops || EnchantmentHelper.has(Inventory.held(), net.minecraft.world.item.enchantment.EnchantmentEffectComponents.BLOCK_EXPERIENCE);
		Avatar.send("tag @e[type=item," + cell + "] add mc2p_keep");
		if (noXp) {
			Avatar.send("tag @e[type=experience_orb," + cell + "] add mc2p_keep");
		}
		Avatar.send("setblock " + xyz + " air destroy");
		Avatar.send("kill @e[type=item," + cell + ",tag=!mc2p_keep]");
		if (noXp) {
			Avatar.send("kill @e[type=experience_orb," + cell + ",tag=!mc2p_keep]");
		}
		Avatar.send("tag @e[tag=mc2p_keep] remove mc2p_keep");
	}

	static int enchantLevel(ClientLevel level, net.minecraft.resources.ResourceKey<Enchantment> key, ItemStack stack) {
		var holder = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(key);
		return holder.map(h -> EnchantmentHelper.getItemEnchantmentLevel(h, stack)).orElse(0);
	}

	// ---- placing ----

	/** Right click with a block in hand against the face under the crosshair. Null when not holding a block. */
	static @Nullable String place(Mannequin m, ClientLevel level, boolean creative) {
		if (failedAim != null) {
			return "your last aim failed (" + failedAim + "); nothing placed";
		}
		ItemStack held = Inventory.held();
		if (!(held.getItem() instanceof BlockItem bi)) {
			return null;
		}
		Target t = target(m, level);
		if (t.block() == null) {
			return "nothing to place against within 4.5 blocks";
		}
		BlockPlaceContext ctx = new MannequinPlaceContext(level, held, t.block());
		if (!ctx.canPlace()) {
			return "can't place there";
		}
		BlockState st = bi.getBlock().getStateForPlacement(ctx);
		BlockPos p = ctx.getClickedPos();
		if (st == null || !st.canSurvive(level, p)) {
			return "can't place " + Inventory.name(held) + " there";
		}
		if (!level.isUnobstructed(st, p, CollisionContext.empty())) {
			// Say who, as a player would see it: Claude read the bare message as "a block is already there"
			// when it was its own body (the crosshair on the near face of a block beside it puts the new block in its cell).
			AABB cell = st.getCollisionShape(level, p).isEmpty() ? new AABB(p) : st.getCollisionShape(level, p).bounds().move(p);
			if (m.getBoundingBox().intersects(cell)) {
				return "the block would go into your own space (the crosshair is on the side of a block next to you)";
			}
			for (Entity e : level.getEntities(m, cell, e -> e.blocksBuilding && !e.isRemoved())) {
				return Body.who(e) + " is standing in the way";
			}
			return "something is standing in the way";
		}
		Avatar.send("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + BlockStateParser.serialize(st));
		Memory.placed(p, st);
		Advancements.placed(p, held);
		if (held.is(net.minecraft.world.item.Items.WITHER_SKELETON_SKULL)) {
			Wither.skullPlaced(p); // WitherSkullBlock.setPlacedBy's checkSpawn, which /setblock never runs
		}
		if (st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
			BlockPos up = p.above();
			if (!level.getBlockState(up).canBeReplaced()) {
				return "no room for the top half";
			}
			Avatar.send("setblock " + up.getX() + " " + up.getY() + " " + up.getZ() + " "
				+ BlockStateParser.serialize(st.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER)));
		} else if (st.hasProperty(BlockStateProperties.BED_PART)) {
			BlockPos head = p.relative(st.getValue(BlockStateProperties.HORIZONTAL_FACING));
			Avatar.send("setblock " + head.getX() + " " + head.getY() + " " + head.getZ() + " "
				+ BlockStateParser.serialize(st.setValue(BlockStateProperties.BED_PART, BedPart.HEAD)));
		}
		var sounds = st.getSounds(level); // 26.4: BlockSoundSet, sounds optional
				sounds.placeSound().ifPresent(h -> playSound(h.value(), p, (sounds.volume() + 1f) / 2f, sounds.pitch() * 0.8f));
		m.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		return "placed " + Vision.stateString(st) + " at " + Uses.offset(m, new Vec3(p.getX() + 0.5, p.getY(), p.getZ() + 0.5))
			+ (creative ? " (creative: nothing used up)" : "");
	}

	/** Where a block would go under the crosshair, placed the way the mannequin faces; null when nowhere. */
	static @Nullable BlockPlaceContext placeContext(Mannequin m, ClientLevel level, ItemStack stack) {
		Target t = target(m, level);
		if (t.block() == null) {
			return null;
		}
		BlockPlaceContext ctx = new MannequinPlaceContext(level, stack, t.block());
		return ctx.canPlace() ? ctx : null;
	}

	private static @Nullable BlockPos lastActionPos;
	private static long lastActionMs;

	/** The block the mannequin just broke, placed or used, so hearing can leave out the sound it made. */
	static void markAction(BlockPos p) {
		lastActionPos = p;
		lastActionMs = System.currentTimeMillis();
	}

	static boolean ownSound(Vec3 src) {
		BlockPos p = lastActionPos;
		return p != null && System.currentTimeMillis() - lastActionMs < 1500 && Vec3.atCenterOf(p).distanceTo(src) < 1.5;
	}

	private static void playSound(SoundEvent sound, BlockPos p, float volume, float pitch) {
		markAction(p);
		Avatar.send(String.format(Locale.ROOT, "playsound %s block @a %.1f %.1f %.1f %.2f %.2f",
			sound.location(), p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, volume, pitch));
	}

	/** A placement context that faces the way the mannequin looks, instead of a player's way. */
	private static final class MannequinPlaceContext extends BlockPlaceContext {
		MannequinPlaceContext(ClientLevel level, ItemStack stack, BlockHitResult hit) {
			super(level, null, InteractionHand.MAIN_HAND, stack, hit);
		}

		@Override
		public Direction getHorizontalDirection() {
			return Direction.fromYRot(Motor.yaw());
		}

		@Override
		public float getRotation() {
			return Motor.yaw();
		}

		@Override
		public Direction getNearestLookingDirection() {
			return getNearestLookingDirections()[0];
		}

		@Override
		public Direction[] getNearestLookingDirections() {
			Vec3 d = look();
			Direction[] all = Direction.values().clone();
			Arrays.sort(all, Comparator.comparingDouble(x -> -(x.getStepX() * d.x + x.getStepY() * d.y + x.getStepZ() * d.z)));
			return all;
		}

		@Override
		public boolean isSecondaryUseActive() {
			return Motor.sneak;
		}
	}

	// ---- attacking ----

	private static long lastAttackMs;

	private static double attackSpeed() {
		return Stats.value(Attributes.ATTACK_SPEED);
	}

	/** Ticks until a swing would be at full charge (vanilla's attack strength: 20 / attack speed ticks). */
	static int chargeTicksLeft() {
		double sinceTicks = (System.currentTimeMillis() - lastAttackMs) / 50.0 + 0.5;
		return (int) Math.max(0, Math.ceil(20.0 / attackSpeed() - sinceTicks));
	}

	/**
	 * Aim assist for [attack], for foes only (Body.foe: hostile mobs, and players who hit the mannequin
	 * first): one within reach, inside the camera's view as the mannequin faces now, and not behind a
	 * block. Of those, the one nearest the crosshair. Claude still has to walk up and turn to see it;
	 * the assist only does the last bit of aiming.
	 */
	static @Nullable LivingEntity assistTarget(Mannequin m, ClientLevel level) {
		return assistTarget(m, level, Body::foe);
	}

	/** The aim assist's pick among the given mobs ([attack] with targets) instead of the foes. */
	static @Nullable LivingEntity assistTarget(Mannequin m, ClientLevel level, java.util.function.Predicate<Entity> which) {
		Vec3 eye = m.getEyePosition();
		LivingEntity best = null;
		double bestOff = Double.MAX_VALUE;
		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(ENTITY_REACH + 1), x -> x instanceof LivingEntity && which.test(x))) {
			LivingEntity l = (LivingEntity) e;
			double off = offCrosshair(l);
			if (off < bestOff && canHit(m, level, l, eye) && (inView(l) || inOurSpace(m, l))) {
				best = l;
				bestOff = off;
			}
		}
		return best;
	}

	/** Within reach and with some part of it not behind a block: there is a point to aim at. */
	static boolean canHit(Mannequin m, ClientLevel level, Entity e, Vec3 eye) {
		return aimPoint(m, level, e, eye) != null;
	}

	/**
	* Where to put the crosshair on a mob: a point of its hitbox within reach that no block hides, the
	* way a player aims at whatever part shows. The middle first, then the top of the head, the point
	* nearest the eyes, and the top corners: from a pillar, a zombie at its base often shows only its
	* head past the block's edge. Aiming at a point that's in reach also keeps the crosshair ray from
	* reaching the box just past reach, which would leave [attack] aiming forever.
	*/
	static @Nullable Vec3 aimPoint(Mannequin m, ClientLevel level, Entity e, Vec3 eye) {
		if (e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon d) {
			// Only its parts can be hit; the head first, since it takes the whole hit.
			for (var part : d.getSubEntities()) {
				Vec3 p = aimPoint(m, level, part, eye);
				if (p != null) {
					return p;
				}
			}
			return null;
		}
		AABB box = e.getBoundingBox().inflate(e.getPickRadius());
		Vec3 c = box.getCenter();
		double top = box.maxY - 0.1, in = 0.05;
		Vec3 near = new Vec3(Math.clamp(eye.x, box.minX + in, box.maxX - in), Math.clamp(eye.y, box.minY + in, box.maxY - in),
			Math.clamp(eye.z, box.minZ + in, box.maxZ - in));
		Vec3[] tries = {c, new Vec3(c.x, top, c.z), near, new Vec3(c.x, (c.y + box.maxY) / 2, c.z),
			new Vec3(box.minX + in, top, box.minZ + in), new Vec3(box.minX + in, top, box.maxZ - in),
			new Vec3(box.maxX - in, top, box.minZ + in), new Vec3(box.maxX - in, top, box.maxZ - in)};
		// From a 3-high pillar a mob at its base can show only an outer strip of its head, which none of the
		// points above may hit ([aimAt] at that spot hits, and without these the assist said "nothing to hit", 2026-11-28). So also
		// a 3x3 grid across the top of its head and the middle of each side at shoulder height.
		java.util.List<Vec3> more = new java.util.ArrayList<>(java.util.List.of(tries));
		for (double fx : new double[] {0.15, 0.5, 0.85}) {
			for (double fz : new double[] {0.15, 0.5, 0.85}) {
				more.add(new Vec3(box.minX + fx * box.getXsize(), top, box.minZ + fz * box.getZsize()));
			}
		}
		double shoulder = box.minY + 0.75 * box.getYsize();
		more.addAll(java.util.List.of(new Vec3(box.minX + in, shoulder, c.z), new Vec3(box.maxX - in, shoulder, c.z),
			new Vec3(c.x, shoulder, box.minZ + in), new Vec3(c.x, shoulder, box.maxZ - in)));
		for (Vec3 p : more) {
			if (p.distanceTo(eye) <= ENTITY_REACH
					&& level.clip(new ClipContext(eye, p, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, m)).getType() == HitResult.Type.MISS) {
				return p;
			}
		}
		return null;
	}

	/** Yaw and pitch from the eyes to a point, in Minecraft's angles. */
	static float[] anglesTo(Vec3 eye, Vec3 p) {
		Vec3 d = p.subtract(eye);
		return new float[] {(float) Math.toDegrees(Math.atan2(-d.x, d.z)), (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)))};
	}

	private static double offCrosshair(Entity e) {
		Mannequin m = Avatar.entity();
		float[] a = anglesTo(m.getEyePosition(), e.getBoundingBox().getCenter());
		return Math.hypot(Mth.wrapDegrees(a[0] - Motor.yaw()), a[1] - Motor.pitch());
	}

	/**
	 * Up against the mannequin's own body: a player feels those hits and turns to them, so the aim help may too, in view or
	 * not (2026-12-23; a zombie at the feet in a 1-wide shaft couldn't be hit by one looking up).
	 */
	static boolean inOurSpace(Mannequin m, Entity e) {
		return e.getBoundingBox().intersects(m.getBoundingBox().inflate(0.1));
	}

	/** Inside the picture the camera would take now: the FOV option is vertical, the window gives the width. */
	static boolean inView(Entity e) {
		Minecraft mc = Minecraft.getInstance();
		Mannequin m = Avatar.entity();
		double vHalf = mc.options.fov().get() / 2.0;
		double aspect = (double) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
		double hHalf = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(vHalf)) * aspect));
		// Any part of it: a mob close at the frame's edge shows only a side, and a test of its middle alone misses it.
		AABB box = e.getBoundingBox();
		for (Vec3 p : boxPoints(box)) {
			float[] a = anglesTo(m.getEyePosition(), p);
			if (Math.abs(Mth.wrapDegrees(a[0] - Motor.yaw())) < hHalf && Math.abs(a[1] - Motor.pitch()) < vHalf) {
				return true;
			}
		}
		return false;
	}

	/** The middle and the eight corners (pulled in a little) of a hitbox. */
	static Vec3[] boxPoints(AABB box) {
		double ix = box.getXsize() * 0.1, iy = box.getYsize() * 0.1, iz = box.getZsize() * 0.1;
		Vec3[] out = new Vec3[9];
		out[0] = box.getCenter();
		int i = 1;
		for (int cx = 0; cx < 2; cx++) {
			for (int cy = 0; cy < 2; cy++) {
				for (int cz = 0; cz < 2; cz++) {
					out[i++] = new Vec3(cx == 0 ? box.minX + ix : box.maxX - ix, cy == 0 ? box.minY + iy : box.maxY - iy, cz == 0 ? box.minZ + iz : box.maxZ - iz);
				}
			}
		}
		return out;
	}

	/** True when the crosshair ray, within reach, passes through the entity's hitbox. */
	static boolean onCrosshair(Mannequin m, Entity e) {
		if (e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon d) {
			return Dragon.partOnCrosshair(m, d) != null;
		}
		Vec3 eye = m.getEyePosition();
		return meets(e, 0, eye, eye.add(look().scale(ENTITY_REACH))).isPresent();
	}

	/** One swing, at the given entity or at nothing. */
	static String swingAt(Mannequin m, ClientLevel level, @Nullable Entity target) {
		m.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
		if (target != null && target.typeHolder().is(EntityTypeTags.REDIRECTABLE_PROJECTILE)) {
			// Player.deflectProjectile: a fireball or wind charge hit goes where the hitter looks, at speed 1, and is
			// the hitter's own from then on (ProjectileDeflection.AIM_DEFLECT, AbstractHurtingProjectile.onDeflection).
			Vec3 v = look();
			int[] u = net.minecraft.core.UUIDUtil.uuidToIntArray(m.getUUID());
			Avatar.send(String.format(Locale.ROOT, "data merge entity %s {Motion:[%.4fd,%.4fd,%.4fd],Owner:[I;%d,%d,%d,%d],acceleration_power:0.1d}",
				target.getUUID(), v.x, v.y, v.z, u[0], u[1], u[2], u[3]));
			Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.player.attack.nodamage player @a %.2f %.2f %.2f", m.getX(), m.getY(), m.getZ()));
			lastAttackMs = System.currentTimeMillis();
			Uses.returned(target);
			return "hit the " + Body.who(target) + " back the way you're looking";
		}
		long now = System.currentTimeMillis();
		ItemStack w = Inventory.held();
		double damage = spinDamage > 0 ? spinDamage : Stats.value(Attributes.ATTACK_DAMAGE); // the weapon's modifiers, Strength, Weakness
		double speed = Stats.value(Attributes.ATTACK_SPEED); // Haste and Mining Fatigue change it as well
		float charge = (float) Math.clamp(((now - lastAttackMs) / 50.0 + 0.5) / (20.0 / speed), 0.0, 1.0);
		lastAttackMs = now;
		if (w.has(DataComponents.PIERCING_WEAPON) && spinDamage <= 0) {
			return jab(m, level, w, damage, charge);
		}
		if (target == null) {
			return String.format(Locale.ROOT, "swung at nothing (charge %.0f%%)", charge * 100);
		}
		double bonus = enchantBonus(level, w, target);
		double scaled = damage * (0.2 + charge * charge * 0.8); // Player.baseDamageScaleFactor
		double dealt = scaled;
		// Player.attack: a full-strength hit while sprinting is a knockback hit, and Player.canCriticalAttack wants
		// the attacker falling (fallDistance > 0) and not sprinting, so a hit is one or the other, never both.
		boolean full = charge > 0.9f;
		boolean sprintHit = full && Motor.sprintingNow;
		boolean crit = full && !m.onGround() && !m.isInWater() && Body.falling() && !Motor.sprintingNow;
		if (crit) {
			dealt *= 1.5;
		}
		dealt += bonus * charge;
		// MaceItem.getAttackDamageBonus: falling over 1.5 blocks makes a smash, 4 a block for the first 3, 2 a block to 8,
		// then 1 a block, plus Density's 0.5 a level a block. Not multiplied by a crit.
		double fell = Body.fallDistance();
		boolean smash = w.getItem() instanceof net.minecraft.world.item.MaceItem && fell > 1.5 && !(target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart);
		if (smash) {
			dealt += fell <= 3 ? 4 * fell : fell <= 8 ? 12 + 2 * (fell - 3) : 22 + fell - 8;
			dealt += 0.5 * enchantLevel(level, Enchantments.DENSITY, w) * fell;
		}
		var weapon = w.get(DataComponents.WEAPON); // vanilla ItemStack.postHurtEnemy
		if (target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon || target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart) {
			var d = target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart p ? p.parentMob : (net.minecraft.world.entity.boss.enderdragon.EnderDragon) target;
			var part = target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart p ? p : Dragon.partOnCrosshair(m, d);
			String what = part == null ? "no part of it was under the crosshair" : Dragon.hit(m, d, part, (float) dealt, false);
			if (part != null && !Actions.creative() && weapon != null && weapon.itemDamagePerAttack() > 0) {
				Inventory.damageHeld(weapon.itemDamagePerAttack(), level);
			}
			Hunger.exhaust(0.1f);
			return String.format(Locale.ROOT, "hit %s: %s%s (charge %.0f%%)", Body.who(d), what, crit ? ", critical" : "", charge * 100);
		}
		boolean hurts = wouldHurt(target, dealt);
		if (target instanceof Player pl && !smash) {
			// Its own hit decides what gets through, so the full knockback and fire go with it.
			playerHit(m, level, pl, dealt, Stats.value(Attributes.ATTACK_KNOCKBACK) + enchantLevel(level, Enchantments.KNOCKBACK, w) + (sprintHit ? 0.5 : 0),
				enchantLevel(level, Enchantments.FIRE_ASPECT, w));
		} else {
			Avatar.send(String.format(Locale.ROOT, "damage %s %.2f minecraft:%s by %s", target.getUUID(), dealt, smash ? "mace_smash" : "mob_attack", m.getUUID()));
		}
		Body.noteOurHit(target, (float) dealt);
		// Motions to set once everything that moves something has had its say (the hit, the sweep, the smash, Wind
		// Burst): each is worked out from the one before, as the server adds them up in one tick.
		java.util.Map<Entity, Vec3> moved = new java.util.LinkedHashMap<>();
		if (hurts && target instanceof LivingEntity le && !(target instanceof Player)) {
			moved.put(target, baseKnockback(m, le)); // the /damage command's own knockback, which a Motion set would undo
		}
		// Player.attack once the hit lands (wasHurt): extra knockback in the swinger's facing, Knockback's level plus 0.5
		// for a sprint hit (getKnockback, causeExtraKnockback); a player gets it from playerHit's stand-in. Then the
		// sweep, then the weapon's post-attack enchantments.
		double extra = hurts ? Stats.value(Attributes.ATTACK_KNOCKBACK) + enchantLevel(level, Enchantments.KNOCKBACK, w) + (sprintHit ? 0.5 : 0) : 0;
		if (extra > 0) {
			if (moved.containsKey(target)) {
				moved.put(target, facingKnockback((LivingEntity) target, moved.get(target), extra));
			}
			Motor.knockbackHitSlowdown();
		}
		Vec3 mv = Motor.movement();
		double maxSweep = Stats.value(Attributes.MOVEMENT_SPEED) * 2.5; // Player.isSweepAttack: not moving faster than getSpeed() x 2.5
		boolean sweep = hurts && full && !crit && !sprintHit && m.onGround() && w.is(net.minecraft.tags.ItemTags.SWORDS) && mv.horizontalDistanceSqr() < maxSweep * maxSweep;
		int swept = sweep ? sweep(m, level, w, target, scaled, charge, moved) : 0;
		if (hurts) {
			postAttack(m, level, w, target, moved);
		}
		if (smash) {
			smashEffects(m, level, target, fell, hurts && enchantLevel(level, Enchantments.WIND_BURST, w) > 0 && !m.isFallFlying() ? enchantLevel(level, Enchantments.WIND_BURST, w) : 0, moved);
		}
		setMotions(moved);
		if (!Actions.creative() && weapon != null && weapon.itemDamagePerAttack() > 0) {
			Inventory.damageHeld(weapon.itemDamagePerAttack(), level);
		}
		Hunger.exhaust(0.1f);
		String name = Body.who(target);
		return String.format(Locale.ROOT, "hit %s for %.1f%s%s (charge %.0f%%)", name, dealt,
			smash ? String.format(Locale.ROOT, ", a smash after falling %.1f blocks", fell) : crit ? ", critical" : sprintHit ? ", sprint knockback" : "",
			swept > 0 ? ", the sweep caught " + swept + " more" : "", charge * 100);
	}

	/** A Riptide spin's hit (Riptide.tick): Player.attack with autoSpinAttackDmg, 8, as the base damage. */
	private static double spinDamage;

	static String spinHit(Mannequin m, ClientLevel level, Entity target) {
		spinDamage = 8;
		try {
			return swingAt(m, level, target);
		} finally {
			spinDamage = 0;
		}
	}

	/**
	 * A hit on a player, dealt by a stand-in (since 2026-12-03). The /damage command can't set a player on fire
	 * or push one further (a player's NBT and motion can't be written), but a mob's own hit can: Mob.doHurtTarget
	 * (Mob.java:1380) runs the held weapon's post-attack enchantments (Fire Aspect's ignite, for its time and the victim's
	 * burning_time) and causeExtraKnockback, which a player gets too. So an endermite (tiny, calls no reinforcements,
	 * doesn't burn in daylight) appears with its AI off at the player's feet, 0.6 toward the mannequin so the hit's own
	 * knockback points away from it, facing the way the mannequin faces. It holds a stick with only the weapon's Fire
	 * Aspect; its attack_damage is the hit's damage and its attack_knockback the extra knockback. A 0-damage hit "by" the
	 * player gives it its target (HurtByTargetGoal); then its AI goes on, and the target and melee goals start in the same
	 * AI tick (the target selector runs first, Mob.java:726-730) and it swings. The hit "by" the player comes a tick after
	 * the summon: HurtByTargetGoal ignores a hurt stamped with tickCount 0. The AI stays off until then because
	 * MeleeAttackGoal.canUse runs at most once a second and stamps that check even without a target: summoned with its
	 * AI on, it hit 1.6 s late (tested 2026-12-03). A few ticks later it loses its name and goes below the world, where
	 * it dies out of sight with nothing to drop. Invisible, silent, named as the mannequin for a death message.
	 * A mob's damage to a player scales with difficulty and a player's doesn't (DamageSource.scalesWithDifficulty: a
	 * living non-player attacker, which the mannequin's own /damage is too), so the damage sent is what comes
	 * out unscaled. On Peaceful a mob deals a player nothing and no hostile mob can be summoned, so there a hit on a
	 * player does nothing.
	 */
	static void playerHit(Mannequin m, ClientLevel level, Player p, double damage, double knockback, int fireAspect) {
		java.util.UUID id = java.util.UUID.randomUUID();
		int[] u = net.minecraft.core.UUIDUtil.uuidToIntArray(id);
		Vec3 me = Motor.serverPos(m);
		Vec3 toMe = new Vec3(me.x - p.getX(), 0, me.z - p.getZ());
		// 0.6 out: in reach (a mob's attack box reaches 0.83 past its own) but clear of the player's box, so its body
		// doesn't shove the player (0.3 out, it pushed the player 0.26 when it didn't swing, 2026-12-03).
		Vec3 at = p.position().add(toMe.lengthSqr() > 1.0E-6 ? toMe.normalize().scale(0.6) : Vec3.ZERO);
		double send = switch (level.getDifficulty()) { // Player.hurtServer's scaling, undone
			case HARD -> damage * 2.0 / 3.0;
			case EASY -> damage <= 2.0 ? damage : 2.0 * (damage - 1.0);
			default -> damage;
		};
		String stick = fireAspect <= 0 ? "" : ",equipment:{mainhand:{id:\"minecraft:stick\",count:1,components:{\"minecraft:enchantments\":{\"minecraft:fire_aspect\":"
			+ fireAspect + "}}}},drop_chances:{mainhand:0.0f}";
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:endermite %.3f %.3f %.3f {UUID:[I;%d,%d,%d,%d],NoAI:1b,Silent:1b,PersistenceRequired:1b,"
				+ "Rotation:[%.1ff,0.0f],CustomName:%s,Tags:[\"mc2p_proxy\"],active_effects:[{id:\"minecraft:invisibility\",duration:100,show_particles:0b}],"
				+ "attributes:[{id:\"minecraft:attack_damage\",base:%.4fd},{id:\"minecraft:attack_knockback\",base:%.4fd}]%s}",
			at.x, at.y, at.z, u[0], u[1], u[2], u[3], Motor.yaw(), net.minecraft.nbt.StringTag.quoteAndEscape(m.getName().getString()),
			send, Math.min(5.0, Math.max(0.0, knockback)), stick));
		// Two client ticks later: HurtByTargetGoal reacts only when the hurt's timestamp (the mob's tickCount) differs from
		// its own, which starts at 0, so a mob hurt on the tick it appears never takes the target; one client tick
		// didn't always put a server tick between them (1 hit in 3 missed, 2026-12-03).
		Actions.later(2, () -> {
			Avatar.send("damage " + id + " 0 minecraft:player_attack by " + p.getUUID());
			Avatar.send("data merge entity " + id + " {NoAI:0b}");
		});
		// Gone 7 ticks after the summon, nameless first (a named mob's death below the world is logged as "Named entity
		// ... died"). If the player shows no hurt by then (hurtTime, from its damage event), the stand-in didn't swing,
		// and the hit goes in as /damage so it isn't lost, without the fire or extra knockback.
		Actions.later(7, () -> {
			Avatar.send("data remove entity " + id + " CustomName");
			Avatar.send(String.format(Locale.ROOT, "tp %s %.1f -1000 %.1f", id, at.x, at.z));
			if (p.isAlive() && p.hurtTime <= 0) {
				Mc2pClient.LOG.info("mc2p: the stand-in didn't swing at {}; the hit goes in as /damage", p.getName().getString());
				Avatar.send(String.format(Locale.ROOT, "damage %s %.2f minecraft:mob_attack by %s", p.getUUID(), send, m.getUUID()));
			}
		});
	}

	/**
	 * The damage enchantments' bonus against this target (each one's "minecraft:damage" effect): Sharpness 0.5 a level
	 * + 0.5; Smite, Bane of Arthropods and Impaling 2.5 a level against #sensitive_to_smite, _bane_of_arthropods and
	 * _impaling.
	 */
	static double enchantBonus(ClientLevel level, ItemStack w, Entity target) {
		double bonus = 0;
		int sharp = enchantLevel(level, Enchantments.SHARPNESS, w);
		if (sharp > 0) {
			bonus += 0.5 * sharp + 0.5;
		}
		if (target.typeHolder().is(EntityTypeTags.SENSITIVE_TO_SMITE)) {
			bonus += 2.5 * enchantLevel(level, Enchantments.SMITE, w);
		}
		if (target.typeHolder().is(EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS)) {
			bonus += 2.5 * enchantLevel(level, Enchantments.BANE_OF_ARTHROPODS, w);
		}
		if (target.typeHolder().is(EntityTypeTags.SENSITIVE_TO_IMPALING)) {
			bonus += 2.5 * enchantLevel(level, Enchantments.IMPALING, w);
		}
		return bonus;
	}

	/**
	 * Whether a hit gets through LivingEntity.hurtServer's cooldown: within 10 ticks of its last full hit (which the
	 * client sees as hurtTime, set by the damage event), only more damage than that hit did counts. The last hit's
	 * damage is known when it was ours or a Mobs poke (0).
	 */
	static boolean wouldHurt(Entity t, double dealt) {
		if (!(t instanceof LivingEntity l) || l.hurtTime <= 0) {
			return true;
		}
		if (Mobs.pokedWithin(t, 12)) {
			return dealt > 0;
		}
		Float last = Body.lastOurHit(t);
		return last != null && dealt > last;
	}

	/**
	 * The weapon's post-attack enchantments on a victim the hit got through to (EnchantmentHelper.doPostAttackEffects,
	 * the "enchanted: attacker" effects, all needing a direct hit, which a swing is):
	 * - Fire Aspect (fire_aspect.json): ignites for 4 s a level, times the victim's burning_time (LivingEntity.igniteForTicks:
	 *   Fire Protection shortens it). The NBT can only be set on a mob; a player is lit by playerHit's stand-in.
	 * - Bane of Arthropods on #sensitive_to_bane_of_arthropods: Slowness IV for 1.5 s up to 1.5 + 0.5 a level past the
	 *   first (ApplyMobEffect picks the time evenly between). /effect only takes whole seconds, so the time rounds up or
	 *   down at random by its fraction: the same average.
	 * Wind Burst is the smash's (smashEffects). The local player is never given anything.
	 */
	private static void postAttack(Mannequin m, ClientLevel level, ItemStack w, Entity victim, java.util.Map<Entity, Vec3> moved) {
		if (victim == Minecraft.getInstance().player || !(victim instanceof LivingEntity)) {
			return;
		}
		int fire = enchantLevel(level, Enchantments.FIRE_ASPECT, w);
		if (fire > 0 && !(victim instanceof Player)) {
			int ticks = (int) Math.ceil(80 * fire * ((LivingEntity) victim).getAttributeValue(Attributes.BURNING_TIME));
			Avatar.send("data merge entity " + victim.getUUID() + " {Fire:" + ticks + "s}");
		}
		int bane = enchantLevel(level, Enchantments.BANE_OF_ARTHROPODS, w);
		if (bane > 0 && victim.typeHolder().is(EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS)) {
			double secs = 1.5 + Math.random() * 0.5 * (bane - 1);
			int whole = (int) Math.floor(secs);
			if (Math.random() < secs - whole) {
				whole++;
			}
			Avatar.send("effect give " + victim.getUUID() + " minecraft:slowness " + Math.max(1, whole) + " 3");
		}
	}

	/**
	 * Player.doSweepAttack, after a full-strength, non-critical, non-sprint sword hit on the ground while not moving
	 * faster than a walk: every living thing within 1 block sideways and 0.25 up or down of the target's box, and within
	 * 3 blocks of the swinger, not on its team and not a marker armor stand, takes 1 + sweeping_damage_ratio x the
	 * hit's base damage (Sweeping Edge makes the ratio level/(level+1)) plus its own enchantment bonus, times the charge.
	 * Each is knocked 0.4 the way the swinger faces, on top of the hit's own knockback, and gets the post-attack
	 * enchantments. Vanilla plays the sweep sound and particle. The local player is left out.
	 */
	private static int sweep(Mannequin m, ClientLevel level, ItemStack w, Entity target, double scaled, float charge, java.util.Map<Entity, Vec3> moved) {
		double base = 1 + Stats.value(Attributes.SWEEPING_DAMAGE_RATIO) * scaled;
		Vec3 me = Motor.serverPos(m);
		int n = 0;
		for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, target.getBoundingBox().inflate(1.0, 0.25, 1.0))) {
			if (e == m || e == target || e == Minecraft.getInstance().player || !e.isAlive() || e.isSpectator() || m.isAlliedTo(e)
					|| e instanceof net.minecraft.world.entity.decoration.ArmorStand a && a.isMarker() || e.distanceToSqr(me) >= 9.0) {
				continue;
			}
			double d = (base + enchantBonus(level, w, e)) * charge;
			boolean hurts = wouldHurt(e, d);
			if (e instanceof Player pl) {
				playerHit(m, level, pl, d, 0.4, enchantLevel(level, Enchantments.FIRE_ASPECT, w));
				Body.noteOurHit(e, (float) d);
				n++;
				continue;
			}
			Avatar.send(String.format(Locale.ROOT, "damage %s %.2f minecraft:mob_attack by %s", e.getUUID(), d, m.getUUID()));
			Body.noteOurHit(e, (float) d);
			n++;
			if (hurts) {
				if (!(e instanceof Player)) {
					moved.put(e, facingKnockback(e, baseKnockback(m, e), 0.4));
				}
				postAttack(m, level, w, e, moved);
			}
		}
		float yaw = Motor.yaw() * Mth.DEG_TO_RAD;
		double dx = -Mth.sin(yaw), dz = Mth.cos(yaw);
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.player.attack.sweep player @a %.2f %.2f %.2f", me.x, me.y, me.z));
		Avatar.send(String.format(Locale.ROOT, "particle minecraft:sweep_attack %.2f %.2f %.2f %.3f 0 %.3f 0 0", me.x + dx, me.y + m.getBbHeight() * 0.5, me.z + dz, dx, dz));
		return n;
	}

	/**
	 * A spear's attack (PiercingWeapon.attack): everything along the weapon's reach (its ATTACK_RANGE, ProjectileUtil.
	 * getHitEntitiesAlong: from the minimum to the maximum reach plus the swinger's own forward speed, each box grown
	 * by the hitbox margin, blocks stopping it) takes a stab (LivingEntity.stabAttack as a Player runs it): the base
	 * damage scaled by the charge, its enchantment bonus too, no crits; a knockback of 0.4 the way the swinger faces
	 * and another of Knockback's level, and a rider is knocked off its mount if the weapon dismounts. Then the
	 * post-piercing enchantment, Lunge, whether it hit or not.
	 */
	private static String jab(Mannequin m, ClientLevel level, ItemStack w, double damage, float charge) {
		var pw = w.get(DataComponents.PIERCING_WEAPON);
		var range = w.get(DataComponents.ATTACK_RANGE);
		Vec3 eye = m.getEyePosition(), look = look();
		double min = range != null ? Actions.creative() ? range.minCreativeReach() : range.minReach() : 0;
		double max = range != null ? Actions.creative() ? range.maxCreativeReach() : range.maxReach() : ENTITY_REACH;
		float margin = range != null ? range.hitboxMargin() : 0f;
		Vec3 from = eye.add(look.scale(min)), to = eye.add(look.scale(max + Math.max(0, Motor.movement().dot(look))));
		BlockHitResult wall = level.clip(new ClipContext(eye, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, m));
		List<String> hit = new ArrayList<>();
		java.util.Map<Entity, Vec3> moved = new java.util.LinkedHashMap<>();
		if (wall.getType() == HitResult.Type.MISS || eye.distanceToSqr(wall.getLocation()) >= eye.distanceToSqr(from)) {
			if (wall.getType() != HitResult.Type.MISS) {
				to = wall.getLocation();
			}
			double kb = Stats.value(Attributes.ATTACK_KNOCKBACK) + enchantLevel(level, Enchantments.KNOCKBACK, w);
			AABB area = AABB.ofSize(from, margin, margin, margin).expandTowards(to.subtract(from)).inflate(1.0);
			for (Entity e : level.getEntities(m, area, x -> x instanceof LivingEntity && x.isAlive() && !x.isSpectator() && x != Minecraft.getInstance().player)) {
				AABB box = e.getBoundingBox().inflate(margin);
				if (!box.contains(from) && box.clip(from, to).isEmpty()) {
					continue;
				}
				double d = damage * (0.2 + charge * charge * 0.8) + enchantBonus(level, w, e) * charge;
				boolean hurts = wouldHurt(e, d);
				if (e instanceof Player pl) {
					playerHit(m, level, pl, d, pw != null && pw.dealsKnockback() ? 0.4 + kb : 0, enchantLevel(level, Enchantments.FIRE_ASPECT, w));
				} else {
					Avatar.send(String.format(Locale.ROOT, "damage %s %.2f minecraft:mob_attack by %s", e.getUUID(), d, m.getUUID()));
				}
				Body.noteOurHit(e, (float) d);
				if (pw != null && pw.dealsKnockback() && !(e instanceof Player)) {
					LivingEntity le = (LivingEntity) e;
					Vec3 v = hurts ? baseKnockback(m, le) : le.getDeltaMovement();
					moved.put(e, facingKnockback(le, facingKnockback(le, v, 0.4), kb));
					Motor.knockbackHitSlowdown();
				}
				if (pw != null && pw.dismounts() && e.isPassenger() && !e.typeHolder().is(EntityTypeTags.CANNOT_BE_DISMOUNTED_BY_ITEM_USAGE)) {
					Avatar.send("ride " + e.getUUID() + " dismount");
				}
				if (hurts) {
					postAttack(m, level, w, e, moved);
					var weapon = w.get(DataComponents.WEAPON);
					if (!Actions.creative() && weapon != null && weapon.itemDamagePerAttack() > 0) {
						Inventory.damageHeld(weapon.itemDamagePerAttack(), level);
					}
				}
				Hunger.exhaust(0.1f);
				hit.add(Body.who(e) + String.format(Locale.ROOT, " for %.1f", d));
			}
		}
		setMotions(moved);
		Vec3 me = Motor.serverPos(m);
		if (pw != null && !hit.isEmpty()) {
			pw.hitSound().ifPresent(s -> Avatar.send(String.format(Locale.ROOT, "playsound %s player @a %.2f %.2f %.2f", s.value().location(), me.x, me.y, me.z)));
		}
		if (pw != null) {
			pw.sound().ifPresent(s -> Avatar.send(String.format(Locale.ROOT, "playsound %s player @a %.2f %.2f %.2f", s.value().location(), me.x, me.y, me.z)));
		}
		String lunged = lunge(m, level, w);
		return (hit.isEmpty() ? "jabbed at nothing" : "jabbed " + String.join(", ", hit))
			+ String.format(Locale.ROOT, " (charge %.0f%%)", charge * 100) + (lunged != null ? "; " + lunged : "");
	}

	/**
	 * Lunge (lunge.json, post_piercing_attack): unless riding, gliding or in water, and for a player only in creative or
	 * with 7 or more food: the spear takes 1 wear, 4 exhaustion a level, a push of 0.458 a level along the
	 * horizontal part of where it looks (apply_impulse, direction forward, coordinate_scale 1 0 1), and the level's
	 * lunge sound.
	 */
	private static @Nullable String lunge(Mannequin m, ClientLevel level, ItemStack w) {
		int lv = enchantLevel(level, Enchantments.LUNGE, w);
		boolean creative = Actions.creative();
		if (lv <= 0 || m.isPassenger() || m.isFallFlying() || m.isInWater() || !creative && Hunger.food < 7) {
			return null;
		}
		if (!creative) {
			Inventory.damageHeld(1, level);
			Hunger.exhaust(4f * lv);
		}
		Vec3 look = look();
		Motor.push(look.x * 0.458 * lv, 0, look.z * 0.458 * lv);
		Vec3 me = Motor.serverPos(m);
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.spear.lunge_%d player @a %.2f %.2f %.2f", Math.min(lv, 3), me.x, me.y, me.z));
		return "lunged forward";
	}

	/**
	 * MaceItem.hurtEnemy and postHurtEnemy: the smasher stops falling (its upward motion set to 0.01) and takes no fall
	 * damage for the height it fell; a ground or air smash sound; everything else within 3.5 of the target, except tamed
	 * pets of its own, is thrown up 0.7 and away by (3.5 - distance) x 0.7, doubled after a fall over 5. Players' motion
	 * can't be set by command, so they aren't thrown.
	 * Wind Burst (wind_burst.json, a post-attack effect on the attacker when its fall was 1.5 or more and it isn't
	 * gliding) is an explosion at the smasher's feet: radius 3.5, no damage, a knockback multiplier of 1.2, 1.75, 2.2 by
	 * level. ServerExplosion.hurtEntities pushes everything within twice the radius by (1 - distance / 7) x how much of
	 * it the blast sees x the multiplier, from the center toward its eyes: the smasher itself straight up by the full
	 * multiplier, which is the bounce.
	 */
	private static void smashEffects(Mannequin m, ClientLevel level, Entity target, double fell, int windBurst, java.util.Map<Entity, Vec3> moved) {
		Vec3 own = Motor.velocity();
		double up = 0.01;
		Vec3 center = Motor.serverPos(m);
		float mult = windBurst <= 0 ? 0 : windBurst <= 3 ? new float[] {1.2f, 1.75f, 2.2f}[windBurst - 1] : 1.5f + 0.35f * (windBurst - 1);
		if (windBurst > 0 && !m.isPassenger()) { // 26.4: explosions don't push passengers (Entity.isPushedByExplosions)
			up += mult * (1 - m.getAttributeValue(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE));
		}
		Avatar.send(String.format(Locale.ROOT, "data merge entity %s {Motion:[%.4fd,%.4fd,%.4fd],fall_distance:0d}", m.getUUID(), own.x, up, own.z));
		Uses.startImpulse(m.position(), null);
		String sound = target.onGround() ? fell > 5 ? "item.mace.smash_ground_heavy" : "item.mace.smash_ground" : "item.mace.smash_air";
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:%s player @a %.2f %.2f %.2f", sound, m.getX(), m.getY(), m.getZ()));
		for (Entity e : level.getEntities(target, target.getBoundingBox().inflate(3.5), x -> x instanceof LivingEntity && x != m && !(x instanceof Player)
				&& !x.isSpectator() && !(x instanceof net.minecraft.world.entity.TamableAnimal t && t.isTame() && m.getUUID().equals(t.getOwnerReference() != null ? t.getOwnerReference().getUUID() : null)))) {
			Vec3 dir = e.position().subtract(target.position());
			if (dir.lengthSqr() > 3.5 * 3.5) {
				continue;
			}
			double power = (3.5 - dir.length()) * 0.7 * (fell > 5 ? 2 : 1) * (1 - ((LivingEntity) e).getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
			if (power <= 0) {
				continue;
			}
			Vec3 k = dir.normalize().scale(power), v = moved.getOrDefault(e, e.getDeltaMovement());
			moved.put(e, new Vec3(v.x + k.x, v.y + 0.7, v.z + k.z));
		}
		if (windBurst <= 0) {
			return;
		}
		for (Entity e : level.getEntities(m, new AABB(center, center).inflate(7.0 + 1), x -> !(x instanceof Player) && !x.isSpectator() && !x.isPassenger())) {
			double dist = Math.sqrt(e.distanceToSqr(center)) / 7.0;
			if (dist > 1.0) {
				continue;
			}
			Vec3 dir = (e instanceof net.minecraft.world.entity.item.PrimedTnt ? e.position() : e.getEyePosition()).subtract(center).normalize();
			double resist = e instanceof LivingEntity le ? le.getAttributeValue(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE) : 0;
			double power = (1 - dist) * net.minecraft.world.level.ServerExplosion.getSeenPercent(center, e) * mult * (1 - resist);
			if (power > 0) {
				Vec3 v = moved.getOrDefault(e, e.getDeltaMovement());
				moved.put(e, v.add(dir.scale(power)));
			}
		}
		windTrigger(level, center, 3.5f);
		Avatar.send(String.format(Locale.ROOT, "particle minecraft:gust_emitter_large %.2f %.2f %.2f 0 0 0 0 1", center.x, center.y, center.z));
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.wind_charge.wind_burst player @a %.2f %.2f %.2f", center.x, center.y, center.z));
	}

	/**
	 * The blocks Wind Burst's explosion triggers (wind_burst.json, block_interaction "trigger"). Which ones:
	 * ServerExplosion.calculateExplodedPositions, copied: rays toward the 16x16x16 cube's surface, each with power
	 * radius x 0.7-1.3, losing (resistance + 0.3) x 0.3 at each block that isn't air and 0.225 a 0.3 step;
	 * #blocks_wind_charge_explosions resist 3600000 (SimpleExplosionDamageCalculator). What they do is each block's
	 * onExplosionHit when the explosion can trigger blocks: a button pressed, a lever flipped, a door, trapdoor or fence
	 * gate opened or shut unless powered (doors and trapdoors only if their set opens by wind charge, which iron's
	 * doesn't), a lit candle put out. Not copied: bells ringing and beehives angering their bees.
	 */
	private static void windTrigger(ClientLevel level, Vec3 center, float radius) {
		java.util.Set<BlockPos> hit = new java.util.HashSet<>();
		java.util.Random random = new java.util.Random();
		for (int xx = 0; xx < 16; xx++) {
			for (int yy = 0; yy < 16; yy++) {
				for (int zz = 0; zz < 16; zz++) {
					if (xx != 0 && xx != 15 && yy != 0 && yy != 15 && zz != 0 && zz != 15) {
						continue;
					}
					double xd = xx / 15.0F * 2.0F - 1.0F, yd = yy / 15.0F * 2.0F - 1.0F, zd = zz / 15.0F * 2.0F - 1.0F;
					double len = Math.sqrt(xd * xd + yd * yd + zd * zd);
					xd /= len;
					yd /= len;
					zd /= len;
					float power = radius * (0.7F + random.nextFloat() * 0.6F);
					double xp = center.x, yp = center.y, zp = center.z;
					while (power > 0.0F) {
						BlockPos pos = BlockPos.containing(xp, yp, zp);
						if (!level.isInWorldBounds(pos)) {
							break;
						}
						BlockState block = level.getBlockState(pos);
						var fluid = level.getFluidState(pos);
						if (!block.isAir() || !fluid.isEmpty()) {
							float res = block.is(net.minecraft.tags.BlockTags.BLOCKS_WIND_CHARGE_EXPLOSIONS) ? 3600000.0F
								: Math.max(block.getBlock().getExplosionResistance(), fluid.getExplosionResistance());
							power -= (res + 0.3F) * 0.3F;
						}
						if (power > 0.0F) {
							hit.add(pos);
						}
						xp += xd * 0.3F;
						yp += yd * 0.3F;
						zp += zd * 0.3F;
						power -= 0.22500001F;
					}
				}
			}
		}
		for (BlockPos p : hit) {
			BlockState s = level.getBlockState(p);
			String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
			if (s.getBlock() instanceof ButtonBlock && !s.getValue(BlockStateProperties.POWERED)) {
				pressButton(p, s);
			} else if (s.getBlock() instanceof LeverBlock) {
				flipLever(p, s);
			} else if (s.getBlock() instanceof net.minecraft.world.level.block.DoorBlock door) {
				if (s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER && door.type().canOpenByWindCharge()
						&& !s.getValue(BlockStateProperties.POWERED)) {
					toggleOpen(level, p, s);
				}
			} else if (s.getBlock() instanceof net.minecraft.world.level.block.TrapDoorBlock) {
				if (!s.is(Blocks.IRON_TRAPDOOR) && !s.getValue(BlockStateProperties.POWERED)) {
					toggleOpen(level, p, s);
				}
			} else if (s.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock) {
				if (!s.getValue(BlockStateProperties.POWERED)) {
					toggleOpen(level, p, s);
				}
			} else if (s.getBlock() instanceof net.minecraft.world.level.block.AbstractCandleBlock && s.getValue(BlockStateProperties.LIT)) {
				Avatar.send("setblock " + xyz + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.LIT, false)));
				Avatar.send("playsound minecraft:block.candle.extinguish block @a " + xyz);
			}
		}
	}

	private static void setMotions(java.util.Map<Entity, Vec3> moved) {
		for (var en : moved.entrySet()) {
			Vec3 v = en.getValue();
			Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", en.getKey().getUUID(), v.x, v.y, v.z));
		}
	}

	/** The target's motion after the /damage command's own knockback (LivingEntity.dealDefaultKnockback, 0.4 away from the hitter). */
	private static Vec3 baseKnockback(Mannequin m, LivingEntity t) {
		double keep = 1.0 - t.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE);
		Vec3 me = Motor.serverPos(m);
		return knock(t.getDeltaMovement(), 0.4 * keep, me.x - t.getX(), me.z - t.getZ(), t.onGround());
	}

	/** One more LivingEntity.knockback of this strength the way the swinger faces (Player.causeExtraKnockback). */
	private static Vec3 facingKnockback(LivingEntity t, Vec3 v, double strength) {
		double keep = 1.0 - t.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE);
		float yaw = Motor.yaw() * Mth.DEG_TO_RAD;
		return knock(v, strength * keep, Mth.sin(yaw), -Mth.cos(yaw), t.onGround()); // both run in one server tick, before the target moves
	}

	private static Vec3 knock(Vec3 v, double power, double xd, double zd, boolean ground) {
		if (power <= 0 || xd * xd + zd * zd < 1.0E-5) {
			return v;
		}
		Vec3 d = new Vec3(xd, 0, zd).normalize().scale(power);
		return new Vec3(v.x / 2.0 - d.x, ground ? Math.min(0.4, v.y / 2.0 + power) : v.y, v.z / 2.0 - d.z);
	}

	// ---- using things ----

	/** An opened container, for mc2p_inventory take and put. */
	static BlockPos openContainer;
	static CompoundTag[] containerItems = new CompoundTag[0];

	/** Right click on whatever is under the crosshair. */
	static String use(Mannequin m, ClientLevel level, boolean creative) {
		if (failedAim != null) {
			return "your last aim failed (" + failedAim + "); nothing used or placed";
		}
		m.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
		String used = useBlock(m, level);
		if (used != null) {
			return used;
		}
		String placed = place(m, level, creative);
		return placed != null ? placed : "nothing to use there";
	}

	/** Doors, levers, buttons and containers. Null when the crosshair isn't on one (or sneaking). */
	static @Nullable String useBlock(Mannequin m, ClientLevel level) {
		if (failedAim != null) {
			return null; // the crosshair is wherever it was before the failed aim: no block there counts (eating, a bow still work)
		}
		Target t = target(m, level);
		if (t.block() != null && !Motor.sneak) {
			BlockPos p = t.block().getBlockPos();
			BlockState s = level.getBlockState(p);
			String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
			markAction(p);
			if (s.is(Blocks.DRAGON_EGG)) {
				return Dragon.eggTeleport(level, p); // DragonEggBlock.useWithoutItem
			}
			String bed = Bed.use(m, level, p, s);
			if (bed != null) {
				return bed;
			}
			if (s.hasProperty(BlockStateProperties.OPEN) && !s.is(Blocks.IRON_DOOR) && !s.is(Blocks.IRON_TRAPDOOR)) {
				return toggleOpen(level, p, s);
			}
			if (s.getBlock() instanceof LeverBlock) {
				return flipLever(p, s);
			}
			if (s.getBlock() instanceof ButtonBlock && !s.getValue(BlockStateProperties.POWERED)) {
				return pressButton(p, s);
			}
			// Components a player tunes by right-clicking: their own action comes before placing the held block, as in
			// vanilla (BlockBehaviour.useItemOn passes to useWithoutItem), unless sneaking.
			if (s.getBlock() instanceof net.minecraft.world.level.block.RepeaterBlock) {
				return tuneRepeater(p, s);
			}
			if (s.getBlock() instanceof net.minecraft.world.level.block.ComparatorBlock) {
				return switchComparator(level, p, s);
			}
			if (s.getBlock() instanceof net.minecraft.world.level.block.DaylightDetectorBlock) {
				return invertDaylight(level, p, s);
			}
			if (s.getBlock() instanceof net.minecraft.world.level.block.NoteBlock) {
				return tuneNote(level, p, s);
			}
			// RespawnAnchorBlock.useWithoutItem: a charged anchor sets the spawn point where anchors work (the Nether) and
			// explodes anywhere else; the block's own action, whatever is held, except glowstone while it can still take a
			// charge (useItemOn, in BlockUses).
			if (s.getBlock() instanceof net.minecraft.world.level.block.RespawnAnchorBlock
				&& s.getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE) > 0
				&& !(Inventory.held().is(net.minecraft.world.item.Items.GLOWSTONE) && s.getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE) < 4)) {
				if (!level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.RESPAWN_ANCHOR_WORKS, p)) {
					return Spawn.explode(level, p, p);
				}
				if (Spawn.isSet(p)) {
					return "this respawn anchor is already your spawn point";
				}
				Spawn.set(level, p, "anchor");
				Avatar.send("playsound minecraft:block.respawn_anchor.set_spawn block @a " + xyz);
				return "respawn point set at the anchor (" + s.getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE)
					+ " charges: each respawn spends one)";
			}
			if (level.getBlockEntity(p) instanceof BaseContainerBlockEntity) {
				return openContainer(p, s);
			}
		}
		return null;
	}

	/** A door (both halves), trapdoor or fence gate opened or shut, with its sound. */
	private static String toggleOpen(ClientLevel level, BlockPos p, BlockState s) {
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		boolean open = !s.getValue(BlockStateProperties.OPEN);
		Avatar.send("setblock " + xyz + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.OPEN, open)));
		if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
			BlockPos o = s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER ? p.above() : p.below();
			BlockState os = level.getBlockState(o);
			if (os.is(s.getBlock())) {
				Avatar.send("setblock " + o.getX() + " " + o.getY() + " " + o.getZ() + " " + BlockStateParser.serialize(os.setValue(BlockStateProperties.OPEN, open)));
			}
		}
		String kind = Vision.blockId(s).contains("trapdoor") ? "wooden_trapdoor" : Vision.blockId(s).contains("gate") ? "fence_gate" : "wooden_door";
		Avatar.send("playsound minecraft:block." + kind + "." + (open ? "open" : "close") + " block @a " + xyz);
		Sculk.vibrate(p, open ? 10 : 9); // BLOCK_OPEN / BLOCK_CLOSE
		return (open ? "opened " : "closed ") + Vision.blockId(s);
	}

	/**
	 * A button or lever switched with the block updates a player's switch makes. ButtonBlock.press and LeverBlock.pull
	 * update the neighbors of the switch and of the block it hangs on (updateNeighbours), which is how a door beside that
	 * block hears it; /setblock only updates the switch's own (ServerLevel.updateNeighboursOnBlockSet, called from
	 * SetBlockCommand.java:133), so the door would stay shut (seen 2026-12-09). But when /setblock changes the
	 * block's type it first runs the old block's affectNeighborsAfterRemoval (ServerLevel.java:864), which for a powered
	 * button or lever is that same updateNeighbours. So: a stand-in button of another type, same attachment and power,
	 * then the real switch. Replacing the stand-in updates both sets of neighbors with the real switch already in place
	 * (on), and replacing the real one by the stand-in updates them as it goes (off). Both commands land in one server tick.
	 */
	private static void switchPowered(BlockPos p, BlockState s, boolean on) {
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		net.minecraft.world.level.block.Block other = s.is(Blocks.STONE_BUTTON) ? Blocks.OAK_BUTTON : Blocks.STONE_BUTTON;
		BlockState standIn = other.defaultBlockState()
			.setValue(BlockStateProperties.ATTACH_FACE, s.getValue(BlockStateProperties.ATTACH_FACE))
			.setValue(BlockStateProperties.HORIZONTAL_FACING, s.getValue(BlockStateProperties.HORIZONTAL_FACING))
			.setValue(BlockStateProperties.POWERED, on);
		Avatar.send("setblock " + xyz + " " + BlockStateParser.serialize(standIn));
		Avatar.send("setblock " + xyz + " " + BlockStateParser.serialize(s.setValue(BlockStateProperties.POWERED, on)));
		Sculk.vibrate(p, on ? 10 : 9); // BLOCK_ACTIVATE / BLOCK_DEACTIVATE
	}

	private static String flipLever(BlockPos p, BlockState s) {
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		boolean on = !s.getValue(BlockStateProperties.POWERED);
		switchPowered(p, s, on);
		Avatar.send("playsound minecraft:block.lever.click block @a " + xyz + " 0.3 " + (on ? "0.6" : "0.5"));
		return "lever " + (on ? "on" : "off");
	}

	private static String xyzOf(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	/** RepeaterBlock.useWithoutItem: the next delay, with setBlockAndUpdate's neighbor updates (/setblock does the same). */
	private static String tuneRepeater(BlockPos p, BlockState s) {
		BlockState n = s.cycle(BlockStateProperties.DELAY);
		Avatar.send("setblock " + xyzOf(p) + " " + BlockStateParser.serialize(n));
		return "repeater delay " + n.getValue(BlockStateProperties.DELAY);
	}

	/**
	 * ComparatorBlock.useWithoutItem: the other mode, its click, and its output worked out again (refreshOutputState).
	 * /setblock changes the mode but nothing makes the comparator recheck its inputs, and it only does that when a neighbor
	 * changes (DiodeBlock.neighborChanged, checkTickOnNeighbor). So the air above it turns to glass and back in the same
	 * tick: the comparator rechecks, as after a player's click. With a block above it, it catches up at its next input change.
	 */
	private static String switchComparator(ClientLevel level, BlockPos p, BlockState s) {
		BlockState n = s.cycle(BlockStateProperties.MODE_COMPARATOR);
		boolean subtract = n.getValue(BlockStateProperties.MODE_COMPARATOR) == net.minecraft.world.level.block.state.properties.ComparatorMode.SUBTRACT;
		String xyz = xyzOf(p);
		Avatar.send("setblock " + xyz + " " + BlockStateParser.serialize(n));
		Avatar.send("playsound minecraft:block.comparator.click block @a " + xyz + " 0.3 " + (subtract ? "0.55" : "0.5"));
		BlockPos up = p.above();
		String later = "";
		if (level.getBlockState(up).isAir()) {
			Avatar.send("setblock " + xyzOf(up) + " glass");
			Avatar.send("setblock " + xyzOf(up) + " air");
		} else {
			later = " (with a block on top, its output catches up when an input next changes)";
		}
		return "comparator in " + (subtract ? "subtract" : "compare") + " mode" + later;
	}

	/**
	 * DaylightDetectorBlock.useWithoutItem: inverted or back, with its power worked out at once (updateSignalStrength),
	 * from the same sky light and sun angle the client has, so the setblock carries the new power.
	 */
	private static String invertDaylight(ClientLevel level, BlockPos p, BlockState s) {
		BlockState n = s.cycle(BlockStateProperties.INVERTED);
		int target = level.getEffectiveSkyBrightness(p);
		float sunAngle = level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.SUN_ANGLE, p)
			* (float) (Math.PI / 180.0);
		boolean inverted = n.getValue(BlockStateProperties.INVERTED);
		if (inverted) {
			target = 15 - target;
		} else if (target > 0) {
			float offset = sunAngle < (float) Math.PI ? 0.0F : (float) (Math.PI * 2);
			sunAngle += (offset - sunAngle) * 0.2F;
			target = Math.round(target * net.minecraft.util.Mth.cos(sunAngle));
		}
		target = Math.clamp(target, 0, 15);
		Avatar.send("setblock " + xyzOf(p) + " " + BlockStateParser.serialize(n.setValue(BlockStateProperties.POWER, target)));
		Sculk.vibrate(p, 11); // BLOCK_CHANGE
		return "daylight detector " + (inverted ? "inverted (it powers in the dark)" : "back to sensing daylight") + ", power " + target;
	}

	/**
	 * NoteBlock.useWithoutItem: the next note, then played as playNote plays it (only with air above it, unless a head
	 * on it makes the sound): the note particle and the instrument's sound at its pitch (NoteBlock.triggerEvent).
	 */
	private static String tuneNote(ClientLevel level, BlockPos p, BlockState s) {
		BlockState n = s.cycle(BlockStateProperties.NOTE);
		String xyz = xyzOf(p);
		Avatar.send("setblock " + xyz + " " + BlockStateParser.serialize(n));
		playNote(level, p, n);
		int note = n.getValue(BlockStateProperties.NOTE);
		return "note block tuned to note " + note + " of 24";
	}

	/**
	 * NoteBlock.playNote: only with air above it, unless a head on it makes the sound; the note particle and the
	 * instrument's sound at its pitch (triggerEvent), and NOTE_BLOCK_PLAY for sculk sensors.
	 */
	static void playNote(ClientLevel level, BlockPos p, BlockState n) {
		String xyz = xyzOf(p);
		var inst = n.getValue(BlockStateProperties.NOTEBLOCK_INSTRUMENT);
		int note = n.getValue(BlockStateProperties.NOTE);
		if ((inst.worksAboveNoteBlock() || level.getBlockState(p.above()).isAir()) && !inst.hasCustomSound()) {
			float pitch = inst.isTunable() ? net.minecraft.world.level.block.NoteBlock.getPitchFromNote(note) : 1.0F;
			String at = String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f", p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
			inst.getSoundEvent().unwrapKey().ifPresent(k -> Avatar.send("playsound " + k.identifier() + " record @a " + at + " 3 "
				+ String.format(java.util.Locale.ROOT, "%.4f", pitch)));
			if (inst.isTunable()) {
				Avatar.send(String.format(java.util.Locale.ROOT, "particle minecraft:note %.1f %.1f %.1f %.4f 0 0 1 0",
					p.getX() + 0.5, p.getY() + 1.2, p.getZ() + 0.5, note / 24.0));
			}
			Sculk.vibrate(p, 10);
		}
	}

	/**
	 * The container Claude has open, as the world sees it (since 2026-12-10): from [use] until Claude's next
	 * action chain, since a player can't move with a chest's screen open. Chests, barrels and shulker boxes make their open
	 * and close sounds and CONTAINER_OPEN/CLOSE vibrations (ContainerOpenersCounter, ShulkerBoxBlockEntity); a trapped
	 * chest gives its signal meanwhile (TrappedChest). take and put still work on it after it closes.
	 */
	private static @org.jspecify.annotations.Nullable BlockPos shownOpen;
	private static @org.jspecify.annotations.Nullable BlockState shownState;

	private static @org.jspecify.annotations.Nullable String containerSound(BlockState s, boolean open) {
		String id = Vision.blockId(s);
		String kind = id.contains("shulker_box") ? "shulker_box" : id.equals("barrel") ? "barrel"
			: id.contains("copper_chest") ? "copper_chest" : id.contains("chest") ? "chest" : null;
		return kind == null ? null : "minecraft:block." + kind + (open ? ".open" : ".close");
	}

	private static void showOpen(BlockPos p, BlockState s) {
		String sound = containerSound(s, true);
		if (sound == null) {
			return; // furnaces, hoppers and the like make no sound or vibration when opened
		}
		shownOpen = p;
		shownState = s;
		ClientLevel level = Minecraft.getInstance().level;
		Avatar.send(String.format(java.util.Locale.ROOT, "playsound %s block @a %s 0.5 %.2f", sound, xyzOf(p),
			0.9f + level.getRandom().nextFloat() * 0.1f)); // ChestBlockEntity.playSound: 0.5, 0.9-1.0
		Sculk.vibrate(p, 10); // CONTAINER_OPEN
		if (s.is(Blocks.TRAPPED_CHEST)) {
			TrappedChest.opened(level, p);
		}
	}

	/** Claude's next chain (or another container, or a despawn): the one it had open closes. */
	static void closeShown() {
		if (shownOpen == null || shownState == null) {
			return;
		}
		BlockPos p = shownOpen;
		BlockState s = shownState;
		shownOpen = null;
		shownState = null;
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		Avatar.send(String.format(java.util.Locale.ROOT, "playsound %s block @a %s 0.5 %.2f", containerSound(s, false), xyzOf(p),
			0.9f + level.getRandom().nextFloat() * 0.1f));
		Sculk.vibrate(p, 9); // CONTAINER_CLOSE
		if (s.is(Blocks.TRAPPED_CHEST)) {
			TrappedChest.closed(level);
		}
	}

	/** A button pressed, and let go after its time (ButtonBlock ticksToStayPressed: 20 stone, 30 wood). */
	private static String pressButton(BlockPos p, BlockState s) {
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		switchPowered(p, s, true);
		boolean stone = Vision.blockId(s).contains("stone");
		Avatar.send("playsound minecraft:block." + (stone ? "stone" : "wooden") + "_button.click_on block @a " + xyz);
		Actions.later(stone ? 20 : 30, () -> {
			BlockState now = Minecraft.getInstance().level.getBlockState(p);
			if (now.getBlock() instanceof ButtonBlock && now.getValue(BlockStateProperties.POWERED)) {
				switchPowered(p, now, false);
				Avatar.send("playsound minecraft:block." + (stone ? "stone" : "wooden") + "_button.click_off block @a " + xyz);
			}
		});
		return "pressed " + Vision.blockId(s);
	}

	/**
	 * The client never receives a container's contents until a player opens it, so read them with /data get. A structure
	 * chest still holding its loot table gets rolled first, as a player opening it would (RandomizableContainer
	 * .unpackLootTable): /loot insert from that table (the server rolls it; only the seed differs), and the table is cleared.
	 */
	private static String openContainer(BlockPos p, BlockState s) {
		closeShown();
		openContainer = p;
		containerItems = new CompoundTag[0];
		String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
		showOpen(p, s);
		Feedback.expectAny(java.util.Set.of("commands.data.block.query", "arguments.nbtpath.nothing_found"), 3000).whenComplete((lt, err) -> Minecraft.getInstance().execute(() -> {
			if (lt != null && find(lt).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.block.query")) {
				String table = ((Component) tc.getArgs()[tc.getArgs().length - 1]).getString().replace("\"", "");
				Avatar.send("loot insert " + xyz + " loot " + table);
				Avatar.send("data remove block " + xyz + " LootTable");
				Avatar.send("data remove block " + xyz + " LootTableSeed");
				Advancements.containerLoot(table);
			}
			// An empty container has no Items at all: that reply is an error, which must still settle this wait.
			Feedback.expectAny(java.util.Set.of("commands.data.block.query", "arguments.nbtpath.nothing_found"), 3000).thenAccept(reply -> Minecraft.getInstance().execute(() -> {
				try {
					if (!(find(reply).getContents() instanceof TranslatableContents q) || !q.getKey().equals("commands.data.block.query")) {
						Events.add("opened " + Vision.blockId(s) + ": empty", null);
						return;
					}
					Object[] args = ((TranslatableContents) find(reply).getContents()).getArgs();
					Tag tag = TagParser.parseCompoundFully("{v:" + ((Component) args[3]).getString() + "}").get("v");
					if (tag instanceof net.minecraft.nbt.ListTag list) {
						containerItems = list.stream().filter(x -> x instanceof CompoundTag).map(x -> (CompoundTag) x).toArray(CompoundTag[]::new);
					}
					Events.add("opened " + Vision.blockId(s) + ": " + describeContainer(), null);
				} catch (Exception e) {
					Events.add("opened " + Vision.blockId(s) + " but couldn't read it (" + e.getMessage() + ")", null);
				}
			})).exceptionally(e -> {
				Events.add("opened " + Vision.blockId(s) + " but got no answer: is send_command_feedback off?", null);
				return null;
			});
			Avatar.send("data get block " + xyz + " Items");
		}));
		Avatar.send("data get block " + xyz + " LootTable");
		return "opening " + Vision.blockId(s) + " (contents arrive as an event)";
	}

	static Component find(Component c) {
		if (c.getContents() instanceof TranslatableContents) {
			return c;
		}
		for (Component s : c.getSiblings()) {
			Component f = find(s);
			if (f.getContents() instanceof TranslatableContents) {
				return f;
			}
		}
		return c;
	}

	/** Re-reads the open container's items from the server, for `container`; game thread to start. */
	static java.util.concurrent.CompletableFuture<String> refreshContainer() {
		BlockPos p = openContainer;
		if (p == null) {
			return java.util.concurrent.CompletableFuture.completedFuture("none; [use] one first");
		}
		var reply = Feedback.expectAny(java.util.Set.of("commands.data.block.query", "arguments.nbtpath.nothing_found"), 3000);
		Avatar.send("data get block " + p.getX() + " " + p.getY() + " " + p.getZ() + " Items");
		return reply.thenApply(c -> {
			Component f = find(c);
			CompoundTag[] items = new CompoundTag[0];
			if (f.getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.block.query")) {
				try {
					Tag tag = TagParser.parseCompoundFully("{v:" + ((Component) tc.getArgs()[3]).getString() + "}").get("v");
					if (tag instanceof net.minecraft.nbt.ListTag list) {
						items = list.stream().filter(x -> x instanceof CompoundTag).map(x -> (CompoundTag) x).toArray(CompoundTag[]::new);
					}
				} catch (Exception e) {
					return "couldn't read it (" + e.getMessage() + ")";
				}
			}
			final CompoundTag[] read = items;
			Minecraft.getInstance().execute(() -> containerItems = read);
			containerItems = read;
			return describeContainer();
		});
	}

	static String describeContainer() {
		if (containerItems.length == 0) {
			return "empty";
		}
		StringBuilder b = new StringBuilder();
		for (CompoundTag c : containerItems) {
			b.append("slot ").append(c.getByteOr("Slot", (byte) 0) + 1).append(": ").append(c.getIntOr("count", 1)).append(' ')
				.append(c.getStringOr("id", "?").replace("minecraft:", "")).append("; ");
		}
		return b.toString();
	}
}
