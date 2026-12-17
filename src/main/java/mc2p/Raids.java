package mc2p;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;

/**
 * Raids (the local player starts one with Bad Omen, decided 2026-11-30; the rest copies a player's rules). Raider.die makes
 * the player who killed a raider of a raid one of its heroes; at victory every hero gets Hero of the Village (48000
 * ticks) and players get hero_of_the_village (Raid.java:390-405). The client knows a raid only from its boss bar
 * (sent to players in the raid's area): named event.minecraft.raid while it lasts, event.minecraft.raid.victory.full
 * when won. So a raider the mannequin kills while the bar is up makes it a hero, and the bar turning to victory
 * awards it. The raid's omen level, the hero effect's amplifier + 1 (Raid.java:401), isn't on the bar: it's added up
 * from the local player's own Raid Omen, which this client sees. On its last tick a raid takes in its amplifier + 1,
 * up to 5 (RaidOmenMobEffect.applyEffectTick, Raid.absorbRaidOmen). A raid someone else started counts as level I.
 */
final class Raids {
	private static boolean hero, wasOn;
	private static int ticks;
	/** The raid's omen level as far as this client saw it go in; 0 while unknown. */
	private static int omenLevel;
	/** The local player's Raid Omen as last seen (amplifier, ticks left), and one that just ran out, waiting for its raid. */
	private static int ownAmp = -1, ownLeft, pendingOmen;
	private static long pendingSince;

	private Raids() {}

	/** The raid bar's state: null when there's none, else "on", "victory" or "defeat". */
	private static String bar(Minecraft mc) {
		var events = ((mc2p.mixin.BossHealthOverlayAccessor) mc.gui.hud.getBossOverlay()).mc2p$events();
		for (var e : events.values()) {
			Component name = e.getName();
			if (name.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("event.minecraft.raid")) {
				return tc.getKey().contains("victory") ? "victory" : tc.getKey().contains("defeat") ? "defeat" : "on";
			}
		}
		return null;
	}

	static void tick(Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			return;
		}
		// Every tick: the local player's Raid Omen running out (rather than milked away with time left) is the raid
		// taking it in.
		var omen = mc.player.getEffect(net.minecraft.world.effect.MobEffects.RAID_OMEN);
		if (omen != null) {
			ownAmp = omen.getAmplifier();
			ownLeft = omen.getDuration();
		} else if (ownAmp >= 0) {
			if (ownLeft <= 3) {
				pendingOmen = ownAmp + 1;
				pendingSince = System.currentTimeMillis();
			}
			ownAmp = -1;
		}
		if (++ticks % 10 != 0) {
			return;
		}
		String state = bar(mc);
		if (pendingOmen > 0 && state != null && !"victory".equals(state) && !"defeat".equals(state)) {
			omenLevel = Math.min(5, omenLevel + pendingOmen); // Raid.getMaxRaidOmenLevel
			pendingOmen = 0;
		} else if (pendingOmen > 0 && System.currentTimeMillis() - pendingSince > 10_000) {
			pendingOmen = 0; // no raid came of it (not in a village, raids off, peaceful)
		}
		Mannequin m = Avatar.entity();
		if ("victory".equals(state) && hero && m != null) {
			hero = false;
			Avatar.send(String.format(Locale.ROOT, "effect give %s minecraft:hero_of_the_village 2400 %d true", m.getUUID(), Math.max(1, omenLevel) - 1));
			Events.addUrgent("the village won its raid, and you fought for it: you're a Hero of the Village", null);
			Advancements.raidWin();
		}
		if (state == null || "defeat".equals(state)) {
			hero = false;
			if (state == null) {
				omenLevel = 0;
			}
		}
		wasOn = "on".equals(state);
	}

	/** Body.creditKills: the mannequin dealt the last damage to a mob that died. */
	static void killed(LivingEntity dead) {
		if (wasOn && !hero && dead.typeHolder().is(EntityTypeTags.RAIDERS)) {
			hero = true;
			Events.add("that raider counted: if the village wins this raid, you're one of its heroes", null);
		}
	}
}
