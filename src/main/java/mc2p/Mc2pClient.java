package mc2p;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One agent's start: mc2p.hub.Hub loads this copy of the mod's classes for it, sets Agent, then calls initAgent. The
 * listeners here are this agent's own; the ones that must register once for the whole game are the hub's.
 */
public final class Mc2pClient {
	public static final Logger LOG = LoggerFactory.getLogger(Agent.isDefault() ? "mc2p" : "mc2p/" + Agent.name);
	private static boolean listening;

	private Mc2pClient() {}

	public static mc2p.hub.AgentHooks initAgent() {
		if (Agent.isDefault()) {
			Recorder.init(); // dev only: records the local player's own play for the plan tools
		}
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (!listening && mc.getSoundManager() != null) {
				mc.getSoundManager().addListener(Hearing.INSTANCE);
				listening = true;
			}
			if (Agent.isDefault()) {
				Teleport.tick(mc);
			}
			if (mc.level == null) {
				return;
			}
			Avatar.tickDelayed();
			Feedback.expire();
			Remember.tick(mc);
			Avatar.tickSettings();
			Body.tick(mc);
			Advancements.tick(mc);
			Travel.tick(mc);
			Bed.tick(mc);
			Shield.tick(mc);
			Fishing.tick(mc);
			Wither.tick(mc);
			Effects.tick(mc);
			Raids.tick(mc);
			Dragon.tickRespawnWatch(mc, Avatar.entity());
			EnderEye.tick(mc.level);
			Mobs.tick(mc);
			SoundSim.tick(mc);
			if (Agent.isDefault()) {
				Recorder.tick(mc);
			}
			Focus.tick(mc);
			Uses.tickArrows(mc);
			Actions.tick();
			Motor.tick();
			Watcher.tick(mc);
			var m = Avatar.entity();
			if (m != null) {
				Inventory.tick(m, mc.level);
				Xp.tick(m, mc.level);
				Hunger.tick(m, Actions.creative(), mc.level.getDifficulty());
			}
		});
		// The local player's hits on the mannequin while they're in creative never leave this client. A creative player can't hurt
		// another (Player.hurtServer, Player.java:677), but the mannequin's Invulnerable tag lets a creative attacker
		// through (DamageSource.isCreativePlayer). FAIL cancels the attack without sending it (Fabric's
		// MultiPlayerGameModeMixin.attackEntity); the arm still swings, as in vanilla.
		net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
			level.isClientSide() && entity == Avatar.entity() && player == Minecraft.getInstance().player && Actions.creative()
				? net.minecraft.world.InteractionResult.FAIL : net.minecraft.world.InteractionResult.PASS);
		// Chat with Claude (see Chat): your typed lines, others' chat, and system lines.
		net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents.CHAT.register(Chat::onTyped);
		ClientReceiveMessageEvents.CHAT.register(Chat::onReceivedChat);
		ClientReceiveMessageEvents.GAME.register(Chat::onGameMessage);
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents.ENTITY_LOAD.register((e, level) -> {
			Advancements.onEntityLoad(e);
			Inventory.onItemLoad(e);
		});
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents.ENTITY_UNLOAD.register((e, level) -> {
			if (e instanceof net.minecraft.world.entity.item.ItemEntity || e instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow) {
				Inventory.onUnload(e);
			}
			Uses.onUnload(e);
		});
		Bridge.start();
		LOG.info("(MC)²P agent {} started", Agent.name);
		return new Hooks();
	}

	/** /mc2p spawn, despawn, tp, watch, act, status: the hub registers them once, for the first agent. */
	static void registerCommands(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		dispatcher.register(
			literal("mc2p")
				.then(literal("spawn")
					.executes(c -> say(Avatar.spawn(null)))
					.then(argument("skin", StringArgumentType.word()).executes(c -> say(Avatar.spawn(StringArgumentType.getString(c, "skin"))))))
				.then(literal("despawn").executes(c -> {
					Avatar.despawn();
					return say("despawned");
				}))
				.then(literal("tp").executes(c -> say(Teleport.start())))
				.then(literal("watch").executes(c -> {
					Eyes.watching = !Eyes.watching;
					if (Eyes.watching) {
						mc2p.hub.Hub.claimWatch(Agent.id);
					}
					if (!Eyes.watching && Minecraft.getInstance().player != null) {
						Minecraft.getInstance().setCameraEntity(Minecraft.getInstance().player);
					}
					return say(Eyes.watching ? "watching through " + Agent.displayName() + "'s eyes" : "back to your own view");
				}))
				.then(literal("act").then(argument("chain", StringArgumentType.greedyString()).executes(c -> {
					try {
						Actions.start(StringArgumentType.getString(c, "chain"))
							.thenAccept(r -> Minecraft.getInstance().execute(() -> say(r.ok() ? "done" : "stopped: " + r.error())));
						return 1;
					} catch (IllegalArgumentException e) {
						return say("bad chain: " + e.getMessage());
					}
				})))
				.then(literal("status").executes(c -> say(Bridge.status().toString())))
				.then(literal("config").executes(c -> {
					// After the chat screen closes, which happens once this command has run.
					Minecraft mc = Minecraft.getInstance();
					mc.execute(() -> mc.gui.setScreen(new mc2p.hub.ConfigScreen(null)));
					return 1;
				}))
		);
	}

	static int say(String text) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			mc.player.sendSystemMessage(Component.literal("[MC2P] " + text));
		}
		return 1;
	}
}
