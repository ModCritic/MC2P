package mc2p.mixin;

import com.mojang.realmsclient.dto.RealmsServer;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Which Realm a connection belongs to. A Realm's address is handed out at each join (RealmsJoinInformation), so only its
 * id tells one from another, and RealmsConnect drops that id when it turns the Realm into a ServerData.
 */
@Mixin(RealmsServer.class)
public abstract class RealmsServerMixin {
	@Inject(method = "toServerData", at = @At("RETURN"))
	private void mc2p$realmId(String ip, CallbackInfoReturnable<ServerData> cir) {
		mc2p.hub.Hub.onRealm(cir.getReturnValue(), ((RealmsServer) (Object) this).id);
	}
}
