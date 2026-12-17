package mc2p.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
	/** Who picked up which item: lets a mannequin pickup tell "we got it" from "someone beat us to it". */
	@Inject(
		method = "handleTakeItemEntity",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V", shift = At.Shift.AFTER)
	)
	private void mc2p$recordCollector(ClientboundTakeItemEntityPacket packet, CallbackInfo ci) {
		mc2p.hub.Hub.onTake(packet.itemId(), packet.playerId());
	}

	/** Entity events this listener handles itself, never passing them to the entity: 35, a totem of undying going off. */
	@Inject(
		method = "handleEntityEvent",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V", shift = At.Shift.AFTER)
	)
	private void mc2p$entityEvent(net.minecraft.network.protocol.game.ClientboundEntityEventPacket packet, CallbackInfo ci) {
		var level = net.minecraft.client.Minecraft.getInstance().level;
		if (level != null && packet.getEventId() == 35 && packet.getEntity(level) instanceof net.minecraft.world.entity.LivingEntity e) {
			mc2p.hub.Hub.onEntityEvent(e, packet.getEventId());
		}
	}

	/** An explosion near the mannequin: a wind charge's launch (Uses.onExplosion). */
	@Inject(method = "handleExplosion", at = @At("TAIL"))
	private void mc2p$explosion(net.minecraft.network.protocol.game.ClientboundExplodePacket packet, CallbackInfo ci) {
		packet.explosionSound().ifPresent(sound -> mc2p.hub.Hub.onExplosion(packet.center(), sound)); // 26.4: optional
	}
}
