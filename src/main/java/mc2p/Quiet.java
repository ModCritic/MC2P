package mc2p;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.level.block.entity.CalibratedSculkSensorBlockEntity;
import net.minecraft.world.level.block.entity.SculkSensorBlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * A sneaking step a listener would have heard (Motor.quietStep moves the mannequin by /tp, so the server hears
 * nothing). VibrationSystem.Listener.handleGameEvent asks isValidVibration first, before the listener's own
 * conditions or anything in the way, and that's where a careful step is turned away and awards avoid_vibration
 * (VibrationSystem.java:416) for a sculk sensor (8 blocks, a calibrated one 16) or a warden (16), measured from the
 * block's middle or the warden to the step (EuclideanGameEventListenerRegistry). Only a listener already carrying a
 * vibration doesn't ask, which the client can't see: it counts every one in range.
 */
final class Quiet {
	private Quiet() {}

	static void step(Mannequin m, Vec3 at) {
		var level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		boolean heard = false;
		for (var be : Effects.blockEntitiesNear(level, m.blockPosition(), 1)) {
			if (be instanceof SculkSensorBlockEntity) {
				double r = be instanceof CalibratedSculkSensorBlockEntity ? 16 : 8;
				heard |= Vec3.atCenterOf(be.getBlockPos()).distanceToSqr(at) <= r * r;
			}
		}
		for (Entity e : level.getEntities(m, m.getBoundingBox().inflate(16), x -> x instanceof Warden)) {
			heard |= e.position().distanceToSqr(at) <= 16 * 16;
		}
		if (heard) {
			Advancements.avoidVibration();
		}
	}
}
