package mc2p;

import com.mojang.brigadier.CommandDispatcher;
import mc2p.hub.AgentHooks;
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

/** This agent's side of mc2p.hub.AgentHooks: the hub's calls, passed to this copy's own classes. */
final class Hooks implements AgentHooks {
	@Override
	public String name() {
		return Agent.name;
	}

	@Override
	public int id() {
		return Agent.id;
	}

	@Override
	public @Nullable Entity entity() {
		return Avatar.entity();
	}

	@Override
	public void onDamageEvent(LivingEntity e, DamageSource source) {
		Body.onDamageEvent(e, source);
	}

	@Override
	public void onEntityEvent(LivingEntity e, byte id) {
		Body.onEntityEvent(e, id);
	}

	@Override
	public void onTake(int itemId, int collectorId) {
		InventoryHooks.onTake(itemId, collectorId);
	}

	@Override
	public void onExplosion(Vec3 center, Holder<SoundEvent> sound) {
		Uses.onExplosion(center, sound);
	}

	@Override
	public boolean wantsCapture() {
		return Eyes.wantsCapture();
	}

	@Override
	public void beforeFrame(Minecraft mc, boolean mayCapture) {
		Eyes.beforeFrame(mc, mayCapture);
	}

	@Override
	public boolean capturing() {
		return Eyes.capturing();
	}

	@Override
	public boolean noWeather() {
		return Eyes.noWeather();
	}

	@Override
	public boolean zoomed() {
		return Uses.zoomed();
	}

	@Override
	public void setWatching(boolean on) {
		Eyes.watching = on;
	}

	@Override
	public void nausea(PlayerRenderState state, float partialTicks) {
		Sight.nausea(state, partialTicks);
	}

	@Override
	public void lightmap(LightmapRenderState state, float partialTicks) {
		Sight.lightmap(state, partialTicks);
	}

	@Override
	public float waterFogBrighten(float other) {
		return Sight.waterFogBrighten(other);
	}

	@Override
	public void waterFogDistance(FogData fog, Camera camera) {
		Sight.waterFogDistance(fog, camera);
	}

	@Override
	public long replySeq(String key, Component message) {
		return Feedback.firstWaiting(key, message);
	}

	@Override
	public boolean offerFeedback(String key, Component message) {
		return Feedback.offer(key, message);
	}

	@Override
	public void replyRoutine(String text) {
		Chat.routine(text);
	}

	@Override
	public void dontReport(String text) {
		Chat.dontReport(text);
	}

	@Override
	public void registerCommands(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		Mc2pClient.registerCommands(dispatcher);
	}

	@Override
	public void stop() {
		Bridge.stop();
	}

	@Override
	public void serve(com.sun.net.httpserver.HttpExchange ex) throws java.io.IOException {
		Bridge.serve(ex, true);
	}

	@Override
	public int port() {
		return Bridge.port();
	}

	@Override
	public long lastRequestMs() {
		return Bridge.lastRequestMs;
	}

	@Override
	public void newClaim() {
		Avatar.helperDied = false;
	}

	@Override
	public void endAsHelper(String why) {
		Avatar.despawn();
		Events.addUrgent("you're done as a subagent: " + why + ". Stop, and give " + Agent.leadName() + " a short report of what you finished.", null);
	}

	@Override
	public void notifyUrgent(String text) {
		Events.addUrgent(text, null);
	}
}
