package mc2p.hub;

import net.fabricmc.api.ClientModInitializer;

/** Fabric's entry point: the hub, then the first agent ("claude"). */
public final class Entry implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		Hub.init();
	}
}
