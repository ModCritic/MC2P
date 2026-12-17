package mc2p;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.boss.enderdragon.phases.AbstractDragonSittingPhase;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The End's player-only rules, copied for the mannequin.
 *
 * The dragon only takes damage from a player or an explosion (EnderDragon.hurt, EnderDragon.java:461), so a hit or an
 * arrow from the mannequin does nothing to it. The mod works out what the same hit from a player would deal (the head
 * and neck take it all, the other parts a quarter plus 1; a perched dragon shrugs off arrows) and sends that as
 * `player_explosion` damage, the one kind the dragon accepts from a non-player. The dragon's own death, its XP and the
 * egg then follow as vanilla runs them.
 *
 * Also the dragon egg, which teleports when hit or used (DragonEggBlock.teleport) instead of breaking, and a glass
 * bottle filled from the dragon's breath (BottleItem.use).
 */
final class Dragon {
	private static final RandomSource RAND = RandomSource.create();

	private Dragon() {}

	/** In its death flight: vanilla sets the health back to 1 and the phase to DYING (EnderDragon.handleKillingBlow). */
	static boolean dying(@Nullable Entity e) {
		return e instanceof EnderDragon d && d.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.DYING;
	}

	/** The part of the dragon under the crosshair within reach, nearest first. */
	static @Nullable EnderDragonPart partOnCrosshair(Mannequin m, EnderDragon d) {
		Vec3 eye = m.getEyePosition(), end = eye.add(Hands.look().scale(Hands.ENTITY_REACH));
		EnderDragonPart best = null;
		double bestD = Double.MAX_VALUE;
		for (EnderDragonPart p : d.getSubEntities()) {
			var hit = p.getBoundingBox().clip(eye, end);
			if (hit.isPresent() && hit.get().distanceToSqr(eye) < bestD) {
				bestD = hit.get().distanceToSqr(eye);
				best = p;
			}
		}
		return best;
	}

	/**
	 * A hit on one part of the dragon, as EnderDragon.hurt(part, ...) takes a player's. Returns what happened, for the
	 * [attack] log. `amount` is what the hit deals before the part's share.
	 */
	static String hit(Mannequin m, EnderDragon d, EnderDragonPart part, float amount, boolean arrow) {
		var phase = d.getPhaseManager().getCurrentPhase();
		if (phase.getPhase() == EnderDragonPhase.DYING) {
			return "the dragon is already dying";
		}
		if (arrow && phase instanceof AbstractDragonSittingPhase) {
			// AbstractDragonSittingPhase.onHurt: arrows do nothing while it's perched on the portal. Hovering also
			// counts as sitting (DragonHoverPhase.isSitting) but takes arrows.
			return "the arrow glanced off the perched dragon";
		}
		boolean full = part == d.head || part.name.equals("neck");
		float dealt = full ? amount : amount / 4f + Math.min(amount, 1f);
		if (dealt < 0.01f) {
			return "it didn't feel that";
		}
		// /damage on the dragon goes through its body, which takes a quarter plus 1 of what it gets. So send the amount
		// that comes out of that as `dealt`.
		float sent = dealt >= 1.25f ? 4f * (dealt - 1f) : dealt / 1.25f;
		Avatar.send(String.format(Locale.ROOT, "damage %s %.4f minecraft:player_explosion by %s", d.getUUID(), sent, m.getUUID()));
		Body.noteOurHit(d, dealt, arrow);
		return String.format(Locale.ROOT, "%.1f to its %s", dealt, part.name);
	}

	/**
	 * An arrow of ours that vanished into a part of the dragon: the server's arrow met the dragon, which ignored it
	 * (its owner isn't a player) and used it up. Deal what AbstractArrow.onHitEntity would have: speed times base
	 * damage (2, plus Power's 1 + 0.5 per level above the first), rounded up, plus a crit's random bonus.
	 */
	static String arrowHit(Mannequin m, EnderDragonPart part, AbstractArrow last, int power) {
		double base = 2.0 + (power > 0 ? 1.0 + 0.5 * (power - 1) : 0.0);
		int damage = Mth.ceil(Math.clamp(last.getDeltaMovement().length() * base, 0.0, Integer.MAX_VALUE));
		if (last.isCritArrow()) {
			damage += RAND.nextInt(damage / 2 + 2);
		}
		return hit(m, part.parentMob, part, damage, true);
	}

	/**
	 * DragonEggBlock.teleport: hitting or using the egg sends it to a random spot within 15 across and 7 up or down
	 * that is air with something under it, up to 1000 tries. Only loaded blocks count, since that's all the client knows.
	 */
	static String eggTeleport(ClientLevel level, BlockPos pos) {
		BlockState egg = level.getBlockState(pos);
		if (!egg.is(Blocks.DRAGON_EGG)) {
			return "that isn't the dragon egg";
		}
		for (int i = 0; i < 1000; i++) {
			BlockPos t = pos.offset(RAND.nextInt(16) - RAND.nextInt(16), RAND.nextInt(8) - RAND.nextInt(8), RAND.nextInt(16) - RAND.nextInt(16));
			if (level.isLoaded(t) && level.getBlockState(t).isAir() && !level.getBlockState(t.below()).isAir()
					&& level.getWorldBorder().isWithinBounds(t) && level.isInsideBuildHeight(t)) {
				Avatar.send(String.format(Locale.ROOT, "setblock %d %d %d minecraft:dragon_egg", t.getX(), t.getY(), t.getZ()));
				Avatar.send(String.format(Locale.ROOT, "setblock %d %d %d minecraft:air", pos.getX(), pos.getY(), pos.getZ()));
				// Level event 2015 draws a trail of portal particles from the old spot to the new; no command sends it.
				for (int k = 0; k <= 8; k++) {
					double f = k / 8.0;
					Avatar.send(String.format(Locale.ROOT, "particle minecraft:portal %.2f %.2f %.2f 0.2 0.2 0.2 0.2 6",
						Mth.lerp(f, pos.getX(), t.getX()) + 0.5, Mth.lerp(f, pos.getY(), t.getY()) + 0.5, Mth.lerp(f, pos.getZ(), t.getZ()) + 0.5));
				}
				Hands.markAction(t);
				return String.format(Locale.ROOT, "the dragon egg teleported away (%d %d %d)", t.getX(), t.getY(), t.getZ());
			}
		}
		return "the dragon egg twitched but found nowhere to go";
	}

	/**
	 * BottleItem.use: a glass bottle within 2 blocks of a cloud the dragon left (its breath, or where its fireball
	 * burst) fills with dragon's breath and shrinks the cloud by half a block. The client isn't told a cloud's owner;
	 * the dragon's clouds are the ones drawn with dragon breath particles. Null when no such cloud is near.
	 */
	static @Nullable String bottle(Mannequin m, ClientLevel level, ItemStack held, boolean creative) {
		if (!held.is(Items.GLASS_BOTTLE)) {
			return null;
		}
		for (AreaEffectCloud c : level.getEntitiesOfClass(AreaEffectCloud.class, m.getBoundingBox().inflate(2.0),
				x -> x.isAlive() && x.getParticle().getType() == ParticleTypes.DRAGON_BREATH)) {
			Avatar.send(String.format(Locale.ROOT, "data modify entity %s Radius set value %.3ff", c.getUUID(), c.getRadius() - 0.5f));
			Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.bottle.fill_dragonbreath neutral @a %.2f %.2f %.2f", m.getX(), m.getY(), m.getZ()));
			Hands.markAction(m.blockPosition());
			if (creative) {
				ItemStack breath = new ItemStack(Items.DRAGON_BREATH); // ItemUtils.createFilledResult keeps the bottle in creative
				Inventory.addNew(breath, Inventory.snbt(breath));
			} else {
				Inventory.useUpHeld(new ItemStack(Items.DRAGON_BREATH));
			}
			return "filled a bottle with dragon's breath";
		}
		return null;
	}

	// ---- the dragon's respawn ----

	/** When the mannequin last saw a crystal on each of the four respawn spots around the exit portal. */
	private static long respawnCrystalsSeenMs;

	/**
	 * EndCrystalItem.useOn: on obsidian or bedrock, with the block above empty and nothing in the 1x2x1 space, a crystal
	 * with no base. The item then asks the dragon fight to respawn (EnderDragonFight.tryRespawn), which no command can
	 * do. A player has to place the last crystal (decided 2026-11-30), so with all four set the mod tells Claude.
	 */
	static String placeCrystal(Mannequin m, ClientLevel level, BlockPos p, boolean creative) {
		var s = level.getBlockState(p);
		if (!s.is(net.minecraft.world.level.block.Blocks.OBSIDIAN) && !s.is(net.minecraft.world.level.block.Blocks.BEDROCK)) {
			return "an end crystal only goes on obsidian or bedrock";
		}
		BlockPos above = p.above();
		if (!level.isEmptyBlock(above) || !level.getEntities(null, new net.minecraft.world.phys.AABB(above.getX(), above.getY(), above.getZ(),
				above.getX() + 1.0, above.getY() + 2.0, above.getZ() + 1.0)).isEmpty()) {
			return "there's no room for the end crystal there";
		}
		Avatar.send(String.format(java.util.Locale.ROOT, "summon minecraft:end_crystal %.1f %d %.1f {ShowBottom:0b}", above.getX() + 0.5, above.getY(), above.getZ() + 0.5));
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
		Actions.later(4, () -> {
			if (level.dimension() == net.minecraft.world.level.Level.END && respawnCrystalsSet(level)) {
				Events.add("all four crystals stand on the exit portal, but the dragon only answers a crystal a player places: "
					+ "ask your user to place the last one (or take one down and put it back)", null);
			}
		});
		return "placed an end crystal";
	}

	/** EnderDragonFight.tryRespawn's test: a crystal on each side of the exit portal, 3 out from its middle, 1 up. */
	private static boolean respawnCrystalsSet(ClientLevel level) {
		BlockPos center = exitPortal(level);
		if (center == null) {
			return false;
		}
		for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
			if (level.getEntitiesOfClass(net.minecraft.world.entity.boss.enderdragon.EndCrystal.class, new net.minecraft.world.phys.AABB(center.above().relative(d, 3))).isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/** The exit portal's middle: the bedrock pillar at 0 0 (EndPodiumFeature), its top below the dragon egg's spot. */
	private static @Nullable BlockPos exitPortal(ClientLevel level) {
		for (int y = level.getMaxY(); y > level.getMinY(); y--) {
			BlockPos p = new BlockPos(0, y, 0);
			if (level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.BEDROCK)) {
				// the pillar is 4 tall above the portal's floor: the floor is where the respawn crystals stand next to
				for (int down = 0; down < 6; down++) {
					BlockPos f = p.below(down);
					if (level.getBlockState(f.relative(net.minecraft.core.Direction.NORTH, 3)).is(net.minecraft.world.level.block.Blocks.BEDROCK)
						|| level.getBlockState(f.relative(net.minecraft.core.Direction.NORTH, 3)).is(net.minecraft.world.level.block.Blocks.END_PORTAL)) {
						return f;
					}
				}
				return null;
			}
		}
		return null;
	}

	/** Every second or so while in the End: whether the respawn crystals are up (a respawn under way or about to be). */
	static void tickRespawnWatch(Minecraft mc, Mannequin m) {
		if (mc.level != null && mc.level.dimension() == net.minecraft.world.level.Level.END && mc.level.getGameTime() % 20 == 0 && respawnCrystalsSet(mc.level)) {
			respawnCrystalsSeenMs = System.currentTimeMillis();
		}
	}

	/**
	 * EnderDragonFight.setRespawnStage(END): the new dragon is summoned_entity for every player on the fight's boss bar,
	 * which takes those within 192 blocks of 0 128 0 (validPlayer). A dragon turning up in the End within a minute of the
	 * respawn crystals standing is that dragon (the crystals are used up during the sequence).
	 */
	static void onEntityLoad(net.minecraft.world.entity.Entity e) {
		Mannequin m = Avatar.entity();
		if (e instanceof EnderDragon && m != null && e.level().dimension() == net.minecraft.world.level.Level.END
				&& System.currentTimeMillis() - respawnCrystalsSeenMs < 60_000 && m.position().distanceTo(new net.minecraft.world.phys.Vec3(0, 128, 0)) <= 192) {
			respawnCrystalsSeenMs = 0;
			Advancements.summoned(e);
			Events.add("the ender dragon has risen again", null);
		}
	}
}
