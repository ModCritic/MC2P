package mc2p.hub;

import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * What the hub asks of one agent: its copy of the mod's classes answers through this (mc2p.Hooks). Everything that
 * crosses here is a JDK, Minecraft, Fabric or hub type, since each agent's own classes are its own.
 */
public interface AgentHooks {
	String name();

	int id();

	/** Its mannequin as the client knows it, or null. */
	@Nullable Entity entity();

	void onDamageEvent(LivingEntity e, DamageSource source);

	void onEntityEvent(LivingEntity e, byte id);

	void onTake(int itemId, int collectorId);

	void onExplosion(Vec3 center, Holder<SoundEvent> sound);

	/** A look is waiting to be rendered. */
	boolean wantsCapture();

	/** Each frame: watch mode's camera, then a capture frame if it's this agent's turn. */
	void beforeFrame(Minecraft mc, boolean mayCapture);

	boolean capturing();

	boolean noWeather();

	boolean zoomed();

	void setWatching(boolean on);

	void nausea(PlayerRenderState state, float partialTicks);

	void lightmap(LightmapRenderState state, float partialTicks);

	float waterFogBrighten(float other);

	void waterFogDistance(FogData fog, Camera camera);

	/** The hub-wide place in line of what this agent would give a reply with this key to (Feedback), or Long.MAX_VALUE. */
	long replySeq(String key, Component message);

	/** A reply to one of its own commands, for whatever is waiting on it (Feedback). True if taken. */
	boolean offerFeedback(String key, Component message);

	/** The reply to a command the local player typed: chat this agent sees, without waking it. */
	void replyRoutine(String text);

	/** A test command's reply: shown in chat, not news for this agent. */
	void dontReport(String text);

	void registerCommands(CommandDispatcher<FabricClientCommandSource> dispatcher);

	void stop();

	/** A request the first agent's bridge already checked, for this agent (one port reaches every agent). */
	void serve(com.sun.net.httpserver.HttpExchange ex) throws java.io.IOException;

	/** Its bridge's port, for /agents. */
	int port();

	/** When its bridge last had a request (a helper's claim is free once that's old and it has no mannequin). */
	long lastRequestMs();

	/** A helper handed out again: a fresh start (it may spawn, since it hasn't died in this claim). */
	void newClaim();

	/** A helper ended by the local player: its mannequin despawns and it's told to stop. */
	void endAsHelper(String why);

	/** An urgent event for this agent (the lead hears about its helpers this way). */
	void notifyUrgent(String text);
}
