package mc2p;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.decoration.Mannequin;

/**
 * What the mannequin's own effects do to what it sees. The server sends a mob's effects to nobody (only a rider gets
 * its vehicle's: LivingEntity.java:1081-1087), and the parts of the picture that effects change read two places:
 * - fog (Blindness, Darkness) and the fog's Night Vision brightening read the camera entity (FogRenderer), so the
 *   client's copy of the mannequin is given the effects the server says it has (sync, from Travel's reads);
 * - the lightmap (Darkness's dimming, Night Vision, Conduit Power's water vision) and Nausea's warp read the local
 *   player, so while the camera is the mannequin they're taken from the mannequin instead (lightmap here, nausea in
 *   GameRendererMixin), and the local player's own effects stay out of its captures;
 * - under water the fog clears with the local player's water vision and at once for any other camera, so the
 *   mannequin's own (Stats.waterVision) goes in its place (FogRendererMixin, WaterFogEnvironmentMixin).
 */
public final class Sight {
	/** LocalPlayer.spinningEffectTime, for the mannequin. */
	private static float spinTime, spinSpeed;

	private Sight() {}

	/**
	 * Gives the client's mannequin the effects last read from the server, and takes away the ones it no longer has.
	 * A running effect is only replaced when its level changed or its time is off by more than 3 s: the client counts it
	 * down too (MobEffectInstance.tickClient), and replacing it keeps the fog's fade-in (copyBlendState) anyway.
	 */
	static void sync(Mannequin m, Map<String, Integer> ticks, Map<String, Integer> amps) {
		for (var en : ticks.entrySet()) {
			var holder = BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(en.getKey()));
			if (holder.isEmpty()) {
				continue;
			}
			int t = en.getValue(), amp = amps.getOrDefault(en.getKey(), 0);
			MobEffectInstance have = m.getEffect(holder.get());
			if (have == null || have.getAmplifier() != amp || Math.abs(have.getDuration() - t) > 60) {
				m.forceAddEffect(new MobEffectInstance(holder.get(), t, amp), null);
			}
		}
		for (Holder<MobEffect> h : java.util.List.copyOf(m.getActiveEffectsMap().keySet())) {
			if (!ticks.containsKey(h.unwrapKey().map(k -> k.identifier().toString()).orElse(""))) {
				m.removeEffect(h);
			}
		}
	}

	/** Every tick: LocalPlayer.tickSpinningEffect with the mannequin's Nausea (it never stands in a portal's swirl here). */
	static void tick(Mannequin m) {
		float nausea = m.getEffectBlendFactor(MobEffects.NAUSEA, 1.0f);
		spinSpeed = nausea > 0 ? 7.0f : 0f;
		spinTime += spinSpeed;
	}

	/** GameRendererMixin, after it empties the player's render state for the mannequin's view. */
	public static void nausea(net.minecraft.client.renderer.state.level.PlayerRenderState state, float partialTicks) {
		Mannequin m = Avatar.entity();
		if (m == null) {
			return;
		}
		state.nauseaEffectIntensity = m.getEffectBlendFactor(MobEffects.NAUSEA, partialTicks);
		state.spinningEffectAngle = spinTime + partialTicks * spinSpeed;
	}

	/**
	 * LightmapRenderStateExtractor.extract's effect parts, with the mannequin as the one whose eyes it is: Darkness dims
	 * by its fade times the option and pulses (calculateDarknessScale), Night Vision brightens
	 * (GameRenderer.nightVisionScale), and failing that Conduit Power brightens by the water vision.
	 */
	public static void lightmap(LightmapRenderState state, float partialTicks) {
		Minecraft mc = Minecraft.getInstance();
		Mannequin m = Avatar.entity();
		if (m == null || mc.getCameraEntity() != m) {
			return;
		}
		float gamma = mc.options.gamma().get().floatValue();
		float scale = mc.options.darknessEffectScale().get().floatValue();
		float dark = m.getEffectBlendFactor(MobEffects.DARKNESS, partialTicks) * scale;
		state.brightness = Math.max(0.0f, gamma - dark);
		state.darknessEffectScale = Math.max(0.0f, Mth.cos((m.tickCount - partialTicks) * (float) Math.PI * 0.025f) * 0.45f * dark) * scale;
		float water = Stats.waterVision(m);
		if (m.hasEffect(MobEffects.NIGHT_VISION)) {
			state.nightVisionEffectIntensity = GameRenderer.nightVisionScale(m, partialTicks);
		} else if (water > 0.0f && m.hasEffect(MobEffects.CONDUIT_POWER)) {
			state.nightVisionEffectIntensity = water;
		} else {
			state.nightVisionEffectIntensity = 0.0f;
		}
	}

	/** FogRendererMixin: under water, the fog's brightening by the mannequin's own water vision while it's the camera. */
	public static float waterFogBrighten(float other) {
		Mannequin m = Avatar.entity();
		return m != null && Minecraft.getInstance().getCameraEntity() == m ? Stats.waterVision(m) : other;
	}

	/** WaterFogEnvironmentMixin: the fog's distance shortened by water vision, as WaterFogEnvironment does for a player. */
	public static void waterFogDistance(net.minecraft.client.renderer.fog.FogData fog, net.minecraft.client.Camera camera) {
		Mannequin m = Avatar.entity();
		if (m != null && camera.entity() == m) {
			fog.environmentalEnd = fog.environmentalEnd * Math.max(0.25f, Stats.waterVision(m));
			fog.skyEnd = fog.environmentalEnd;
			fog.cloudEnd = fog.environmentalEnd;
		}
	}

	/** Eyes, around a capture: the lightmap is worked out once a tick, so it's redone for the capture's camera and after. */
	static void lightmapNeedsUpdate(GameRenderer gr) {
		((mc2p.hub.LightmapNeedsUpdate) ((mc2p.mixin.GameRendererAccessor) gr).mc2p$lightmapExtractor()).mc2p$needsUpdate();
	}

	/** Draws the lightmap texture from the capture's extract (GameRenderer.render does it before renderLevel). */
	static void drawLightmap(GameRenderer gr) {
		((mc2p.mixin.GameRendererAccessor) gr).mc2p$lightmap().render(gr.gameRenderState().lightmapRenderState);
	}
}
