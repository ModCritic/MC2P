package mc2p;

import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import mc2p.mixin.AbstractArrowAccessor;
import mc2p.mixin.SaplingBlockAccessor;
import mc2p.mixin.TreeGrowerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.cow.AbstractCow;
import net.minecraft.world.entity.animal.goat.Goat;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.EggItem;
import net.minecraft.world.item.EnderpearlItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MobBucketItem;
import net.minecraft.world.item.SnowballItem;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.component.UseEffects;
import net.minecraft.world.item.component.UseRemainder;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.ClearAllStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.ConsumeEffect;
import net.minecraft.world.item.consume_effects.PlaySoundConsumeEffect;
import net.minecraft.world.item.consume_effects.RemoveStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.TeleportRandomlyConsumeEffect;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.BeetrootBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Right-click uses beyond the doors, levers and placing in Hands: buckets, milking, drinks and
 * potions, flint and steel, bone meal, thrown items and the bow. Each copies what the Minecraft source
 * does for a player (the class named in each method) and changes the world only through commands.
 *
 * Order, as in vanilla: a mob under the crosshair first (milking), then a block that answers a click
 * itself (doors, containers, TNT with fire), then the item on the block (fire, bone meal, placing),
 * then the item on its own (buckets with their own aim, drinking, eating, throwing, drawing a bow).
 */
public final class Uses {
	/** A use that lasts while right click is held: eating, drinking, drawing a bow. */
	public interface Hold {
		/** Ticks until it finishes on its own, or -1 when only letting go ends it (a bow). */
		int fullTicks();

		/** Movement while holding (vanilla's USE_EFFECTS component: 0.2 for most items). */
		float speed();

		boolean canSprint();

		String complete();

		String release(int ticksHeld);

		/** Each tick while held (the spyglass's using_item). */
		default void tick(int ticksHeld) {}
	}

	public record Start(@Nullable String result, @Nullable Hold hold) {
		static Start done(String result) {
			return new Start(result, null);
		}
	}

	private static final RandomSource RAND = RandomSource.create();
	/** Arrows the mannequin shot that it may pick back up, with the stack each one is. */
	static final Map<UUID, ItemStack> OUR_ARROWS = new HashMap<>();
	/**
	 * Every arrow the mannequin shot that hasn't been accounted for yet: id to {time shot, 1 once the client has
	 * seen it}. Its hit, or where it stuck, is reported once, as a player sees it land.
	 */
	static final Map<UUID, long[]> FLYING = new HashMap<>();
	/** The last client copy of each flying arrow of ours, for telling where it went once it's gone. */
	private static final Map<UUID, AbstractArrow> LAST_SEEN = new HashMap<>();
	/** Power on the bow each arrow left, for an arrow whose damage the mod works out itself (Dragon.arrowHit). */
	private static final Map<UUID, Integer> ARROW_POWER = new HashMap<>();
	private static final Set<UUID> OUR_PEARLS = new HashSet<>();
	private static long pearlReadyMs;

	private Uses() {}

	public static Start start(Mannequin m, ClientLevel level, boolean creative) {
		ItemStack held = Inventory.held();
		Hands.Target t = Hands.target(m, level);

		if (t.entity() instanceof net.minecraft.world.entity.decoration.ItemFrame) {
			return Start.done("putting things in item frames or turning them isn't supported yet");
		}
		String boosted = Riding.boost(m, held, creative); // FoodOnAStickItem.use: wherever it's pointed while riding
		if (boosted != null) {
			return Start.done(boosted);
		}
		String rocket = Glide.rocket(m, held, creative); // FireworkRocketItem.use while gliding
		if (rocket != null) {
			return Start.done(rocket);
		}
		if (t.entity() != null) {
			String rode = Riding.mount(m, t.entity(), held);
			if (rode != null) {
				return Start.done(rode);
			}
		}
		if (t.entity() != null && !(t.entity() instanceof net.minecraft.world.entity.LivingEntity)) {
			t = new Hands.Target(t.block(), null); // a crystal or a painting has no use of its own; the held item's use goes on
		}
		if (t.entity() instanceof net.minecraft.world.entity.npc.villager.AbstractVillager v && !Motor.sneak && !held.is(Items.NAME_TAG)) {
			return Start.done(Trading.open(m, v)); // Villager.mobInteract opens trading whatever is in hand
		}
		if (t.entity() != null && held.is(Items.BUCKET)) {
			String milked = milk(t.entity());
			if (milked != null) {
				return Start.done(milked);
			}
		}
		if (t.entity() != null && !held.isEmpty()) {
			String onMob = Hands.failedAim != null ? null : MobUses.use(m, level, held, t.entity(), creative); // nothing on the crosshair counts after a failed aim
			if (onMob != null) {
				swing(m);
				return Start.done(onMob);
			}
		}
		if (t.entity() != null) {
			String rode = Riding.mount(m, t.entity(), held, true);
			if (rode != null) {
				return Start.done(rode);
			}
		}

		boolean fireStarter = held.is(Items.FLINT_AND_STEEL) || held.is(Items.FIRE_CHARGE);
		if (fireStarter && t.block() != null && !Motor.sneak && level.getBlockState(t.block().getBlockPos()).getBlock() instanceof TntBlock) {
			return Start.done(primeTnt(m, level, t.block().getBlockPos(), held, creative));
		}
		if (t.block() != null) {
			String answered = BlockUses.blockSide(m, level, held, t.block(), creative);
			if (answered != null) {
				return Start.done(answered);
			}
		}
		if (t.block() != null && !Motor.sneak && level.getBlockState(t.block().getBlockPos()).is(net.minecraft.world.level.block.Blocks.ENCHANTING_TABLE)) {
			return Start.done(Xp.openTable(level, t.block().getBlockPos()));
		}
		String block = Hands.useBlock(m, level);
		if (block != null) {
			return Start.done(block);
		}

		if (t.block() != null) {
			Start brushing = BlockUses.brush(m, level, held, t.block(), creative);
			if (brushing != null) {
				return brushing;
			}
			String itemUse = BlockUses.itemSide(m, level, held, t.block(), creative);
			if (itemUse != null) {
				return Start.done(itemUse);
			}
			if (fireStarter) {
				return Start.done(fire(m, level, t.block(), held, creative));
			}
			if (held.is(Items.BONE_MEAL)) {
				String grown = boneMeal(m, level, t.block().getBlockPos(), creative);
				if (grown != null) {
					return Start.done(grown);
				}
			}
		}

		if (held.getItem() instanceof MobBucketItem) {
			return Start.done("buckets with a mob in them aren't supported yet");
		}
		if (held.getItem() instanceof BucketItem bucket) {
			return Start.done(bucket(m, level, bucket, creative));
		}
		if (held.getItem() instanceof SolidBucketItem) {
			String placed = Hands.place(m, level, creative);
			if (placed != null && placed.startsWith("placed") && !creative) {
				Inventory.useUpHeld(new ItemStack(Items.BUCKET)); // place() already took the powder snow bucket; the empty one goes back
			}
			return Start.done(placed != null ? placed : "nothing to pour the powder snow on");
		}

		Consumable consumable = held.get(DataComponents.CONSUMABLE);
		if (held.getItem() instanceof BlockItem && t.block() != null) {
			// Sweet berries and glow berries: placing wins over eating when there's somewhere to place.
			String placed = Hands.place(m, level, creative);
			if (consumable == null || placed != null && placed.startsWith("placed")) {
				return Start.done(placed != null ? placed : "nothing to use there");
			}
		}
		if (consumable != null) {
			return consume(m, held, consumable, creative);
		}
		if (held.getItem() instanceof BowItem) {
			return bow(m, level, held, creative);
		}
		if (held.getItem() instanceof net.minecraft.world.item.CrossbowItem) {
			return crossbow(m, level, held, creative);
		}
		if (held.getItem() instanceof net.minecraft.world.item.TridentItem) {
			return trident(m, level, held, creative);
		}
		if (held.is(Items.SPYGLASS)) {
			return spyglass(m, held);
		}
		if (held.is(Items.FISHING_ROD)) {
			swing(m);
			return Start.done(Fishing.use(m, level, held, creative));
		}
		if (held.has(DataComponents.BLOCKS_ATTACKS)) {
			return shield(held);
		}
		if (held.has(DataComponents.KINETIC_WEAPON)) {
			return spear(m, level, held);
		}
		if (held.getItem() instanceof SnowballItem || held.getItem() instanceof EggItem || held.getItem() instanceof EnderpearlItem
				|| held.getItem() instanceof net.minecraft.world.item.IceBallItem) {
			return Start.done(throwItem(m, held, creative));
		}
		if (held.is(Items.WIND_CHARGE)) {
			return Start.done(throwWindCharge(m, held, creative));
		}
		if (held.is(Items.ENDER_EYE)) {
			if (t.block() != null) {
				String framed = EnderEye.intoFrame(level, held, t.block(), creative);
				if (framed != null) {
					return Start.done(framed);
				}
			}
			swing(m);
			return Start.done(EnderEye.throwEye(m, held, creative));
		}
		if (held.getItem() instanceof net.minecraft.world.item.ThrowablePotionItem || held.is(Items.EXPERIENCE_BOTTLE)) {
			return Start.done(throwPotion(m, held, creative));
		}
		String breath = Dragon.bottle(m, level, held, creative);
		if (breath != null) {
			return Start.done(breath);
		}
		return Start.done(Hands.use(m, level, creative));
	}

	/**
	 * TeleportRandomlyConsumeEffect.apply with LivingEntity.randomTeleport: up to 16 random spots within the diameter
	 * (16 for chorus fruit); from each, straight down to the first block entities may teleport onto, and the first spot
	 * where the body fits, out of any liquid, wins. Only the blocks the client has loaded count.
	 */
	static String chorusTeleport(Mannequin m, ClientLevel level, float diameter) {
		for (int attempt = 0; attempt < 16; attempt++) {
			double x = m.getX() + (RAND.nextDouble() - 0.5) * diameter;
			double y = Math.clamp(m.getY() + (RAND.nextDouble() - 0.5) * diameter, level.getMinY(), level.getMinY() + level.dimensionType().logicalHeight() - 1);
			double z = m.getZ() + (RAND.nextDouble() - 0.5) * diameter;
			Vec3 c = level.getWorldBorder().clampVec3ToBound(x, y, z);
			BlockPos.MutableBlockPos p = BlockPos.containing(c).mutable();
			if (!level.hasChunkAt(p)) {
				continue;
			}
			while (p.getY() > level.getMinY()) {
				p.move(Direction.DOWN);
				BlockState s = level.getBlockState(p);
				if (s.is(BlockTags.ENTITIES_CAN_TELEPORT_TO)) {
					AABB box = m.getDimensions(m.getPose()).makeBoundingBox(c.x, y, c.z);
					boolean bad = s.is(BlockTags.CONSUMABLE_DOES_NOT_TELEPORT_TO) || !level.noCollision(box) || level.containsAnyLiquid(box)
						|| BlockPos.betweenClosedStream(box).anyMatch(q -> level.getBlockState(q).is(BlockTags.CONSUMABLE_DOES_NOT_TELEPORT_TO));
					if (!bad) {
						Vec3 from = m.position();
						Avatar.send(String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", m.getUUID(), c.x, y, c.z));
						Avatar.send(String.format(Locale.ROOT, "particle minecraft:portal %.2f %.2f %.2f 0.3 0.6 0.3 0.5 64", c.x, y + 1, c.z));
						sound(SoundEvents.CHORUS_FRUIT_TELEPORT, "player", new Vec3(c.x, y, c.z), 1f, 1f);
						return String.format(Locale.ROOT, "; it teleported you %.1f blocks", from.distanceTo(new Vec3(c.x, y, c.z)));
					}
					break;
				}
				y--;
			}
		}
		return "; it tried to teleport you but found nowhere to land";
	}

	// ---- shared ----

	private static void sound(SoundEvent sound, String source, Vec3 at, float volume, float pitch) {
		Avatar.send(String.format(Locale.ROOT, "playsound %s %s @a %.2f %.2f %.2f %.2f %.2f", sound.location(), source, at.x, at.y, at.z, volume, pitch));
	}

	private static void sound(SoundEvent sound, BlockPos p, float volume, float pitch) {
		Hands.markAction(p);
		sound(sound, "block", Vec3.atCenterOf(p), volume, pitch);
	}

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	private static void setblock(BlockPos p, BlockState s, String mode) {
		Avatar.send("setblock " + xyz(p) + " " + BlockStateParser.serialize(s) + mode);
	}

	static String uuidNbt(UUID id) {
		int[] u = UUIDUtil.uuidToIntArray(id);
		return "[I;" + u[0] + "," + u[1] + "," + u[2] + "," + u[3] + "]";
	}

	private static void swing(Mannequin m) {
		m.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
	}

	/** Projectile.shootFromRotation: the look direction with vanilla's spread, times speed, plus the shooter's own motion. */
	private static Vec3 shot(Mannequin m, float speed, float uncertainty) {
		Vec3 dir = Hands.look().normalize().add(RAND.triangle(0, 0.0172275 * uncertainty), RAND.triangle(0, 0.0172275 * uncertainty),
			RAND.triangle(0, 0.0172275 * uncertainty)).scale(speed);
		Vec3 own = Motor.movement();
		return dir.add(own.x, m.onGround() ? 0 : m.getDeltaMovement().y, own.z);
	}

	private static String motionNbt(Vec3 v) {
		return String.format(Locale.ROOT, "[%.4fd,%.4fd,%.4fd]", v.x, v.y, v.z);
	}

	// ---- milking (AbstractCow.mobInteract, Goat.mobInteract) ----

	private static @Nullable String milk(Entity e) {
		SoundEvent s;
		if (e instanceof AbstractCow cow && !cow.isBaby()) {
			s = SoundEvents.COW_MILK;
		} else if (e instanceof Goat goat && !goat.isBaby()) {
			s = goat.isScreamingGoat() ? SoundEvents.GOAT_SCREAMING_MILK : SoundEvents.GOAT_MILK;
		} else {
			return null;
		}
		Inventory.useUpHeld(new ItemStack(Items.MILK_BUCKET));
		sound(s, "player", e.position(), 1f, 1f);
		return "milked the " + net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
	}

	// ---- buckets (BucketItem.use and emptyContents) ----

	private static String bucket(Mannequin m, ClientLevel level, BucketItem bucket, boolean creative) {
		Fluid content = bucket.getContent();
		Vec3 eye = m.getEyePosition();
		ClipContext.Fluid aim = content == Fluids.EMPTY ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE;
		BlockHitResult hit = level.clip(new ClipContext(eye, eye.add(Hands.look().scale(Hands.BLOCK_REACH)), ClipContext.Block.OUTLINE, aim, m));
		if (hit.getType() != HitResult.Type.BLOCK) {
			return content == Fluids.EMPTY ? "no water, lava or powder snow within reach" : "nothing within reach to pour onto";
		}
		BlockPos pos = hit.getBlockPos();
		BlockState clicked = level.getBlockState(pos);
		swing(m);
		if (content == Fluids.EMPTY) {
			ItemStack taken;
			BlockState after;
			if (clicked.getBlock() instanceof LiquidBlock && clicked.getValue(LiquidBlock.LEVEL) == 0) {
				taken = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.getOrThrow(clicked.getFluidState().getType().getBucket()));
				after = Blocks.AIR.defaultBlockState();
			} else if (clicked.hasProperty(BlockStateProperties.WATERLOGGED) && clicked.getValue(BlockStateProperties.WATERLOGGED)) {
				taken = new ItemStack(Items.WATER_BUCKET);
				after = clicked.setValue(BlockStateProperties.WATERLOGGED, false);
			} else if (clicked.is(Blocks.POWDER_SNOW)) {
				taken = new ItemStack(Items.POWDER_SNOW_BUCKET);
				after = Blocks.AIR.defaultBlockState();
			} else {
				return "nothing to scoop there";
			}
			setblock(pos, after, "");
			if (after.isAir()) {
				Memory.removed(pos);
			}
			if (clicked.getBlock() instanceof BucketPickup bp) {
				bp.getPickupSound().ifPresent(s -> sound(s, pos, 1f, 1f));
			}
			if (!creative) {
				Inventory.useUpHeld(taken);
			}
			return "scooped up " + Inventory.name(taken);
		}
		BlockPos place = clicked.getBlock() instanceof LiquidBlockContainer && content == Fluids.WATER ? pos : pos.relative(hit.getDirection());
		String done = pour(level, content, place, hit);
		if (done == null) {
			return "can't pour that there";
		}
		if (!creative) {
			Inventory.useUpHeld(new ItemStack(Items.BUCKET));
		}
		return done;
	}

	private static @Nullable String pour(ClientLevel level, Fluid content, BlockPos pos, @Nullable BlockHitResult hit) {
		BlockState state = level.getBlockState(pos);
		Block block = state.getBlock();
		boolean mayReplace = state.canBeReplaced(content);
		boolean placeLiquid = mayReplace || block instanceof LiquidBlockContainer c && c.canPlaceLiquid(null, level, pos, state, content.defaultFluidState());
		boolean inside = state.isAir() || placeLiquid && (!Motor.sneak || hit == null);
		if (!inside) {
			return hit != null ? pour(level, content, hit.getBlockPos().relative(hit.getDirection()), null) : null;
		}
		if (level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos) && content.defaultFluidState().typeHolder().is(FluidTags.WATER)) {
			sound(SoundEvents.FIRE_EXTINGUISH, pos, 0.5f, 2.6f + (RAND.nextFloat() - RAND.nextFloat()) * 0.8f);
			Avatar.send("particle minecraft:large_smoke " + xyz(pos) + " 1 1 1 0 8");
			return "the water boiled away";
		}
		SoundEvent empty = content.defaultFluidState().typeHolder().is(FluidTags.LAVA) ? SoundEvents.BUCKET_EMPTY_LAVA : SoundEvents.BUCKET_EMPTY;
		if (block instanceof LiquidBlockContainer && content == Fluids.WATER && state.hasProperty(BlockStateProperties.WATERLOGGED)) {
			setblock(pos, state.setValue(BlockStateProperties.WATERLOGGED, true), "");
			Memory.placed(pos, state.setValue(BlockStateProperties.WATERLOGGED, true));
			sound(empty, pos, 1f, 1f);
			return "waterlogged the " + Vision.blockId(state);
		}
		// destroy mode breaks a replaceable block (tall grass, a snow layer) with its drops first, as vanilla's destroyBlock does
		setblock(pos, content.defaultFluidState().createLegacyBlock(), mayReplace && !state.liquid() && !state.isAir() ? " destroy" : "");
		Memory.placed(pos, content.defaultFluidState().createLegacyBlock());
		sound(empty, pos, 1f, 1f);
		return "poured out the " + (content.defaultFluidState().typeHolder().is(FluidTags.LAVA) ? "lava" : "water");
	}

	// ---- fire (FlintAndSteelItem.useOn, FireChargeItem.useOn, TntBlock.useItemOn) ----

	private static void useUpFireStarter(ClientLevel level, ItemStack held, boolean creative) {
		if (creative) {
			return;
		}
		if (held.is(Items.FIRE_CHARGE)) {
			Inventory.adjust(Inventory.selected(), -1);
		} else {
			Inventory.damageHeld(1, level);
		}
	}

	private static void fireSound(ItemStack held, BlockPos p) {
		if (held.is(Items.FIRE_CHARGE)) {
			sound(SoundEvents.FIRECHARGE_USE, p, 1f, (RAND.nextFloat() - RAND.nextFloat()) * 0.2f + 1f);
		} else {
			sound(SoundEvents.FLINTANDSTEEL_USE, p, 1f, RAND.nextFloat() * 0.4f + 0.8f);
		}
	}

	private static String primeTnt(Mannequin m, ClientLevel level, BlockPos p, ItemStack held, boolean creative) {
		swing(m);
		Avatar.send("setblock " + xyz(p) + " air");
		Avatar.send(String.format(Locale.ROOT, "summon tnt %.1f %d %.1f", p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
		sound(SoundEvents.TNT_PRIMED, p, 1f, 1f);
		useUpFireStarter(level, held, creative);
		return "lit the TNT";
	}

	private static String fire(Mannequin m, ClientLevel level, BlockHitResult hit, ItemStack held, boolean creative) {
		BlockPos p = hit.getBlockPos();
		BlockState s = level.getBlockState(p);
		swing(m);
		if (CampfireBlock.canLight(s) || CandleBlock.canLight(s) || CandleCakeBlock.canLight(s)) {
			setblock(p, s.setValue(BlockStateProperties.LIT, true), "");
			fireSound(held, p);
			useUpFireStarter(level, held, creative);
			return "lit the " + Vision.blockId(s);
		}
		BlockPos f = p.relative(hit.getDirection());
		if (BaseFireBlock.canBePlacedAt(level, f, Direction.fromYRot(Motor.yaw()))) {
			setblock(f, BaseFireBlock.getState(level, f), "");
			fireSound(held, f);
			useUpFireStarter(level, held, creative);
			return "started a fire";
		}
		return "nothing to light there";
	}

	// ---- bone meal (BoneMealItem, CropBlock.performBonemeal, SaplingBlock, TreeGrower.growTree) ----

	private static @Nullable String boneMeal(Mannequin m, ClientLevel level, BlockPos p, boolean creative) {
		BlockState s = level.getBlockState(p);
		if (!(s.getBlock() instanceof BonemealableBlock)) {
			return null;
		}
		if (s.getBlock() instanceof CropBlock crop) {
			int age = crop.getAge(s), max = crop.getMaxAge();
			if (age >= max) {
				return "the " + Vision.blockId(s) + " is already fully grown";
			}
			int inc = Mth.nextInt(RAND, 2, 5);
			if (crop instanceof BeetrootBlock) {
				inc /= 3; // BeetrootBlock.getBonemealAgeIncrease
			}
			int now = Math.min(max, age + inc);
			setblock(p, crop.getStateForAge(now), "");
			boneMealUsed(m, p, creative);
			return "the " + Vision.blockId(s) + " grew to stage " + now + " of " + max;
		}
		if (s.getBlock() instanceof SaplingBlock sapling) {
			boneMealUsed(m, p, creative); // used up even when the 45% roll fails
			if (RAND.nextFloat() >= 0.45f) {
				return "the bone meal didn't take this time";
			}
			if (s.getValue(SaplingBlock.STAGE) == 0) {
				setblock(p, s.setValue(SaplingBlock.STAGE, 1), "");
				return "the sapling grew a stage; one more success makes it a tree";
			}
			return growTree(level, p, s, sapling);
		}
		return "bone meal on " + Vision.blockId(s) + " isn't supported yet";
	}

	private static void boneMealUsed(Mannequin m, BlockPos p, boolean creative) {
		swing(m);
		Avatar.send("particle minecraft:happy_villager " + (p.getX() + 0.5) + " " + (p.getY() + 0.5) + " " + (p.getZ() + 0.5) + " 0.25 0.25 0.25 0 15");
		sound(SoundEvents.BONE_MEAL_USE, p, 1f, 1f);
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
	}

	private static String growTree(ClientLevel level, BlockPos p, BlockState s, SaplingBlock sapling) {
		TreeGrowerAccessor g = (TreeGrowerAccessor) (Object) ((SaplingBlockAccessor) sapling).mc2p$treeGrower();
		ResourceKey<Feature> mega = g.mc2p$megaTrees().getRandom(RAND).orElse(null);
		if (mega != null) {
			for (int dx = 0; dx >= -1; dx--) {
				for (int dz = 0; dz >= -1; dz--) {
					BlockPos c = p.offset(dx, 0, dz);
					List<BlockPos> four = List.of(c, c.east(), c.south(), c.south().east());
					if (four.stream().allMatch(q -> level.getBlockState(q).is(s.getBlock()))) {
						return placeTree(level, mega, c, four);
					}
				}
			}
		}
		boolean flowers = BlockPos.betweenClosedStream(p.offset(-2, -1, -2), p.offset(2, 1, 2)).anyMatch(q -> level.getBlockState(q).is(BlockTags.FLOWERS));
		WeightedList<ResourceKey<Feature>> list = flowers && !g.mc2p$flowerTrees().isEmpty() ? g.mc2p$flowerTrees() : g.mc2p$trees();
		ResourceKey<Feature> tree = list.getRandom(RAND).orElse(null);
		if (tree == null) {
			return "this sapling only grows as a 2x2 of saplings";
		}
		return placeTree(level, tree, p, List.of(p));
	}

	/** Clears the saplings (leaving water where they were waterlogged, as vanilla does), places the tree, and puts them back if it didn't fit. */
	private static String placeTree(ClientLevel level, ResourceKey<Feature> tree, BlockPos at, List<BlockPos> saplings) {
		Map<BlockPos, BlockState> before = new HashMap<>();
		for (BlockPos q : saplings) {
			before.put(q, level.getBlockState(q));
			setblock(q, level.getFluidState(q).createLegacyBlock(), "");
		}
		Feedback.expect("commands.place.feature.failed", 3000).thenAccept(msg -> Minecraft.getInstance().execute(() -> {
			before.forEach((q, st) -> setblock(q, st, ""));
			Events.add("the tree had no room to grow, so the sapling is back", null);
		})).exceptionally(timeout -> null);
		Avatar.send("place feature " + tree.identifier() + " " + xyz(at));
		return "the sapling grew into a tree (" + tree.identifier().getPath() + ")";
	}

	// ---- drinking and eating (Consumable, PotionContents, SuspiciousStewEffects, UseRemainder) ----

	private static Start consume(Mannequin m, ItemStack held, Consumable c, boolean creative) {
		var food = held.get(DataComponents.FOOD);
		if (food != null && Hunger.food >= 20 && !food.canAlwaysEat()) {
			return Start.done("not hungry (food 20/20)");
		}
		boolean drink = c.animation() == ItemUseAnimation.DRINK;
		UseEffects ue = held.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		ItemStack item = held.copy();
		return new Start(null, new Hold() {
			public int fullTicks() {
				return Math.max(1, Math.round(c.consumeSeconds() * 20));
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public String complete() {
				if (!ItemStack.isSameItemSameComponents(Inventory.held(), item)) {
					return "stopped: the item in hand changed";
				}
				String name = Inventory.name(item), note = "";
				if (food != null) {
					Hunger.eat(food);
				}
				for (ConsumeEffect e : c.onConsumeEffects()) {
					switch (e) {
						case ApplyStatusEffectsConsumeEffect a -> {
							if (RAND.nextFloat() < a.probability()) {
								a.effects().forEach(Uses::giveEffect);
							}
						}
						case RemoveStatusEffectsConsumeEffect r -> r.effects().forEach(h ->
							Avatar.send("effect clear " + m.getUUID() + " " + h.unwrapKey().orElseThrow().identifier()));
						case ClearAllStatusEffectsConsumeEffect ignored -> Avatar.send("effect clear " + m.getUUID());
						case PlaySoundConsumeEffect ps -> sound(ps.sound().value(), "player", m.position(), 1f, 1f);
						case TeleportRandomlyConsumeEffect tr -> note = chorusTeleport(m, Minecraft.getInstance().level, tr.diameter());
						default -> { }
					}
				}
				PotionContents potion = item.get(DataComponents.POTION_CONTENTS);
				if (potion != null) {
					potion.forEachEffect(Uses::giveEffect, item.getOrDefault(DataComponents.POTION_DURATION_SCALE, 1.0f));
				}
				// OminousBottleAmplifier.onConsume: Bad Omen for 120000 ticks at the bottle's level, no particles.
				var ominous = item.get(DataComponents.OMINOUS_BOTTLE_AMPLIFIER);
				if (ominous != null) {
					Avatar.send("effect give " + m.getUUID() + " minecraft:bad_omen 6000 " + ominous.value() + " true");
				}
				SuspiciousStewEffects stew = item.get(DataComponents.SUSPICIOUS_STEW_EFFECTS);
				if (stew != null) {
					stew.effects().forEach(en -> Avatar.send("effect give " + m.getUUID() + " " + en.effect().unwrapKey().orElseThrow().identifier()
						+ " " + Math.max(1, en.duration() / 20)));
				}
				if (!creative) {
					UseRemainder rem = item.get(DataComponents.USE_REMAINDER);
					Inventory.useUpHeld(rem != null ? rem.convertInto().create() : ItemStack.EMPTY);
				}
				c.sound().ifPresent(h -> sound(h.value(), "player", m.position(), 0.5f, 1f)); // 26.4: optional
				Advancements.consumed(item);
				if (food != null && !drink) {
					Avatar.send("execute at " + m.getUUID() + " run playsound minecraft:entity.player.burp player @a ~ ~ ~ 0.5");
				}
				return (drink ? "drank " : "ate ") + name + (food != null ? ", food " + Hunger.describe() : "") + note;
			}

			public String release(int ticksHeld) {
				return String.format(Locale.ROOT, "stopped %s after %.1fs; nothing used up", drink ? "drinking" : "eating", ticksHeld / 20.0);
			}
		});
	}

	private static void giveEffect(MobEffectInstance i) {
		Mannequin m = Avatar.entity();
		if (m == null) {
			return;
		}
		String secs = i.isInfiniteDuration() ? "infinite" : String.valueOf(Math.max(1, i.getDuration() / 20));
		Avatar.send("effect give " + m.getUUID() + " " + i.getEffect().unwrapKey().orElseThrow().identifier() + " " + secs + " "
			+ i.getAmplifier() + " " + !i.isVisible());
	}

	// ---- thrown items (SnowballItem, EggItem, EnderpearlItem) ----

	/**
	 * ThrowablePotionItem.use: thrown 20 degrees above where you look (the offset bends only the up-down part, as
	 * Projectile.shootFromRotation does), at 0.5 a tick, with vanilla's spread.
	 */
	private static String throwPotion(Mannequin m, ItemStack held, boolean creative) {
		boolean lingering = held.is(Items.LINGERING_POTION), bottle = held.is(Items.EXPERIENCE_BOTTLE); // ExperienceBottleItem: 0.7 a tick
		float yaw = Motor.yaw() * Mth.DEG_TO_RAD, pitch = Motor.pitch() * Mth.DEG_TO_RAD, lifted = (Motor.pitch() - 20f) * Mth.DEG_TO_RAD;
		Vec3 dir = new Vec3(-Mth.sin(yaw) * Mth.cos(pitch), -Mth.sin(lifted), Mth.cos(yaw) * Mth.cos(pitch)).normalize()
			.add(RAND.triangle(0, 0.0172275), RAND.triangle(0, 0.0172275), RAND.triangle(0, 0.0172275)).scale(bottle ? 0.7 : 0.5);
		Vec3 own = Motor.movement();
		dir = dir.add(own.x, m.onGround() ? 0 : m.getDeltaMovement().y, own.z);
		Vec3 eye = m.getEyePosition();
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:%s %.3f %.3f %.3f {Owner:%s,Motion:%s,Item:%s}", bottle ? "experience_bottle" : lingering ? "lingering_potion" : "splash_potion",
			m.getX(), eye.y - 0.1, m.getZ(), uuidNbt(m.getUUID()), motionNbt(dir), Inventory.snbt(held.copyWithCount(1))));
		sound(lingering ? SoundEvents.LINGERING_POTION_THROW : SoundEvents.SPLASH_POTION_THROW, "neutral", m.position(), 0.5f, 0.4f / (RAND.nextFloat() * 0.4f + 0.8f));
		swing(m);
		String name = Inventory.name(held);
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		return "threw " + name;
	}

	private static String throwItem(Mannequin m, ItemStack held, boolean creative) {
		boolean pearl = held.getItem() instanceof EnderpearlItem;
		long now = System.currentTimeMillis();
		if (pearl && now < pearlReadyMs) {
			return "the ender pearl is still cooling down";
		}
		boolean ice = held.getItem() instanceof net.minecraft.world.item.IceBallItem; // 26.4 (IceBallItem.use: same speed and spread)
		String type = pearl ? "ender_pearl" : held.getItem() instanceof EggItem ? "egg" : ice ? "ice_ball" : "snowball";
		UUID id = UUID.randomUUID();
		Vec3 eye = m.getEyePosition();
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:%s %.3f %.3f %.3f {UUID:%s,Owner:%s,Motion:%s,Item:%s}", type, m.getX(), eye.y - 0.1,
			m.getZ(), uuidNbt(id), uuidNbt(m.getUUID()), motionNbt(shot(m, 1.5f, 1f)), Inventory.snbt(held.copyWithCount(1))));
		SoundEvent s = pearl ? SoundEvents.ENDER_PEARL_THROW : held.getItem() instanceof EggItem ? SoundEvents.EGG_THROW
			: ice ? SoundEvents.ICE_BALL_THROW : SoundEvents.SNOWBALL_THROW;
		sound(s, "neutral", m.position(), 0.5f, 0.4f / (RAND.nextFloat() * 0.4f + 0.8f));
		swing(m);
		String name = Inventory.name(held);
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		if (pearl) {
			pearlReadyMs = now + 1000; // Items.ENDER_PEARL useCooldown(1.0F)
			OUR_PEARLS.add(id);
		}
		return "threw the " + name;
	}

	private static long windReadyMs;

	/** WindChargeItem.use: thrown at 1.5 from the eyes, half a second's cooldown (its use_cooldown component). */
	private static String throwWindCharge(Mannequin m, ItemStack held, boolean creative) {
		long now = System.currentTimeMillis();
		if (now < windReadyMs) {
			return "the wind charge is still cooling down";
		}
		windReadyMs = now + 500;
		Vec3 eye = m.getEyePosition();
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:wind_charge %.3f %.3f %.3f {Owner:%s,Motion:%s}", m.getX(), eye.y, m.getZ(),
			uuidNbt(m.getUUID()), motionNbt(shot(m, 1.5f, 1f))));
		sound(SoundEvents.WIND_CHARGE_THROW.value(), "neutral", m.position(), 0.5f, 0.4f / (RAND.nextFloat() * 0.4f + 0.8f));
		swing(m);
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		return "threw the wind charge";
	}

	// A blast's launch, as ServerPlayer.onExplosionHit tracks it for a player: where it caught the mannequin, what caused
	// it, and for wind charges the fall damage it spares (LivingEntity.causeFallDamage counts only the fall below the
	// impact point), which vanilla gives players only.
	private static @Nullable Vec3 impulseAt;
	private static @Nullable Entity impulseCause;
	private static boolean impulseRose, impulseTopped;
	private static int impulseGrace;
	private static double impulseLastY, impulseTopY;

	/** Each tick: the top of the launch fires fall_after_explosion; until it lands, fall distance only counts below the impact. */
	static void tickImpulse(@Nullable Mannequin m) {
		if (impulseAt == null || m == null) {
			return;
		}
		double dy = m.getY() - impulseLastY;
		impulseLastY = m.getY();
		impulseTopY = Math.max(impulseTopY, m.getY());
		if (impulseGrace > 0) {
			impulseGrace--;
		}
		if (dy > 0.01) {
			impulseRose = true;
		} else if (impulseRose && !impulseTopped && dy < -0.02) {
			// ServerPlayer.trackStartFallingPosition: the first tick of falling, from the highest point. The client gets
			// the mannequin's position every other tick (updateInterval 2), so a tick that didn't move isn't the top.
			// Taking one for the top measured a launch at 6 blocks (2026-12-02), short of the 7 Who Needs Rockets? needs.
			impulseTopped = true;
			Vec3 top = new Vec3(m.getX(), impulseTopY, m.getZ());
			if (Boolean.getBoolean("mc2p.dev")) {
				Mc2pClient.LOG.info(String.format(Locale.ROOT, "impulse: from y %.2f to the top at %.2f", impulseAt.y, top.y));
			}
			if (impulseAt.y <= top.y) {
				Advancements.fallAfterExplosion(impulseAt, top, impulseCause);
			}
		}
		if (!m.onGround()) {
			Avatar.send(String.format(Locale.ROOT, "data modify entity %s fall_distance set value %.3fd", m.getUUID(), Math.max(0, impulseAt.y - m.getY())));
		} else if (impulseTopped || impulseGrace == 0) {
			impulseAt = null;
			impulseCause = null;
		}
	}

	/**
	 * ClientPacketListenerMixin: an explosion. A wind charge's burst rarely reaches the client as an entity (thrown at
	 * the feet it bursts the tick after it's made), but the burst itself does, with its sound. One within the knockback
	 * reach of the body (twice the 1.2 radius, ServerExplosion) is a launch (ServerPlayer.onExplosionHit).
	 */
	public static void onExplosion(Vec3 center, net.minecraft.core.Holder<SoundEvent> sound) {
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		if (m == null || level == null || center.distanceTo(m.getBoundingBox().getCenter()) > 2.4 + 0.9) {
			return;
		}
		Entity cause = null;
		if (sound.is(SoundEvents.WIND_CHARGE_BURST.unwrapKey().orElseThrow())) {
			cause = new net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge(net.minecraft.world.entity.EntityTypes.WIND_CHARGE, level);
		} else if (sound.is(SoundEvents.BREEZE_WIND_CHARGE_BURST.unwrapKey().orElseThrow())) {
			cause = new net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.BreezeWindCharge(net.minecraft.world.entity.EntityTypes.BREEZE_WIND_CHARGE, level);
		}
		if (cause != null) {
			startImpulse(m.position(), cause);
		}
	}

	/** Fireballs the mannequin hit back: id to when (Hands.swingAt). */
	private static final Map<UUID, Long> RETURNED = new HashMap<>();

	static void returned(Entity fireball) {
		if (fireball instanceof net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball) {
			RETURNED.put(fireball.getUUID(), System.currentTimeMillis());
		}
	}

	/**
	 * Ghast.isReflectedFireball: a fireball a player sent back deals a ghast 1000, through its fire immunity. A returned
	 * fireball of ours about to reach a ghast (within 3 ticks of flight) deals that 1000 while it still exists, the
	 * fireball as the direct source and the mannequin as the cause. Its type is mob_projectile, since only a player's
	 * returned fireball gets past the immunity.
	 */
	private static void tickReturned(Minecraft mc, @Nullable Mannequin m) {
		if (RETURNED.isEmpty() || mc.level == null || m == null) {
			return;
		}
		long now = System.currentTimeMillis();
		RETURNED.entrySet().removeIf(en -> {
			Entity f = null;
			for (Entity e : mc.level.entitiesForRendering()) {
				if (e.getUUID().equals(en.getKey())) {
					f = e;
					break;
				}
			}
			if (f == null) {
				return now - en.getValue() > 2000;
			}
			Vec3 from = f.position(), to = from.add(f.getDeltaMovement().scale(3));
			for (var g : mc.level.getEntitiesOfClass(net.minecraft.world.entity.monster.Ghast.class, new AABB(from, to).inflate(3), x -> x.isAlive())) {
				if (g.getBoundingBox().inflate(0.5).clip(from, to).isPresent() || g.getBoundingBox().inflate(0.5).contains(from)) {
					Avatar.send("damage " + g.getUUID() + " 1000 minecraft:mob_projectile by " + f.getUUID() + " from " + m.getUUID());
					return true;
				}
			}
			return now - en.getValue() > 10_000;
		});
	}

	/** A launch or a mace smash: from here on, a fall only hurts for the part below this point (LivingEntity.causeFallDamage). */
	static void startImpulse(Vec3 at, @Nullable Entity cause) {
		Mannequin m = Avatar.entity();
		impulseAt = at;
		impulseCause = cause;
		impulseRose = impulseTopped = false;
		impulseGrace = 40;
		impulseLastY = impulseTopY = m != null ? m.getY() : at.y;
	}

	/** A pearl of ours landing: vanilla skips the 5 damage for a non-player owner, but a pearl should cost the mannequin what it costs you. */
	static void onUnload(Entity e) {
		Mannequin mw = Avatar.entity();
		// AbstractWindCharge.explode: a burst within reach of the body launches it (ServerExplosion's knockback).
		if (e instanceof net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.AbstractWindCharge && mw != null && impulseAt == null
				&& e.position().distanceTo(mw.getBoundingBox().getCenter()) < 3.0) {
			impulseAt = mw.position();
			impulseCause = e;
			impulseRose = impulseTopped = false;
			impulseGrace = 40; // LivingEntity.applyPostImpulseGraceTime(40)
			impulseLastY = impulseTopY = mw.getY();
		}
		if (OUR_PEARLS.remove(e.getUUID())) {
			Mannequin m = Avatar.entity();
			if (m != null) {
				Avatar.send("damage " + m.getUUID() + " 5 minecraft:ender_pearl");
				Motor.zeroVelocity();
				Events.add("the ender pearl landed", null);
			}
		}
		OUR_ARROWS.remove(e.getUUID());
	}

	// ---- the bow (BowItem.releaseUsing, Player.getProjectile, AbstractArrow) ----

	private static Start bow(Mannequin m, ClientLevel level, ItemStack bow, boolean creative) {
		if (Inventory.findArrow() < 0 && !creative) {
			return Start.done("no arrows to shoot");
		}
		UseEffects ue = bow.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		return new Start(null, new Hold() {
			public int fullTicks() {
				return -1;
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public String complete() {
				return release(20);
			}

			public String release(int ticksHeld) {
				if (!(Inventory.held().getItem() instanceof BowItem)) {
					return "stopped: the bow isn't in hand anymore";
				}
				float t = ticksHeld / 20f;
				float pow = Math.min(1f, (t * t + t * 2f) / 3f);
				if (pow < 0.1f) {
					return "let go too soon; no arrow left the bow";
				}
				int slot = Inventory.findArrow();
				if (slot < 0 && !creative) {
					return "no arrows to shoot";
				}
				ItemStack arrow = slot >= 0 ? Inventory.get(slot).copyWithCount(1) : new ItemStack(Items.ARROW);
				ItemStack held = Inventory.held();
				boolean infinity = Hands.enchantLevel(level, Enchantments.INFINITY, held) > 0 && arrow.is(Items.ARROW);
				boolean free = creative || infinity;
				boolean crit = pow == 1f;
				UUID id = UUID.randomUUID();
				Vec3 eye = m.getEyePosition();
				Vec3 motion = shot(m, pow * 3f, 1f);
				StringBuilder nbt = new StringBuilder("{UUID:").append(uuidNbt(id))
					.append(",Owner:").append(ownerFor(level, m, id, new Vec3(m.getX(), eye.y - 0.1, m.getZ()), motion))
					.append(",Motion:").append(motionNbt(motion))
					.append(",pickup:").append(free ? "2b" : "1b") // 1 = anyone may pick it up, 2 = creative only (Infinity's copies)
					.append(",crit:").append(crit ? "1b" : "0b")
					.append(",item:").append(Inventory.snbt(arrow))
					.append(",weapon:").append(Inventory.snbt(held.copyWithCount(1))); // Power and Punch read the bow at hit time
				if (Hands.enchantLevel(level, Enchantments.FLAME, held) > 0) {
					nbt.append(",Fire:2000s"); // Flame applies only when vanilla spawns the arrow: ignite for 100 s
				}
				nbt.append('}');
				String type = arrow.is(Items.SPECTRAL_ARROW) ? "spectral_arrow" : "arrow";
				Avatar.send(String.format(Locale.ROOT, "summon minecraft:%s %.3f %.3f %.3f %s", type, m.getX(), eye.y - 0.1, m.getZ(), nbt));
				sound(SoundEvents.ARROW_SHOOT, "player", m.position(), 1f, 1f / (RAND.nextFloat() * 0.4f + 1.2f) + pow * 0.5f);
				if (!creative) {
					Inventory.damageHeld(1, level);
				}
				if (!free && slot >= 0) {
					Inventory.adjust(slot, -1);
				}
				if (!free) {
					OUR_ARROWS.put(id, arrow);
				}
				FLYING.put(id, new long[] {System.currentTimeMillis(), 0});
				ARROW_POWER.put(id, Hands.enchantLevel(level, Enchantments.POWER, held));
				noteArrow(id, held);
				return String.format(Locale.ROOT, "shot an arrow at %.0f%% power%s", pow * 100, crit ? ", critical" : "");
			}
		});
	}

	// ---- crossbow (CrossbowItem, ProjectileWeaponItem) ----

	/** The weapon each arrow of ours left, for killed_by_arrow; cleared a minute after the shot. */
	private static final Map<UUID, ItemStack> ARROW_WEAPON = new HashMap<>();
	private static final Map<UUID, Long> ARROW_SHOT_MS = new HashMap<>();
	/** What each arrow has killed so far: a piercing arrow's kills count together. */
	private static final Map<UUID, List<LivingEntity>> ARROW_KILLS = new HashMap<>();

	private static void noteArrow(UUID id, ItemStack weapon) {
		long now = System.currentTimeMillis();
		ARROW_SHOT_MS.entrySet().removeIf(e -> {
			if (now - e.getValue() > 60_000) {
				ARROW_WEAPON.remove(e.getKey());
				ARROW_KILLS.remove(e.getKey());
				return true;
			}
			return false;
		});
		ARROW_WEAPON.put(id, weapon.copyWithCount(1));
		ARROW_SHOT_MS.put(id, now);
	}

	/** Body.creditKills: an arrow of ours killed something. */
	static void arrowKilled(UUID arrow, LivingEntity victim) {
		List<LivingEntity> kills = ARROW_KILLS.computeIfAbsent(arrow, k -> new ArrayList<>());
		if (!kills.contains(victim)) {
			kills.add(victim);
		}
		Advancements.killedByArrow(kills, ARROW_WEAPON.get(arrow));
	}

	/**
	 * A loaded crossbow shoots; an empty one starts loading. Loading takes 1.25 s less 0.25 per Quick Charge level and
	 * takes one arrow; Multishot loads two more copies that can't be picked up (ProjectileWeaponItem.useAmmo).
	 */
	private static Start crossbow(Mannequin m, ClientLevel level, ItemStack xbow, boolean creative) {
		ChargedProjectiles charged = xbow.get(DataComponents.CHARGED_PROJECTILES);
		if (charged != null && !charged.isEmpty()) {
			swing(m);
			return Start.done(shootCrossbow(m, level, xbow, charged, creative));
		}
		if (Inventory.findArrow() < 0 && !creative) {
			return Start.done("no arrows to load");
		}
		int quick = Hands.enchantLevel(level, Enchantments.QUICK_CHARGE, xbow);
		int chargeTicks = Mth.floor(Math.max(0f, 1.25f - 0.25f * quick) * 20f); // CrossbowItem.getChargeDuration
		UseEffects ue = xbow.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		boolean[] live = {true};
		// CrossbowItem.onUseTick: a sound at 20% and (without Quick Charge) at 50% of the charge.
		Actions.later(Mth.ceil(chargeTicks * 0.2f), () -> {
			if (live[0]) {
				sound(quick > 0 ? SoundEvent.createVariableRangeEvent(net.minecraft.resources.Identifier.withDefaultNamespace("item.crossbow.quick_charge_" + Math.min(quick, 3)))
					: SoundEvents.CROSSBOW_LOADING_START.value(), "player", m.position(), 0.5f, 1f);
			}
		});
		if (quick == 0) {
			Actions.later(Mth.ceil(chargeTicks * 0.5f), () -> {
				if (live[0]) {
					sound(SoundEvents.CROSSBOW_LOADING_MIDDLE.value(), "player", m.position(), 0.5f, 1f);
				}
			});
		}
		return new Start(null, new Hold() {
			public int fullTicks() {
				return Math.max(1, chargeTicks);
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public String complete() {
				live[0] = false;
				return load(level, creative);
			}

			public String release(int ticksHeld) {
				live[0] = false;
				return ticksHeld >= chargeTicks ? load(level, creative) : String.format(Locale.ROOT,
					"let go after %.2fs; loading takes %.2fs, so it isn't loaded", ticksHeld / 20.0, chargeTicks / 20.0);
			}
		});
	}

	private static String load(ClientLevel level, boolean creative) {
		ItemStack xbow = Inventory.held();
		if (!(xbow.getItem() instanceof net.minecraft.world.item.CrossbowItem)) {
			return "stopped: the crossbow isn't in hand anymore";
		}
		int slot = Inventory.findArrow();
		if (slot < 0 && !creative) {
			return "no arrows to load";
		}
		ItemStack arrow = slot >= 0 ? Inventory.get(slot).copyWithCount(1) : new ItemStack(Items.ARROW);
		int count = 1 + 2 * Hands.enchantLevel(level, Enchantments.MULTISHOT, xbow); // multishot: projectile_count +2 a level
		List<ItemStack> drawn = new ArrayList<>();
		drawn.add(arrow);
		for (int i = 1; i < count; i++) {
			ItemStack copy = arrow.copy();
			copy.set(DataComponents.INTANGIBLE_PROJECTILE, net.minecraft.util.Unit.INSTANCE);
			drawn.add(copy);
		}
		if (!creative && slot >= 0) {
			Inventory.adjust(slot, -1);
		}
		ItemStack loaded = xbow.copy();
		loaded.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.ofNonEmpty(drawn));
		Inventory.replaceHeld(loaded);
		Mannequin m = Avatar.entity();
		if (m != null) {
			sound(SoundEvents.CROSSBOW_LOADING_END.value(), "player", m.position(), 1f, 1f / (RAND.nextFloat() * 0.5f + 1f) + 0.2f);
		}
		return count > 1 ? "loaded the crossbow (" + count + " arrows)" : "loaded the crossbow";
	}

	/**
	 * CrossbowItem.performShooting: every loaded arrow at power 3.15, spread evenly over 10 degrees each side for
	 * Multishot, critical (a player's always are), with Piercing's PierceLevel. Unlike a bow, the shooter's own motion
	 * isn't added (Projectile.shoot).
	 */
	private static String shootCrossbow(Mannequin m, ClientLevel level, ItemStack xbow, ChargedProjectiles charged, boolean creative) {
		List<ItemStack> arrows = charged.itemCopies().toList();
		ItemStack fired = xbow.copy();
		fired.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.EMPTY);
		Inventory.replaceHeld(fired);
		int pierce = Hands.enchantLevel(level, Enchantments.PIERCING, xbow);
		float maxAngle = arrows.size() > 1 ? 10f * Hands.enchantLevel(level, Enchantments.MULTISHOT, xbow) : 0f;
		float step = arrows.size() == 1 ? 0f : 2f * maxAngle / (arrows.size() - 1);
		float offset = (arrows.size() - 1) % 2 * step / 2f, direction = 1f;
		float yaw = Motor.yaw(), pitch = Motor.pitch();
		Vec3 view = Hands.look();
		Vec3 up = angles(pitch - 90f, yaw);
		Vec3 eye = m.getEyePosition();
		int shot = 0;
		for (int i = 0; i < arrows.size(); i++) {
			ItemStack arrow = arrows.get(i).copyWithCount(1);
			if (arrow.isEmpty()) {
				continue;
			}
			float angle = offset + direction * ((i + 1) / 2) * step;
			direction = -direction;
			org.joml.Vector3f v = view.toVector3f().rotate(new org.joml.Quaternionf().setAngleAxis(angle * Mth.DEG_TO_RAD, (float) up.x, (float) up.y, (float) up.z));
			Vec3 motion = new Vec3(v.x(), v.y(), v.z()).normalize()
				.add(RAND.triangle(0, 0.0172275), RAND.triangle(0, 0.0172275), RAND.triangle(0, 0.0172275)).scale(3.15f);
			boolean intangible = arrow.has(DataComponents.INTANGIBLE_PROJECTILE);
			arrow.remove(DataComponents.INTANGIBLE_PROJECTILE);
			UUID id = UUID.randomUUID();
			StringBuilder nbt = new StringBuilder("{UUID:").append(uuidNbt(id))
				.append(",Owner:").append(ownerFor(level, m, id, new Vec3(m.getX(), m.getEyeY() - 0.1, m.getZ()), motion))
				.append(",Motion:").append(motionNbt(motion))
				.append(",pickup:").append(creative || intangible ? "2b" : "1b")
				.append(",crit:1b")
				.append(",SoundEvent:\"minecraft:item.crossbow.hit\"") // CrossbowItem.createProjectile
				.append(",item:").append(Inventory.snbt(arrow))
				.append(",weapon:").append(Inventory.snbt(fired.copyWithCount(1)));
			if (pierce > 0) {
				nbt.append(",PierceLevel:").append(pierce).append('b');
			}
			nbt.append('}');
			String type = arrow.is(Items.SPECTRAL_ARROW) ? "spectral_arrow" : "arrow";
			Avatar.send(String.format(Locale.ROOT, "summon minecraft:%s %.3f %.3f %.3f %s", type, m.getX(), eye.y - 0.1, m.getZ(), nbt));
			float soundPitch = i == 0 ? 1f : 1f / (RAND.nextFloat() * 0.5f + 1.8f) + ((i & 1) == 1 ? 0.63f : 0.43f); // CrossbowItem.getShotPitch
			sound(SoundEvents.CROSSBOW_SHOOT, "player", m.position(), 1f, soundPitch);
			if (!creative) {
				Inventory.damageHeld(1, level);
			}
			if (!creative && !intangible) {
				OUR_ARROWS.put(id, arrow);
			}
			FLYING.put(id, new long[] {System.currentTimeMillis(), 0});
			noteArrow(id, fired);
			shot++;
		}
		Advancements.shotCrossbow(fired);
		return shot > 1 ? "shot the crossbow (" + shot + " arrows)" : "shot the crossbow";
	}

	// ---- spear (KineticWeapon) ----

	/**
	 * A spear held out in a charge, KineticWeapon.damageEntities each tick after its delay: along the look from 2 to
	 * 4.5 blocks (plus this tick's own forward movement), each thing it meets is struck at most once every 10 ticks, with
	 * damage when the mannequin closes on it fast enough (1 + its closing speed x the damage multiplier, plus
	 * enchantments), knockback when the mannequin itself is fast enough, and a dismount when faster still. Speeds are in
	 * blocks a second. Only code can make an entity use an item, so the mod runs the charge.
	 */
	private static Start spear(Mannequin m, ClientLevel level, ItemStack held) {
		net.minecraft.world.item.component.KineticWeapon kw = held.get(DataComponents.KINETIC_WEAPON);
		net.minecraft.world.item.component.AttackRange range = held.getOrDefault(DataComponents.ATTACK_RANGE,
			new net.minecraft.world.item.component.AttackRange(2f, 4.5f, 2f, 6.5f, 0.125f, 0.5f));
		UseEffects ue = held.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		ItemStack spear = held.copyWithCount(1);
		Map<Entity, Integer> stabbed = new HashMap<>(); // LivingEntity.recentKineticEnemies, from the start of this use
		int[] struck = {0};
		kw.sound().ifPresent(s -> sound(s.value(), "player", m.position(), 1f, 1f));
		return new Start(null, new Hold() {
			public int fullTicks() {
				return -1;
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public void tick(int ticksHeld) {
				Mannequin me = Avatar.entity();
				if (me == null || ticksHeld < kw.delayTicks() || !(Inventory.held().has(DataComponents.KINETIC_WEAPON))) {
					return;
				}
				int t = ticksHeld - kw.delayTicks();
				Vec3 look = Hands.look(), own = Motor.movement(), eye = me.getEyePosition(); // KineticWeapon.getMotion: getKnownSpeed
				double mySpeed = look.dot(own.scale(20));
				Vec3 from = eye.add(look.scale(range.minReach()));
				Vec3 to = eye.add(look.scale(range.maxReach() + Math.max(0, own.dot(look))));
				var wall = level.clip(new net.minecraft.world.level.ClipContext(eye, to, net.minecraft.world.level.ClipContext.Block.COLLIDER,
					net.minecraft.world.level.ClipContext.Fluid.NONE, me));
				if (wall.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
					to = wall.getLocation();
				}
				Vec3 a = from, b = to;
				boolean any = false;
				for (Entity e : level.getEntities(me, new AABB(from, to).inflate(1.0 + range.hitboxMargin()),
						x -> x.isAlive() && !x.isSpectator() && x.isPickable() && (x instanceof LivingEntity || x instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart))) {
					AABB box = e.getBoundingBox().inflate(range.hitboxMargin());
					if (!box.contains(a) && box.clip(a, b).isEmpty()) {
						continue;
					}
					Entity target = e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart p ? p.parentMob : e;
					Integer last = stabbed.get(target);
					if (last != null && ticksHeld - last < kw.contactCooldownTicks()) {
						continue;
					}
					stabbed.put(target, ticksHeld);
					// The target's getKnownSpeed is how far it moved in its last tick (Entity.java:596). The client's
					// getDeltaMovement for a mob it only hears about can be far off: a standing NoAI zombie read as 60
					// blocks a second toward the mannequin on 2026-12-02, and a stab worked out from that did 61 damage.
					Vec3 targetMoved = target.position().subtract(target.xo, target.yo, target.zo);
					double rel = Math.max(0, mySpeed - look.dot(targetMoved.scale(20)));
					boolean dismount = kw.dismountConditions().map(c -> c.test(t, mySpeed, rel, 1.0)).orElse(false);
					boolean knock = kw.knockbackConditions().map(c -> c.test(t, mySpeed, rel, 1.0)).orElse(false);
					boolean dmg = kw.damageConditions().map(c -> c.test(t, mySpeed, rel, 1.0)).orElse(false);
					if (Boolean.getBoolean("mc2p.dev")) {
						Mc2pClient.LOG.info(String.format(Locale.ROOT, "spear: %s at tick %d, speed %.2f, relative %.2f, damage %s knockback %s dismount %s",
							Body.who(target), t, mySpeed, rel, dmg, knock, dismount));
					}
					if (!dismount && !knock && !dmg) {
						continue;
					}
					any = true;
					struck[0]++;
					if (dmg) {
						float damage = 1f + Mth.floor(rel * kw.damageMultiplier()); // the attack damage attribute's base value is 1
						int sharp = Hands.enchantLevel(level, Enchantments.SHARPNESS, spear);
						if (sharp > 0) {
							damage += 0.5f * sharp + 0.5f;
						}
						if (target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon d && e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart part) {
							Dragon.hit(me, d, part, damage, false);
						} else {
							Avatar.send(String.format(Locale.ROOT, "damage %s %.2f minecraft:spear by %s", target.getUUID(), damage, me.getUUID()));
							Body.noteOurHit(target, damage);
						}
						if (!Actions.creative()) {
							Inventory.damageHeld(1, level); // Weapon(1): a durability point a hit
						}
					}
					if (knock && target instanceof LivingEntity && !(target instanceof net.minecraft.world.entity.player.Player)) {
						// Player.causeExtraKnockback at 0.4 in the facing, on top of the target's own motion.
						Vec3 v = target.getDeltaMovement(), k = new Vec3(look.x, 0, look.z).normalize().scale(0.4);
						Avatar.send(String.format(Locale.ROOT, "data modify entity %s Motion set value [%.4fd,%.4fd,%.4fd]", target.getUUID(), v.x + k.x, v.y + 0.1, v.z + k.z));
					}
					if (dismount && target.isPassenger()) {
						Avatar.send("ride " + target.getUUID() + " dismount");
					}
				}
				if (any) {
					kw.hitSound().ifPresent(s -> sound(s.value(), "player", me.position(), 1f, 1f));
					Advancements.spearMobs((int) stabbed.keySet().stream().filter(x -> x instanceof LivingEntity).count());
				}
			}

			public String complete() {
				return release(0);
			}

			public String release(int ticksHeld) {
				return struck[0] == 0 ? String.format(Locale.ROOT, "held the spear out for %.1fs; it struck nothing", ticksHeld / 20.0)
					: String.format(Locale.ROOT, "the spear charge struck %d time%s (%d different targets)", struck[0], struck[0] == 1 ? "" : "s", stabbed.size());
			}
		});
	}

	// ---- shield (BlocksAttacks) ----

	/** Held up for as long as [use] lasts (Shield does the blocking). */
	private static Start shield(ItemStack held) {
		UseEffects ue = held.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		ItemStack shield = held.copyWithCount(1);
		Shield.raise(shield, 0);
		return new Start(null, new Hold() {
			public int fullTicks() {
				return -1;
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public void tick(int ticksHeld) {
				Shield.raise(shield, ticksHeld);
			}

			public String complete() {
				return release(0);
			}

			public String release(int ticksHeld) {
				Shield.lower();
				return String.format(Locale.ROOT, "held the shield up for %.1fs", ticksHeld / 20.0);
			}
		});
	}

	// ---- spyglass (SpyglassItem) ----

	/**
	 * Held up for as long as [use] lasts, 60 s at most (SpyglassItem.USE_DURATION). Each tick counts as using it, with
	 * whatever the crosshair ray meets within 100 blocks (using_item's looking_at). Looks while it's held, and the one
	 * right after, are zoomed (CameraMixin).
	 */
	/** The spyglass's last hold tick, and how long the look after it stays zoomed (CameraMixin). */
	private static volatile long scopedAtMs, zoomLookUntilMs;

	/** Looking through the spyglass now, or the look that ends the chain that used it. */
	public static boolean zoomed() {
		long now = System.currentTimeMillis();
		return now - scopedAtMs < 250 || now < zoomLookUntilMs;
	}

	/** Bridge: the zoomed look was taken; later ones see normally. */
	static void zoomLookTaken() {
		zoomLookUntilMs = 0;
	}

	private static Start spyglass(Mannequin m, ItemStack held) {
		sound(SoundEvents.SPYGLASS_USE, "player", m.position(), 1f, 1f);
		UseEffects ue = held.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		ItemStack glass = held.copyWithCount(1);
		return new Start(null, new Hold() {
			public int fullTicks() {
				return 1200;
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public void tick(int ticksHeld) {
				Advancements.usingItem(glass);
				scopedAtMs = System.currentTimeMillis();
			}

			public String complete() {
				return release(1200);
			}

			public String release(int ticksHeld) {
				zoomLookUntilMs = System.currentTimeMillis() + 3000;
				Mannequin now = Avatar.entity();
				if (now != null) {
					sound(SoundEvents.SPYGLASS_STOP_USING, "player", now.position(), 1f, 1f);
				}
				var level = Minecraft.getInstance().level;
				Entity seen = now == null || level == null ? null : Criteria.lookingAt(level, now);
				return String.format(Locale.ROOT, "looked through the spyglass for %.1fs%s", ticksHeld / 20.0,
					seen != null ? String.format(Locale.ROOT, "; the crosshair was on %s, %.0f blocks away", Body.who(seen), seen.distanceTo(now)) : "");
			}
		});
	}

	// ---- trident (TridentItem, ThrownTrident) ----

	/** Loyalty tridents of ours in flight: id to the stack, handed back when one comes home (tickTridents). */
	private static final Map<UUID, ItemStack> TRIDENTS = new HashMap<>();
	private static final Map<UUID, Vec3> TRIDENT_LAST = new HashMap<>();

	/**
	 * TridentItem.releaseUsing: held at least 10 ticks, then thrown at 2.5 with the thrower's own motion added; it takes 1
	 * wear and leaves the hand. A Riptide trident launches the thrower instead (Riptide).
	 */
	private static Start trident(Mannequin m, ClientLevel level, ItemStack held, boolean creative) {
		if (held.nextDamageWillBreak()) {
			return Start.done("the trident would break; it won't throw");
		}
		boolean riptide = Hands.enchantLevel(level, Enchantments.RIPTIDE, held) > 0;
		UseEffects ue = held.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT);
		return new Start(null, new Hold() {
			public int fullTicks() {
				return -1;
			}

			public float speed() {
				return ue.speedMultiplier();
			}

			public boolean canSprint() {
				return ue.canSprint();
			}

			public String complete() {
				return release(20);
			}

			public String release(int ticksHeld) {
				ItemStack now = Inventory.held();
				if (!(now.getItem() instanceof net.minecraft.world.item.TridentItem)) {
					return "stopped: the trident isn't in hand anymore";
				}
				if (ticksHeld < 10) {
					return "let go too soon; a trident needs half a second of drawing back";
				}
				if (riptide) {
					return Riptide.launch(m, level, now, creative); // it stays in hand and launches you instead
				}
				ItemStack thrown = now.copyWithCount(1);
				if (!creative) {
					thrown.setDamageValue(thrown.getDamageValue() + 1); // hurtWithoutBreaking(1)
				}
				UUID id = UUID.randomUUID();
				Vec3 eye = m.getEyePosition();
				Vec3 motion = shot(m, 2.5f, 1f);
				String nbt = "{UUID:" + uuidNbt(id) + ",Owner:" + ownerFor(level, m, id, new Vec3(m.getX(), eye.y - 0.1, m.getZ()), motion) + ",Motion:" + motionNbt(motion)
					+ ",pickup:" + (creative ? "2b" : "1b") + ",item:" + Inventory.snbt(thrown) + "}";
				Avatar.send(String.format(Locale.ROOT, "summon minecraft:trident %.3f %.3f %.3f %s", m.getX(), eye.y - 0.1, m.getZ(), nbt));
				sound(SoundEvents.TRIDENT_THROW.value(), "player", m.position(), 1f, 1f);
				if (!creative) {
					Inventory.adjust(Inventory.selected(), -1);
				}
				FLYING.put(id, new long[] {System.currentTimeMillis(), 0});
				// Its way and the health of the mobs around, as thrown: a trident at a mob a few blocks off has hit it and
				// bounced back before the client first sees it, and tridentBounce had nothing from earlier to compare with,
				// so a hit inside the mob's damage cooldown went uncounted (2026-12-17).
				Vec3 across = new Vec3(motion.x, 0, motion.z);
				if (across.lengthSqr() > 0.01) {
					TRIDENT_DIR.put(id, across.normalize());
				}
				Map<Integer, Float> before = new HashMap<>();
				for (Entity x : level.getEntities(m, m.getBoundingBox().inflate(32))) {
					if (x instanceof LivingEntity l && x.isAlive()) {
						before.put(x.getId(), l.getHealth());
					}
				}
				TRIDENT_HEALTH.put(id, before);
				noteArrow(id, thrown);
				if (Hands.enchantLevel(level, Enchantments.LOYALTY, thrown) > 0) {
					TRIDENTS.put(id, thrown); // it comes back on its own; vanilla drops it from a non-player's reach (tickTridents)
				} else if (!creative) {
					OUR_ARROWS.put(id, thrown); // stuck in a block, it can be picked up like an arrow
				}
				return "threw the trident";
			}
		});
	}

	/**
	 * ThrownTrident.tick: a Loyalty trident flies back to its owner, but one owned by anything but a player is
	 * discarded once it's within reach, item and all. So when one of ours vanishes near the mannequin, it goes back in
	 * the inventory.
	 */
	private static void tickTridents(Minecraft mc, @Nullable Mannequin m) {
		if (TRIDENTS.isEmpty() || mc.level == null) {
			return;
		}
		Map<UUID, Entity> seen = new HashMap<>();
		for (Entity e : mc.level.entitiesForRendering()) {
			if (TRIDENTS.containsKey(e.getUUID())) {
				seen.put(e.getUUID(), e);
			}
		}
		TRIDENTS.entrySet().removeIf(en -> {
			Entity e = seen.get(en.getKey());
			if (e != null) {
				TRIDENT_LAST.put(en.getKey(), e.position());
				return false;
			}
			Vec3 last = TRIDENT_LAST.remove(en.getKey());
			if (last == null) {
				return false; // not seen yet: the summon is on its way
			}
			if (m != null && last.distanceTo(m.getEyePosition()) < m.getBbWidth() + 2.5) {
				if (!Inventory.addNew(en.getValue(), Inventory.snbt(en.getValue()))) {
					Avatar.send("execute at " + m.getUUID() + " run summon item ~ ~0.5 ~ {PickupDelay:40s,Item:" + Inventory.snbt(en.getValue()) + "}");
				}
				Events.add("the trident came back to your hand", null);
			} else {
				Events.add("your trident is gone (out of view)", null);
			}
			return true;
		});
	}

	/** Entity.calculateViewVector. */
	private static Vec3 angles(float pitch, float yaw) {
		float p = pitch * Mth.DEG_TO_RAD, y = -yaw * Mth.DEG_TO_RAD;
		float cy = Mth.cos(y), sy = Mth.sin(y), cp = Mth.cos(p), sp = Mth.sin(p);
		return new Vec3(sy * cp, -sp, cy * cp);
	}

	/** Our arrows and tridents whose owner was switched to a stand-in shooter (headingForPlayer): still ours. */
	static final java.util.Set<UUID> SWITCHED = new java.util.HashSet<>();

	/**
	 * Arrow and trident damage to a player scales with difficulty when the shooter is a living non-player
	 * (arrow.json, trident.json: when_caused_by_living_non_player; DamageSource.scalesWithDifficulty), which the
	 * mannequin is, and a player's doesn't. The causing entity is the projectile's owner at the hit
	 * (AbstractArrow.onHitEntity), so an arrow of ours whose next few ticks of flight run into a player before any block
	 * or other mob gets a stand-in owner: a marker (not living, so no scaling) named as the mannequin, so the death
	 * message still names it. The path is the arrow's own flight copied (AbstractArrow: move, then x0.99 in air or x0.6
	 * in water, then 0.05 down), checked against boxes grown by 0.3 as ProjectileUtil does, over the latency plus 3
	 * ticks. Only arrows heading for a player switch: a mob shot by the mannequin still turns on it. The owner goes back
	 * to the mannequin and the marker away 20 ticks later (a Loyalty trident flies back to its owner).
	 */
	private static void headingForPlayer(ClientLevel level, Mannequin m, AbstractArrow a) {
		UUID id = a.getUUID();
		if (SWITCHED.contains(id)) {
			return;
		}
		var p = playerFirst(level, m, a, a.position(), a.getDeltaMovement(), a.getBoundingBox(), a.isInWater());
		if (p != null) {
			Avatar.send("data modify entity " + id + " Owner set value " + uuidNbt(standInShooter(m, id, p)));
		}
	}

	/**
	 * The Owner for a shot the mod summons: the stand-in shooter when its first ticks of flight run into a player, which
	 * also covers a shot so close it would land before this client sees the arrow; else the mannequin. Given at spawn
	 * the stand-in can't make the arrow hit the mannequin it starts inside: a ray from inside a box finds no way in
	 * (AABB.clip), which is how ProjectileUtil looks for hits.
	 */
	static String ownerFor(ClientLevel level, Mannequin m, UUID id, Vec3 from, Vec3 motion) {
		AABB box = AABB.ofSize(from, 0.5, 0.5, 0.5);
		var p = playerFirst(level, m, null, from, motion, box, false);
		return uuidNbt(p != null ? standInShooter(m, id, p) : m.getUUID());
	}

	/** The player a projectile's next few ticks run into before any block or other mob, or null (headingForPlayer). */
	private static net.minecraft.world.entity.player.@Nullable Player playerFirst(ClientLevel level, Mannequin m, @Nullable Entity self,
			Vec3 pos, Vec3 vel, AABB box, boolean inWater) {
		int ticks = 3 + (int) Math.ceil(Motor.latencyTicks * 2);
		for (int i = 0; i < ticks && vel.lengthSqr() > 1.0E-6; i++) {
			Vec3 next = pos.add(vel);
			var wall = level.clip(new ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, self != null ? self : m));
			Vec3 end = wall.getType() == HitResult.Type.MISS ? next : wall.getLocation();
			Entity first = null;
			double best = Double.MAX_VALUE;
			for (Entity e : level.getEntities(self, box.move(pos.subtract(box.getCenter())).expandTowards(end.subtract(pos)).inflate(1.0),
					x -> x.canBeHitByProjectile() && x.isAlive() && !x.isSpectator() && x != m)) {
				var hit = e.getBoundingBox().inflate(0.3).clip(pos, end);
				if (hit.isPresent() && hit.get().distanceToSqr(pos) < best) {
					best = hit.get().distanceToSqr(pos);
					first = e;
				}
			}
			if (first instanceof net.minecraft.world.entity.player.Player p) {
				return p;
			}
			if (first != null || wall.getType() != HitResult.Type.MISS) {
				return null; // a mob or a block comes first
			}
			pos = next;
			vel = vel.scale(inWater ? 0.6 : 0.99).subtract(0, 0.05, 0);
		}
		return null;
	}

	/** A marker named as the mannequin, by the player the shot is heading for, to own it until it lands; its UUID. */
	private static UUID standInShooter(Mannequin m, UUID id, net.minecraft.world.entity.player.Player p) {
		SWITCHED.add(id);
		UUID shooter = UUID.randomUUID();
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:marker %.2f %.2f %.2f {UUID:%s,CustomName:%s,Tags:[\"mc2p_shooter\"]}",
			p.getX(), p.getY(), p.getZ(), uuidNbt(shooter), net.minecraft.nbt.StringTag.quoteAndEscape(m.getName().getString())));
		Actions.later(20, () -> {
			Avatar.send("data modify entity " + id + " Owner set value " + uuidNbt(m.getUUID()));
			Avatar.send("kill " + shooter);
		});
		Actions.later(60, () -> SWITCHED.remove(id));
		return shooter;
	}

	/** Whether a damage event's source is one of our shots, by its owner or, for one switched by headingForPlayer, by the arrow. */
	static boolean ours(net.minecraft.world.damagesource.DamageSource source) {
		Mannequin m = Avatar.entity();
		return m != null && (source.getEntity() == m || source.getDirectEntity() != null && SWITCHED.contains(source.getDirectEntity().getUUID()));
	}

	/** Body.onDamageEvent: one of our arrows hurt something (the damage event comes before the arrow is removed). */
	static void arrowHit(Entity arrow, Entity hurt) {
		LAST_SEEN.remove(arrow.getUUID());
		if (FLYING.remove(arrow.getUUID()) != null) {
			Events.add("your arrow hit " + Body.who(hurt), null);
		}
	}

	/**
	 * The block an arrow at rest is stuck in: it rests about 0.05 in front of the face it hit, so its own cell is air and
	 * the block is the solid one just past it. The arrow's own cell would name the air above the floor (u0) for an arrow
	 * in the floor (fixed 2026-12-15).
	 */
	private static @Nullable BlockPos stuckIn(ClientLevel level, Vec3 at) {
		BlockPos own = BlockPos.containing(at);
		if (!level.getBlockState(own).getCollisionShape(level, own).isEmpty()) {
			return own;
		}
		BlockPos best = null;
		double bestGap = 0.2;
		for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
			BlockPos p = own.relative(d);
			if (level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
				continue;
			}
			double gap = switch (d.getAxis()) {
				case X -> d.getStepX() > 0 ? own.getX() + 1 - at.x : at.x - own.getX();
				case Y -> d.getStepY() > 0 ? own.getY() + 1 - at.y : at.y - own.getY();
				case Z -> d.getStepZ() > 0 ? own.getZ() + 1 - at.z : at.z - own.getZ();
			};
			if (gap < bestGap) {
				bestGap = gap;
				best = p;
			}
		}
		return best;
	}

	/**
	 * Where our arrows end up, as a player watching them would see it: stuck in a block in view (with its offset),
	 * landed out of view, or gone out of sight. Hits on mobs are reported from their damage event (arrowHit).
	 */
	static void tickArrows(Minecraft mc) {
		tickTridents(mc, Avatar.entity());
		tickImpulse(Avatar.entity());
		tickReturned(mc, Avatar.entity());
		if (FLYING.isEmpty() || mc.level == null) {
			return;
		}
		Mannequin m = Avatar.entity();
		Map<UUID, Entity> loaded = new HashMap<>();
		for (Entity e : mc.level.entitiesForRendering()) {
			if (FLYING.containsKey(e.getUUID())) {
				loaded.put(e.getUUID(), e);
			}
		}
		long now = System.currentTimeMillis();
		FLYING.entrySet().removeIf(en -> {
			Entity e = loaded.get(en.getKey());
			long[] v = en.getValue();
			if (e == null) {
				AbstractArrow last = LAST_SEEN.remove(en.getKey());
				if (v[1] == 1) {
					Entity hit = last != null && m != null ? silentHit(mc.level, m, last) : null;
					if (hit instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart part) {
						// The dragon ignores an arrow whose owner isn't a player and uses it up; Dragon deals what it should have.
						Events.add("your arrow hit " + Body.who(part) + ": " + Dragon.arrowHit(m, part, last, ARROW_POWER.getOrDefault(en.getKey(), 0)), null);
						Advancements.hurt(part.parentMob, mc.level.damageSources().arrow(last, m), Float.NaN);
					} else if (hit instanceof LivingEntity hitMob) {
						// A hit inside the target's damage cooldown (Mobs' poke starts one every 5 s) still deals damage but
						// sends no damage event (LivingEntity.hurtServer, tookFullDamage false); the arrow is used up all the same.
						Events.add("your arrow hit " + Body.who(hitMob), null);
						Body.noteArrowHit(hitMob, en.getKey());
						Advancements.hurt(hitMob, mc.level.damageSources().arrow(last, m), Float.NaN);
					} else {
						Events.add("your arrow flew out of sight", null); // seen before, gone now without hitting anything
					}
					ARROW_POWER.remove(en.getKey());
					return true;
				}
				return now - v[0] > 3000; // the summon never showed up here
			}
			v[1] = 1;
			if (e instanceof AbstractArrow a) {
				LAST_SEEN.put(en.getKey(), a);
				if (m != null && !((AbstractArrowAccessor) a).mc2p$isInGround()) {
					headingForPlayer(mc.level, m, a);
				}
			}
			if (e instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident tr && m != null && !((AbstractArrowAccessor) tr).mc2p$isInGround()) {
				LivingEntity hitMob = tridentBounce(mc.level, m, tr, en.getKey());
				if (hitMob != null) {
					// As for an arrow in silentHit: a hit inside the mob's damage cooldown sends no damage event.
					Events.add("your trident hit " + Body.who(hitMob), null);
					Body.noteArrowHit(hitMob, en.getKey());
					Advancements.hurt(hitMob, mc.level.damageSources().trident(tr, m), Float.NaN);
					LAST_SEEN.remove(en.getKey());
					return true;
				}
			}
			if (e instanceof AbstractArrow a && ((AbstractArrowAccessor) a).mc2p$isInGround()) {
				Advancements.arrowLanded(e);
				BlockPos in = stuckIn(mc.level, e.position());
				Events.add(m != null && canSee(mc.level, m, e) ? String.format(Locale.ROOT, "your arrow stuck in %s at %s (%.0f blocks away)",
					in != null ? "the " + Vision.blockId(mc.level.getBlockState(in)) : "a block", offset(m, in != null ? Vec3.atBottomCenterOf(in) : e.position()),
					e.position().distanceTo(m.position())) : "your arrow landed out of view", null);
				return true;
			}
			return now - v[0] > 10_000;
		});
		TRIDENT_DIR.keySet().retainAll(FLYING.keySet());
		TRIDENT_HEALTH.keySet().retainAll(FLYING.keySet());
	}

	/** Each flying trident of ours: the way it was thrown (across), and the most health seen on each mob near its path. */
	private static final Map<UUID, Vec3> TRIDENT_DIR = new HashMap<>();
	private static final Map<UUID, Map<Integer, Float>> TRIDENT_HEALTH = new HashMap<>();

	/**
	 * A trident that hurt a mob without a damage event: it doesn't vanish like an arrow, it bounces back off the mob
	 * (ThrownTrident.onHitEntity deflects it, on the client as well as the server). So a trident turned around in the
	 * air beside a mob that has lost health since the throw hit that mob. Null otherwise.
	 */
	private static @Nullable LivingEntity tridentBounce(ClientLevel level, Mannequin m, net.minecraft.world.entity.projectile.arrow.ThrownTrident t, UUID id) {
		Vec3 v = t.getDeltaMovement(), across = new Vec3(v.x, 0, v.z);
		Map<Integer, Float> most = TRIDENT_HEALTH.computeIfAbsent(id, k -> new HashMap<>());
		List<Entity> near = level.getEntities(t, t.getBoundingBox().inflate(4), x -> x instanceof LivingEntity && x != m && x.isAlive());
		Vec3 dir = TRIDENT_DIR.get(id);
		if (dir == null) {
			if (across.lengthSqr() > 0.01) {
				TRIDENT_DIR.put(id, across.normalize());
			}
		} else if (across.dot(dir) < 0) {
			LivingEntity best = null;
			double bestD = 1.5 * 1.5;
			for (Entity x : near) {
				Float before = most.get(x.getId());
				double dd = x.getBoundingBox().distanceToSqr(t.position());
				if (before != null && ((LivingEntity) x).getHealth() < before && dd < bestD) {
					best = (LivingEntity) x;
					bestD = dd;
				}
			}
			if (best != null) {
				return best;
			}
		}
		for (Entity x : near) {
			most.merge(x.getId(), ((LivingEntity) x).getHealth(), Math::max);
		}
		return null;
	}

	/**
	 * The mob an arrow that vanished in flight went into: the first living thing (not the mannequin) along its last
	 * known path, out to a tick and a half of travel. Null when it went nowhere near one.
	 */
	private static @Nullable Entity silentHit(ClientLevel level, Mannequin m, AbstractArrow a) {
		Vec3 from = a.position(), to = from.add(a.getDeltaMovement().scale(1.5));
		Entity best = null;
		double bestD = Double.MAX_VALUE;
		// What an arrow can hit (Projectile.canHitEntity: alive and pickable): the dragon's parts, not the dragon.
		for (Entity x : level.getEntities(a, new net.minecraft.world.phys.AABB(from, to).inflate(1.0),
				x -> (x instanceof LivingEntity || x instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart) && x != m && x.isAlive() && x.isPickable())) {
			var box = x.getBoundingBox().inflate(0.3);
			var clip = box.contains(from) ? java.util.Optional.of(from) : box.clip(from, to);
			if (clip.isPresent() && clip.get().distanceToSqr(from) < bestD) {
				bestD = clip.get().distanceToSqr(from);
				best = x;
			}
		}
		return best;
	}

	/** In the frame and not behind a block (the arrow sits a little inside the block it stuck in). */
	private static boolean canSee(ClientLevel level, Mannequin m, Entity e) {
		if (!Hands.inView(e)) {
			return false;
		}
		Vec3 eye = m.getEyePosition(), p = e.position();
		var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, p, net.minecraft.world.level.ClipContext.Block.COLLIDER,
			net.minecraft.world.level.ClipContext.Fluid.NONE, m));
		return hit.getLocation().distanceTo(p) < 0.6;
	}

	/** f r u offsets from the mannequin's block and facing now, as Vision.offsets gives them for a look. */
	static String offset(Mannequin m, Vec3 p) {
		double dx = p.x - (Math.floor(m.getX()) + 0.5), dz = p.z - (Math.floor(m.getZ()) + 0.5);
		double sin = Mth.sin(Motor.yaw() * Mth.DEG_TO_RAD), cos = Mth.cos(Motor.yaw() * Mth.DEG_TO_RAD);
		double u = Math.floor(p.y) - BlockPos.containing(m.getX(), m.getY() + 1e-4, m.getZ()).getY();
		return "f" + Vision.num(dx * -sin + dz * cos) + " r" + Vision.num(dx * -cos + dz * -sin) + " u" + Vision.num(u);
	}

	/** One of the mannequin's own arrows or tridents, still being tracked. */
	static boolean ours(Entity e) {
		return FLYING.containsKey(e.getUUID()) || OUR_ARROWS.containsKey(e.getUUID()) || TRIDENTS.containsKey(e.getUUID());
	}

	/** An arrow of ours stuck in a block, ready to pick back up. */
	static boolean isOurStuckArrow(Entity e) {
		return e instanceof AbstractArrow a && OUR_ARROWS.containsKey(a.getUUID()) && ((AbstractArrowAccessor) a).mc2p$isInGround();
	}

	static ItemStack arrowStack(Entity e) {
		return OUR_ARROWS.getOrDefault(e.getUUID(), ItemStack.EMPTY);
	}
}
