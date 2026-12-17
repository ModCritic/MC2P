package mc2p;

import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.Vec3;

/**
 * The attributes a player would have, for the parts of a player the mod plays itself: Motor's walking, sneaking,
 * jumping and swimming, Hands' mining and swings.
 *
 * The server can't hold them for the mannequin. A mannequin has only the living attributes
 * (DefaultAttributes.java:140, LivingEntity.createLivingAttributes), so sneaking_speed, mining_efficiency,
 * submerged_mining_speed, block_break_speed, attack_damage, attack_speed and sweeping_damage_ratio don't exist on it,
 * and its movement_speed starts at 0.7 where a player's starts at 0.1 (Player.createAttributes). So each value is worked
 * out here as the server would for a player, with vanilla's own pieces:
 * - the player's base value (DefaultAttributes for EntityTypes.PLAYER),
 * - the modifiers of what the mannequin holds and wears (ItemStack.forEachModifier: the item's own, plus its
 *   enchantments' attribute effects, the call LivingEntity.collectEquipmentChanges makes),
 * - its effects' modifiers as last read from the server (MobEffect.createModifiers),
 * - Soul Speed's while it applies (a location_changed effect; the rule is mirrored in {@link #onBlockChange}),
 * all summed by an AttributeInstance, so the operations combine exactly as vanilla's do.
 */
final class Stats {
	private static final AttributeSupplier PLAYER = DefaultAttributes.getSupplier(EntityTypes.PLAYER);
	private static final EquipmentSlot[] WORN = {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD};

	/** Soul Speed's location_changed effect is on (soul_speed.json); it stays on while airborne until a block change says no. */
	private static boolean soulSpeed;
	private static BlockPos lastBlock;
	/** LocalPlayer.waterVisionTime, for the mannequin's own eyes (the lightmap's conduit water vision). */
	private static int waterVisionTime;

	private Stats() {}

	/** What a player holding and wearing the mannequin's items, with its effects, would have for this attribute. */
	static double value(Holder<Attribute> attr) {
		AttributeInstance inst = new AttributeInstance(attr, i -> {});
		inst.setBaseValue(PLAYER.hasAttribute(attr) ? PLAYER.getBaseValue(attr) : attr.value().getDefaultValue());
		forEachModifier((a, mod) -> {
			if (a.equals(attr)) {
				inst.removeModifier(mod.id()); // the same id twice: the later one stands, as in collectEquipmentChanges
				inst.addTransientModifier(mod);
			}
		});
		return inst.getValue();
	}

	private static void forEachModifier(BiConsumer<Holder<Attribute>, AttributeModifier> out) {
		equipped(EquipmentSlot.MAINHAND, Inventory.held(), out);
		equipped(EquipmentSlot.OFFHAND, Inventory.get(Inventory.OFFHAND), out);
		for (int i = 0; i < 4; i++) {
			equipped(WORN[i], Inventory.get(36 + i), out);
		}
		for (String id : Travel.effectIds()) {
			BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(id)).ifPresent(e -> e.value().createModifiers(Travel.effectAmp(id), out));
		}
		if (soulSpeed) {
			int lvl = soulSpeedLevel();
			if (lvl > 0) {
				// soul_speed.json: movement_speed +0.0405 + 0.0105 a level past the first, and movement_efficiency +1
				// (the soul sand's slowdown gone), both add_value. The server applies the second to the mannequin too.
				Identifier id = Identifier.withDefaultNamespace("enchantment.soul_speed");
				out.accept(Attributes.MOVEMENT_SPEED, new AttributeModifier(id, 0.0405 + 0.0105 * (lvl - 1), AttributeModifier.Operation.ADD_VALUE));
				out.accept(Attributes.MOVEMENT_EFFICIENCY, new AttributeModifier(id, 1.0, AttributeModifier.Operation.ADD_VALUE));
			}
		}
	}

	/** LivingEntity.collectEquipmentChanges: an empty or broken item adds nothing. */
	private static void equipped(EquipmentSlot slot, ItemStack s, BiConsumer<Holder<Attribute>, AttributeModifier> out) {
		if (!s.isEmpty() && !s.isBroken()) {
			s.forEachModifier(slot, out);
		}
	}

	private static int soulSpeedLevel() {
		var level = net.minecraft.client.Minecraft.getInstance().level;
		return level == null ? 0 : Hands.enchantLevel(level, Enchantments.SOUL_SPEED, Inventory.get(36));
	}

	/** An effect's amplifier plus one, or 0 without it (the "level" vanilla's formulas use). */
	static int effectLevel(String id) {
		return Travel.hasEffect(id) ? Travel.effectAmp(id) + 1 : 0;
	}

	/**
	 * Every tick. Soul Speed: vanilla runs location_changed effects when the block position changes
	 * (LivingEntity.baseTick, onChangedBlock). soul_speed.json turns it on for an entity not riding and not gliding
	 * that stands on #soul_speed_blocks (the block movement goes by, 0.5 below the feet), keeps it on while in the air,
	 * and turns it off at the next block change that fails both. Its boots wear 1 point at a 4% a level chance on each
	 * block change on soul blocks (the second effect in the file), which the server rolls on its own copy of the boots;
	 * the mannequin's real boots are the inventory's, so it's rolled here.
	 */
	static void tick(Mannequin m) {
		Vec3 p = Motor.serverPos(m);
		BlockPos here = BlockPos.containing(p);
		boolean eyeInWater = m.isEyeInFluid(net.minecraft.tags.FluidTags.WATER);
		waterVisionTime = Math.clamp(waterVisionTime + (eyeInWater ? 1 : -10), 0, 600);
		if (here.equals(lastBlock)) {
			return;
		}
		lastBlock = here;
		int lvl = soulSpeedLevel();
		if (lvl <= 0) {
			soulSpeed = false;
			return;
		}
		boolean onSoul = m.level().getBlockState(BlockPos.containing(p.x, p.y - 0.500001, p.z)).is(BlockTags.SOUL_SPEED_BLOCKS);
		boolean onGround = m.onGround();
		boolean allowed = !m.isPassenger() && !m.isFallFlying();
		soulSpeed = allowed && (onSoul || soulSpeed && !onGround);
		if (allowed && onGround && onSoul && !Actions.creative() && m.getRandom().nextFloat() < 0.04f * lvl) {
			Inventory.damageWorn(36, 1, (net.minecraft.client.multiplayer.ClientLevel) m.level());
		}
	}

	/** LocalPlayer.getWaterVision, from the mannequin's own time with its eyes under water. */
	static float waterVision(Mannequin m) {
		if (!m.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) {
			return 0f;
		}
		if (waterVisionTime >= 600) {
			return 1f;
		}
		float a = Math.clamp(waterVisionTime / 100f, 0f, 1f);
		float b = waterVisionTime < 100 ? 0f : Math.clamp((waterVisionTime - 100f) / 500f, 0f, 1f);
		return a * 0.6f + b * 0.39999998f;
	}
}
