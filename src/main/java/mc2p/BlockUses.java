package mc2p;

import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.HoneycombItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Items used on blocks, each copying what vanilla does for a player and
 * changing the world only through commands. Two passes, in vanilla's order (ServerPlayerGameMode.useItemOn): first the
 * block's own answer to the item (Block.useItemOn: a jukebox takes a disc, an anchor glowstone, a hive gives honey, a
 * sign takes dye), which a player skips while sneaking with something in hand; then, after doors and containers, the
 * item's own use (Item.useOn: the axe, hoe and shovel through the game's block_transformer data, honeycomb, a compass
 * on a lodestone). Brushing is a held use, like eating.
 */
final class BlockUses {
	private static final RandomSource RAND = RandomSource.create();

	private BlockUses() {}

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	private static void sound(SoundEvent s, BlockPos p, float volume, float pitch) {
		Avatar.send(String.format(Locale.ROOT, "playsound %s block @a %.1f %.1f %.1f %.2f %.2f", s.location(), p.getX() + 0.5, p.getY() + 0.5,
			p.getZ() + 0.5, volume, pitch));
	}

	private static void setblock(BlockPos p, BlockState s) {
		Avatar.send("setblock " + xyz(p) + " " + BlockStateParser.serialize(s));
	}

	private static void useOne(boolean creative) {
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
	}

	// ---- the block's own answer (Block.useItemOn) ----

	static @Nullable String blockSide(Mannequin m, ClientLevel level, ItemStack held, BlockHitResult hit, boolean creative) {
		if (held.isEmpty() || Motor.sneak) {
			return null;
		}
		BlockPos p = hit.getBlockPos();
		BlockState s = level.getBlockState(p);
		ItemStack used = held.copyWithCount(1);

		String vault = Vault.use(m, level, held, hit, creative);
		if (vault != null) {
			return vault;
		}

		// JukeboxBlock.useItemOn / JukeboxPlayable.tryInsertIntoJukebox: the jukebox's setItem starts the song.
		if (s.getBlock() instanceof JukeboxBlock && !s.getValue(JukeboxBlock.HAS_RECORD) && held.has(DataComponents.JUKEBOX_PLAYABLE)) {
			Hands.markAction(p);
			Avatar.send("item replace block " + xyz(p) + " container.0 from entity " + m.getUUID() + " weapon.mainhand");
			useOne(creative);
			Advancements.itemUsedOnBlock(p, s.setValue(JukeboxBlock.HAS_RECORD, true), used);
			return "put " + Inventory.name(used) + " in the jukebox";
		}

		// RespawnAnchorBlock.useItemOn: glowstone adds a charge, up to 4.
		if (s.getBlock() instanceof RespawnAnchorBlock && held.is(Items.GLOWSTONE) && s.getValue(RespawnAnchorBlock.CHARGE) < 4) {
			Hands.markAction(p);
			BlockState n = s.setValue(RespawnAnchorBlock.CHARGE, s.getValue(RespawnAnchorBlock.CHARGE) + 1);
			setblock(p, n);
			sound(SoundEvents.RESPAWN_ANCHOR_CHARGE, p, 1f, 1f);
			useOne(creative);
			Advancements.itemUsedOnBlock(p, n, used);
			return "charged the respawn anchor (" + n.getValue(RespawnAnchorBlock.CHARGE) + "/4)";
		}

		// BeehiveBlock.useItemOn: a full hive gives a honey bottle, or honeycomb to shears. Without a campfire's smoke
		// (CampfireBlock.isSmokeyPos, up to 5 below) the bees inside come out angry.
		if (s.getBlock() instanceof BeehiveBlock && s.getValue(BeehiveBlock.HONEY_LEVEL) >= 5 && (held.is(Items.GLASS_BOTTLE) || held.is(Items.SHEARS))) {
			Hands.markAction(p);
			boolean smokey = CampfireBlock.isSmokeyPos(level, p);
			String got;
			if (held.is(Items.SHEARS)) {
				Avatar.send(String.format(Locale.ROOT, "loot spawn %.1f %.1f %.1f loot minecraft:harvest/beehive", p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5));
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:block.beehive.shear block @a %.1f %.1f %.1f", m.getX(), m.getY(), m.getZ()));
				if (!creative) {
					Inventory.damageHeld(1, level);
				}
				got = "sheared honeycomb from the hive";
			} else {
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.bottle.fill block @a %.1f %.1f %.1f", m.getX(), m.getY(), m.getZ()));
				if (creative) {
					Inventory.addNew(new ItemStack(Items.HONEY_BOTTLE), Inventory.snbt(new ItemStack(Items.HONEY_BOTTLE)));
				} else {
					Inventory.useUpHeld(new ItemStack(Items.HONEY_BOTTLE));
				}
				got = "filled a honey bottle";
			}
			setblock(p, s.setValue(BeehiveBlock.HONEY_LEVEL, 0));
			if (!smokey) {
				releaseAngryBees(m, level, p);
				got += "; no smoke under it, so the bees came out angry";
			}
			Advancements.itemUsedOnBlock(p, s, used);
			return got;
		}

		// SignBlock.useItemOn with a SignApplicator, on the side the mannequin faces (SignBlockEntity.getSlotPlayerIsFacing).
		if (level.getBlockEntity(p) instanceof SignBlockEntity sign && s.getBlock() instanceof SignBlock sb && !sign.isWaxed()) {
			Vec3 c = sb.getSignHitboxCenterPosition(s);
			double xd = m.getX() - (p.getX() + c.x), zd = m.getZ() - (p.getZ() + c.z);
			float facing = (float) (Mth.atan2(zd, xd) * 180.0F / (float) Math.PI) - 90.0F;
			boolean front = Mth.degreesDifferenceAbs(sb.getYRotationDegrees(s), facing) <= 90.0F;
			SignText text = sign.getText(front ? net.minecraft.world.level.block.entity.SignTextSlot.FRONT : net.minecraft.world.level.block.entity.SignTextSlot.BACK);
			String side = front ? "front_text" : "back_text";
			String did = null;
			if (held.is(Items.GLOW_INK_SAC) && !text.hasGlowingText()) {
				Avatar.send("data modify block " + xyz(p) + " " + side + ".has_glowing_text set value 1b");
				sound(SoundEvents.GLOW_INK_SAC_USE, p, 1f, 1f);
				did = "made the sign's text glow";
			} else if (held.is(Items.INK_SAC) && text.hasGlowingText()) {
				Avatar.send("data modify block " + xyz(p) + " " + side + ".has_glowing_text set value 0b");
				sound(SoundEvents.INK_SAC_USE, p, 1f, 1f);
				did = "took the glow off the sign's text";
			} else if (held.getItem() instanceof DyeItem && held.get(DataComponents.DYE) instanceof net.minecraft.world.item.DyeColor dye && text.getColor() != dye) {
				Avatar.send("data modify block " + xyz(p) + " " + side + ".color set value \"" + dye.getName() + "\"");
				sound(SoundEvents.DYE_USE, p, 1f, 1f);
				did = "dyed the sign's text " + dye.getName();
			} else if (held.is(Items.HONEYCOMB)) {
				Avatar.send("data modify block " + xyz(p) + " is_waxed set value 1b");
				sound(SoundEvents.HONEYCOMB_WAX_ON.value(), p, 1f, 1f);
				did = "waxed the sign";
			}
			if (did != null) {
				Hands.markAction(p);
				useOne(creative);
				Advancements.itemUsedOnBlock(p, s, used);
				return did;
			}
		}
		return null;
	}

	/** BeehiveBlock.releaseBeesAndResetHoneyLevel with angerNearbyBees: the bees inside come out after whoever took it. */
	private static void releaseAngryBees(Mannequin m, ClientLevel level, BlockPos p) {
		Feedback.expect("commands.data.block.query", 3000).thenAccept(reply -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
			try {
				Object[] args = ((TranslatableContents) first(reply).getContents()).getArgs();
				var t = TagParser.parseCompoundFully("{v:" + ((Component) args[args.length - 1]).getString() + "}").get("v");
				int n = t instanceof net.minecraft.nbt.ListTag l ? l.size() : 0;
				Avatar.send("data modify block " + xyz(p) + " bees set value []");
				int[] u = net.minecraft.core.UUIDUtil.uuidToIntArray(m.getUUID());
				long until = level.getGameTime() + 400 + RAND.nextInt(400); // NeutralMob anger, 20-39 s
				for (int i = 0; i < n; i++) {
					Avatar.send(String.format(Locale.ROOT, "summon bee %.2f %.2f %.2f {angry_at:[I;%d,%d,%d,%d],anger_end_time:%dL}", p.getX() + 0.5,
						p.getY() + 1.1, p.getZ() + 0.5, u[0], u[1], u[2], u[3], until));
				}
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p: couldn't read the bees in a hive", e);
			}
		}));
		Avatar.send("data get block " + xyz(p) + " bees");
	}

	// ---- the item's own use (Item.useOn) ----

	static @Nullable String itemSide(Mannequin m, ClientLevel level, ItemStack held, BlockHitResult hit, boolean creative) {
		if (held.isEmpty()) {
			return null;
		}
		BlockPos p = hit.getBlockPos();
		BlockState s = level.getBlockState(p);
		ItemStack used = held.copyWithCount(1);

		if (held.is(net.minecraft.world.item.Items.END_CRYSTAL)) {
			return Dragon.placeCrystal(m, level, p, creative);
		}

		Holder<BlockTransformer> bt = held.get(DataComponents.BLOCK_TRANSFORMER);
		if (bt != null && level.getBlockEntity(p) == null) {
			for (BlockTransformer.BlockTransformData td : bt.value().transforms()) {
				if (td.disallowedFaces().contains(hit.getDirection())) {
					continue;
				}
				BlockState n = td.blockStateProvider().value().getOptionalState(level, RAND, p);
				if (n == null) {
					continue;
				}
				if (td.updateFromNeighbors()) {
					n = Block.updateFromNeighbourShapes(n, level, p);
				}
				Hands.markAction(p);
				Advancements.itemUsedOnBlock(p, s, used);
				td.loot().ifPresent(lt -> {
					BlockPos out = p.relative(hit.getDirection());
					Avatar.send(String.format(Locale.ROOT, "loot spawn %.1f %.1f %.1f loot %s", out.getX() + 0.5, out.getY() + 0.2, out.getZ() + 0.5, lt.identifier()));
				});
				if (!creative) {
					if (held.isStackable()) {
						if (td.consumeOnUse()) {
							Inventory.adjust(Inventory.selected(), -1);
						}
					} else {
						Inventory.damageHeld(td.itemDamagePerUse(), level);
					}
				}
				setblock(p, n);
				td.sound().ifPresent(h -> sound(h.value(), p, 1f, 1f)); // 26.4: optional
				Advancements.itemUsedOnBlock(p, n, used);
				return "turned " + Vision.blockId(s) + " into " + Vision.stateString(n);
			}
		}

		// HoneycombItem.useOn: copper and the like to their waxed form.
		if (held.is(Items.HONEYCOMB)) {
			Optional<BlockState> waxed = HoneycombItem.getWaxed(s);
			if (waxed.isPresent() && level.getBlockEntity(p) == null) {
				Hands.markAction(p);
				Advancements.itemUsedOnBlock(p, s, used);
				setblock(p, waxed.get());
				if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
					BlockPos o = s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER ? p.above() : p.below();
					HoneycombItem.getWaxed(level.getBlockState(o)).ifPresent(w -> setblock(o, w));
				}
				sound(SoundEvents.HONEYCOMB_WAX_ON.value(), p, 1f, 1f);
				useOne(creative);
				Advancements.itemUsedOnBlock(p, waxed.get(), used);
				return "waxed " + Vision.blockId(s);
			}
		}

		// CompassItem.useOn: a compass on a lodestone points at it from then on.
		if (held.is(Items.COMPASS) && s.is(Blocks.LODESTONE)) {
			Hands.markAction(p);
			ItemStack c = held.copyWithCount(1);
			c.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(GlobalPos.of(level.dimension(), p.immutable())), true));
			if (held.getCount() == 1 && !creative) {
				Inventory.replaceHeld(c);
			} else {
				if (!creative) {
					Inventory.adjust(Inventory.selected(), -1);
				}
				Inventory.addNew(c, Inventory.snbt(c));
			}
			sound(SoundEvents.LODESTONE_COMPASS_LOCK, p, 1f, 1f);
			Advancements.itemUsedOnBlock(p, s, used);
			return "the compass now points at this lodestone";
		}
		return null;
	}

	// ---- brushing (BrushItem.onUseTick, BrushableBlockEntity.brush) ----

	/**
	 * Suspicious sand or gravel: a stroke every 10 ticks, done at the 10th (BrushableBlockEntity), the dusted look
	 * stepping up on the way. Then the find drops out of the face being brushed, the block turns to plain sand or gravel,
	 * and the brush takes 1 wear. Letting go early starts it over (vanilla keeps progress a while; this doesn't).
	 */
	static Uses.@Nullable Start brush(Mannequin m, ClientLevel level, ItemStack held, BlockHitResult hit, boolean creative) {
		if (!held.is(Items.BRUSH)) {
			return null;
		}
		BlockPos p = hit.getBlockPos().immutable();
		BlockState s = level.getBlockState(p);
		if (!(s.getBlock() instanceof BrushableBlock bb)) {
			return null;
		}
		Direction face = hit.getDirection();
		String[] loot = new String[2]; // [0] the loot table, [1] an item already rolled
		Feedback.expect("commands.data.block.query", 3000).thenAccept(reply -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
			try {
				Object[] args = ((TranslatableContents) first(reply).getContents()).getArgs();
				CompoundTag tag = TagParser.parseCompoundFully(((Component) args[args.length - 1]).getString());
				loot[0] = tag.getString("LootTable").orElse(null);
				loot[1] = tag.getCompound("item").map(CompoundTag::toString).orElse(null);
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p: couldn't read a suspicious block", e);
			}
		}));
		Avatar.send("data get block " + xyz(p));
		boolean[] active = {true};
		for (int stroke = 1; stroke < 10; stroke++) {
			int at = stroke;
			Actions.later(stroke * 10, () -> {
				if (!active[0]) {
					return;
				}
				sound(bb.getBrushSound(), p, 1f, 1f);
				int dusted = at < 3 ? 1 : at < 6 ? 2 : 3; // BrushableBlockEntity.updateBlockState
				BlockState now = level.getBlockState(p);
				if (now.is(s.getBlock()) && now.getValue(BlockStateProperties.DUSTED) != dusted) {
					setblock(p, now.setValue(BlockStateProperties.DUSTED, dusted));
				}
			});
		}
		Hands.markAction(p);
		return new Uses.Start(null, new Uses.Hold() {
			public int fullTicks() {
				return 100;
			}

			public float speed() {
				return 0.2f;
			}

			public boolean canSprint() {
				return false;
			}

			public String complete() {
				active[0] = false;
				if (!level.getBlockState(p).is(s.getBlock())) {
					return "the block is gone";
				}
				BlockPos out = p.relative(face);
				String where = String.format(Locale.ROOT, "%.2f %.2f %.2f", out.getX() + 0.5, out.getY() + 0.2, out.getZ() + 0.5);
				if (loot[1] != null) {
					Avatar.send("summon item " + where + " {Item:" + loot[1] + "}");
				} else if (loot[0] != null) {
					Avatar.send("loot spawn " + where + " loot " + loot[0]);
					Advancements.containerLoot(loot[0]);
				}
				setblock(p, bb.getTurnsInto().defaultBlockState());
				sound(bb.getBrushCompletedSound(), p, 1f, 1f);
				if (!creative) {
					Inventory.damageHeld(1, level);
				}
				return "brushed the " + Vision.blockId(s) + " clean" + (loot[0] == null && loot[1] == null ? " (it held nothing)" : "; something fell out");
			}

			public String release(int ticksHeld) {
				active[0] = false;
				BlockState now = level.getBlockState(p);
				if (now.is(s.getBlock())) {
					setblock(p, now.setValue(BlockStateProperties.DUSTED, 0));
				}
				return String.format(Locale.ROOT, "stopped brushing after %.1fs (10 strokes take 5 s)", ticksHeld / 20.0);
			}
		});
	}

	static Component first(Component c) {
		if (c.getContents() instanceof TranslatableContents) {
			return c;
		}
		for (Component s : c.getSiblings()) {
			Component f = first(s);
			if (f.getContents() instanceof TranslatableContents) {
				return f;
			}
		}
		return c;
	}
}
