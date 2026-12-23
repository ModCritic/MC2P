package mc2p;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DeathMessageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * What happens to the mannequin's body that it would feel: taking damage, and leaving or coming
 * back into your client's range (the mannequin only exists here while your client has it loaded).
 */
public final class Body {
	private static float lastHealth = -1;
	/** Until then a health drop is a creative player's hit being healed back (onDamageEvent), not damage to report. */
	private static long creativeHealUntil;
	/** Off only in a test (/dev/attack "heal": false), to show the hit landing without the heal-back. */
	static boolean healCreativeHits = true;
	private static @Nullable DamageSource lastSource;
	private static long lastSourceMs;
	private static boolean loaded, everLoaded, dead;
	private static @Nullable Vec3 lastPos;
	private static @Nullable String lastDim;
	private static @Nullable JsonObject lastKnown;
	private static long lastKnownMs;
	/** Hits each player other than the local player has landed on this mannequin since it spawned. */
	private static final Map<UUID, Integer> HITS_BY = new HashMap<>();
	private static @Nullable UUID hitsFor;
	private static int lastHitCount;
	/** The last entity that hurt it, for "doomed to fall by" when a fall finishes the job. */
	private static @Nullable Entity lastAttacker;
	private static long lastAttackerMs;
	private static double airPeakY = Double.NaN, lastFall;
	private static long lastFallMs;
	/**
	 * Entities whose last damage came from this mannequin (its swings, its arrows): entity id to when, and
	 * whether an arrow did it. If one dies soon after, the kill is Claude's.
	 */
	private static final Map<Integer, OurHit> HIT_BY_US = new HashMap<>();

	/**
	 * The mannequin's last hit on an entity. dealt is what a swing sent (0 for an arrow, whose damage the server
	 * works out); lastAlive is the last health seen above 0 since, which creditKills checks against dealt.
	 */
	private static final class OurHit {
		long ms = System.currentTimeMillis();
		boolean arrow;
		float dealt, lastAlive = Float.NaN;
		/** The server's damage event for this swing came (a hit inside the target's hurt cooldown sends none). */
		boolean confirmed;
		@org.jspecify.annotations.Nullable DamageSource source;
		/** The arrow that hit it last, for killed_by_arrow (one arrow's kills count together). */
		java.util.@org.jspecify.annotations.Nullable UUID arrowId;

		OurHit(boolean arrow, float dealt) {
			this.arrow = arrow;
			this.dealt = dealt;
		}
	}
	/** Every kill credited to the mannequin this game ("creeper 1 (arrow)"), for /dev/kills. */
	static final java.util.List<String> KILLS = new java.util.ArrayList<>();
	/** The last death message announced for the mannequin, for /dev/kills. */
	static volatile String lastDeath = "";
	static volatile long lastDeathMs;
	/** Entity ids of those kills, so the [attack] log can say whether a death it saw was the mannequin's. */
	private static final java.util.Set<Integer> CREDITED = new java.util.HashSet<>();

	private Body() {}

	/** LivingEntityMixin: the server's damage event for any entity: the mannequin's own, and whether it hit the others. */
	public static void onDamageEvent(LivingEntity e, DamageSource source) {
		SoundSim.onDamageEvent(e, source); // the hurt or death sound, for mobs too far from the local player to be heard
		if (e != Avatar.entity()) {
			// The killing blow sends its damage event before the death (LivingEntity.hurtServer, lines 1242 and 1262),
			// so the last damage event before a death names the killer. A creeper that blows itself up is
			// discarded without dying (Creeper.explodeCreeper), so it never counts.
			if (source.getDirectEntity() != null && Uses.ours(source)) {
				Uses.arrowHit(source.getDirectEntity(), e); // does nothing unless it's one of our arrows
			}
			// Mobs' zero-damage "notice me" poke is also dealt "by" the mannequin; it isn't a hit.
			boolean poke = source.typeHolder().unwrapKey().map(k -> k.identifier().getPath().equals(Mobs.damageType)).orElse(false);
			if (poke) {
				return;
			}
			if (Uses.ours(source)) {
				boolean arrow = source.getDirectEntity() instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow;
				OurHit had = HIT_BY_US.get(e.getId());
				if (arrow || had == null) {
					had = new OurHit(arrow, 0f);
					HIT_BY_US.put(e.getId(), had);
				} else {
					had.ms = System.currentTimeMillis(); // the server confirmed the swing Hands noted
					had.confirmed = true;
				}
				had.source = source;
				if (arrow) {
					had.arrowId = source.getDirectEntity().getUUID();
				}
				if (source.getDirectEntity() instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident) {
					Advancements.tridentHit(e);
				}
				Advancements.hurt(e, source, arrow ? Float.NaN : had.dealt);
			} else if (source.getEntity() != null) {
				HIT_BY_US.remove(e.getId()); // another mob or player hit it last
			} // a fall or fire within 5 s of our hit still counts, like vanilla's 100-tick kill credit
			return;
		}
		Entity by = source.getEntity();
		if (healCreativeHits && Actions.creative() && by instanceof Player p && p.isCreative()) {
			// A creative player's hit (another player's, or an arrow the local player shot) gets through the Invulnerable tag
			// (DamageSource.isCreativePlayer), though a creative player can't hurt another (Player.java:677). The health
			// goes back to what it was and Claude hears nothing. The knockback still happens, and a hit worth more than
			// the health left kills it before the fix lands. lastHealth is from the last tick, so it's before this hit
			// whichever of the damage event and the health update came first.
			float before = Math.max(lastHealth, e.getHealth());
			Avatar.send(String.format(Locale.ROOT, "data modify entity %s Health set value %.2ff", e.getUUID(), before));
			creativeHealUntil = System.currentTimeMillis() + 1000;
			return;
		}
		lastSource = source;
		lastSourceMs = System.currentTimeMillis();
		lastHitCount = 0;
		if (by != null && by != e) {
			lastAttacker = by;
			lastAttackerMs = lastSourceMs;
		}
		if (by instanceof Player p && p != Minecraft.getInstance().player && Avatar.uuid() != null) {
			if (!Avatar.uuid().equals(hitsFor)) {
				HITS_BY.clear(); // a new mannequin starts with no grudges
				hitsFor = Avatar.uuid();
			}
			lastHitCount = HITS_BY.merge(p.getUUID(), 1, Integer::sum);
		}
		if (by != null && foe(by)) {
			Focus.perceived(by.distanceTo(e)); // hit by it: a fight, seen or not
		}
	}

	static void tick(Minecraft mc) {
		creditKills(mc);
		Mannequin m = Avatar.entity();
		if (Avatar.uuid() == null) {
			loaded = everLoaded = dead = false;
			lastHealth = -1;
			return;
		}
		if (m == null) {
			if (loaded && dead) {
				loaded = false; // the death event already said so
			} else if (loaded) {
				loaded = false;
				if (lastPos != null && lastDim != null) {
					Remember.at(lastDim, lastPos); // to the block: /mc2p tp looks for it there
				}
				String far = lastPos != null && mc.player != null
					? String.format(Locale.ROOT, " (your user is %.0f blocks away)", mc.player.position().distanceTo(lastPos)) : "";
				Events.addUrgent("you're out of your user's range" + far + "; nothing you send runs until they come back", null);
			}
			return;
		}
		boolean sim = simulated(mc, m);
		if (sim != wasSimulated) {
			wasSimulated = sim;
			if (!sim) {
				Events.addUrgent(unsimulated(), null);
			} else {
				Events.add("you're back within the server's simulation distance of your user: things move and fall again", null);
			}
		}
		// The highest point of the current fall, for the death message ("fell from a high place" past 5 blocks).
		// Measured before the death check: a fatal fall ends on the same tick it lands.
		double y = m.getY();
		if (m.onGround() || m.isInWater() || Motor.flying()) { // a flying player's fall distance resets every tick (Player.tick)
			if (!Double.isNaN(airPeakY) && airPeakY - y > 0.5) {
				lastFall = airPeakY - y;
				lastFallMs = System.currentTimeMillis();
			}
			airPeakY = Double.NaN;
		} else {
			airPeakY = Double.isNaN(airPeakY) ? y : Math.max(airPeakY, y);
		}
		boolean wasDead = dead;
		dead = m.isDeadOrDying();
		if (dead && !wasDead && loaded) {
			announceDeath(m);
			if (Agent.isHelper()) {
				Avatar.helperDied = true; // helpers don't respawn
				Events.addUrgent("you died: subagents don't respawn. Stop, and give " + Agent.leadName() + " a short report of what you finished.", null);
			}
		}
		if (!loaded) {
			if (everLoaded) {
				Events.addUrgent("back in your user's range", null);
			}
			loaded = everLoaded = true;
			lastHealth = m.getHealth();
		}
		lastPos = m.position();
		lastDim = m.level().dimension().identifier().toString();
		float h = m.getHealth();
		if (h < lastHealth - 0.01f && System.currentTimeMillis() < creativeHealUntil) {
			return; // keep the health from before a creative player's hit until the heal-back lands
		}
		if (lastHealth >= 0 && h < lastHealth - 0.01f && !m.isDeadOrDying()) {
			Events.addUrgent(String.format(Locale.ROOT, "took %.1f damage%s; health %.1f/20", lastHealth - h, cause(), h), null);
		}
		lastHealth = h;
	}

	/**
	 * Hands: a swing that will land. A hit inside the target's half-second damage cooldown still hurts it but sends
	 * no damage event (LivingEntity.hurtServer: tookFullDamage false), and Mobs' zero-damage poke starts that
	 * cooldown, so a swing right after a poke would otherwise never count as ours.
	 */
	static void noteOurHit(Entity target, float dealt) {
		noteOurHit(target, dealt, false);
	}

	/**
	 * The damage of this mannequin's last swing on it, if that swing is what started its hurt cooldown (within the last
	 * 10 ticks); null when unknown: no swing of ours, an arrow (the server works out its damage), or an older one.
	 */
	static @Nullable Float lastOurHit(Entity target) {
		OurHit h = HIT_BY_US.get(target.getId());
		return h == null || h.arrow || System.currentTimeMillis() - h.ms > 600 ? null : h.dealt;
	}

	/** Also for an arrow whose damage the mod sends itself (Dragon.arrowHit): the server's event won't name an arrow. */
	static void noteOurHit(Entity target, float dealt, boolean arrow) {
		if (target instanceof LivingEntity l && (l.isDeadOrDying() || Dragon.dying(l))) {
			return; // already dying here: whatever killed it, this swing didn't
		}
		OurHit hit = new OurHit(arrow, dealt);
		HIT_BY_US.put(target.getId(), hit);
		if (!arrow && target instanceof LivingEntity l && Avatar.entity() != null) {
			silentSwing(l, hit, l.getHealth());
		}
	}

	/**
	 * A swing that lands inside the target's hurt cooldown (Mobs' poke starts one every 5 s on a mob that hasn't noticed
	 * the mannequin) still deals what's over the last hurt, but the server sends no damage event (LivingEntity.hurtServer,
	 * tookFullDamage false), so player_hurt_entity never fired for it, where vanilla fires it for any hit that gets
	 * through. Without this, Over-Overkill missed about 1 smash in 10 (2026-12-03). If the event hasn't come 5 ticks later and the
	 * target's health went down, the trigger fires here with the swing's damage, from a source like the server's
	 * (mace_smash for a smash, else mob_attack, by the mannequin).
	 */
	private static void silentSwing(LivingEntity target, OurHit hit, float healthBefore) {
		Mannequin m = Avatar.entity();
		boolean smash = Inventory.held().getItem() instanceof net.minecraft.world.item.MaceItem && fallDistance() > 1.5;
		Actions.later(5, () -> {
			if (hit.confirmed || HIT_BY_US.get(target.getId()) != hit || !(target.getHealth() < healthBefore) || m == null) {
				return;
			}
			var types = target.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE);
			var type = types.getOrThrow(smash ? net.minecraft.world.damagesource.DamageTypes.MACE_SMASH : net.minecraft.world.damagesource.DamageTypes.MOB_ATTACK);
			if (Boolean.getBoolean("mc2p.dev")) {
				Mc2pClient.LOG.info("mc2p: a swing at {} landed inside its hurt cooldown; player_hurt_entity fired here", who(target));
			}
			Advancements.hurt(target, new DamageSource(type, m), hit.dealt);
		});
	}

	/**
	 * LivingEntityMixin: an entity event. 35 on the mannequin is its totem of undying going off
	 * (LivingEntity.checkTotemDeathProtection, main hand first). The server used up the copy in its hand; the stored one
	 * goes too, or the next equipment refresh would hand it back.
	 */
	public static void onEntityEvent(LivingEntity e, byte id) {
		if (id != 35 || e != Avatar.entity()) {
			return;
		}
		int slot = Inventory.get(Inventory.selected()).has(net.minecraft.core.component.DataComponents.DEATH_PROTECTION) ? Inventory.selected()
			: Inventory.get(Inventory.OFFHAND).has(net.minecraft.core.component.DataComponents.DEATH_PROTECTION) ? Inventory.OFFHAND : -1;
		if (slot < 0) {
			return;
		}
		net.minecraft.world.item.ItemStack totem = Inventory.get(slot).copyWithCount(1);
		Inventory.adjust(slot, -1);
		Events.addUrgent("your " + Inventory.name(totem) + " saved you from dying (health 1, regeneration and absorption)", null);
		Advancements.usedTotem(totem);
	}

	/** Uses: one of our arrows went into this mob without a damage event (inside its damage cooldown). */
	static void noteArrowHit(Entity target, java.util.UUID arrowId) {
		if (target instanceof LivingEntity l && !l.isDeadOrDying()) {
			OurHit h = new OurHit(true, 0f);
			h.arrowId = arrowId;
			HIT_BY_US.put(target.getId(), h);
		}
	}

	/** A mob or player the mannequin hit last that is now dying is its kill; one that vanished alive (an exploded creeper) isn't. */
	private static void creditKills(Minecraft mc) {
		if (HIT_BY_US.isEmpty() || mc.level == null) {
			return;
		}
		long now = System.currentTimeMillis();
		HIT_BY_US.entrySet().removeIf(en -> {
			Entity e = mc.level.getEntity(en.getKey());
			if (!(e instanceof LivingEntity le)) {
				return true;
			}
			OurHit h = en.getValue();
			// The dragon never shows health 0 here: it goes back to 1 for its death flight (Dragon.dying).
			if (!le.isDeadOrDying() && !Dragon.dying(le)) {
				h.lastAlive = le.getHealth();
			} else {
				// A hit inside the target's damage cooldown sends no damage event, so another mob's killing blow can
				// land unseen right after our swing (tested 2026-11-30: a zombie at 8 after two of our 6s, then 34 from another
				// zombie). Our swing can only have killed it if it had no more health left than the swing dealt.
				boolean ours = h.arrow || h.dealt <= 0 || Float.isNaN(h.lastAlive) || h.lastAlive <= h.dealt + 0.01f;
				if (!ours) {
					return true;
				}
				boolean arrow = h.arrow;
				KILLS.add(who(e) + (arrow ? " (arrow)" : ""));
				CREDITED.add(e.getId());
				// Each kill rule on its own: one that trips over data it doesn't expect is logged, and the rest still run.
				// Without this, a loot table PlayerLoot misread crashed the game (2026-12-02).
				for (Runnable rule : new Runnable[] {
					() -> Advancements.killed(le, h.source),
					() -> {
						if (h.arrowId != null) {
							Uses.arrowKilled(h.arrowId, le);
						}
					},
					() -> Xp.onKill(le), () -> PlayerLoot.onKill(le), () -> Effects.killed(le), () -> Raids.killed(le)}) {
					try {
						rule.run();
					} catch (RuntimeException ex) {
						Mc2pClient.LOG.error("mc2p: a kill rule failed for " + who(e), ex);
					}
				}
				if (arrow) {
					Events.add("your arrow killed " + who(e), null); // a sword kill is already in the [attack] log
				}
				return true;
			}
			return now - h.ms > 5000;
		});
	}

	/** creditKills runs before Actions in each client tick, so a death Actions sees has already been judged. */
	static boolean creditedKill(Entity e) {
		return CREDITED.contains(e.getId());
	}

	/** How far it has fallen since the top of this fall (Entity.fallDistance), 0 on the ground. */
	static double fallDistance() {
		Mannequin m = Avatar.entity();
		return m == null || m.onGround() || Double.isNaN(airPeakY) ? 0 : Math.max(0, airPeakY - m.getY());
	}

	/** Moving down through the air, what Player.canCriticalAttack's fallDistance > 0 means. */
	static boolean falling() {
		Mannequin m = Avatar.entity();
		return m != null && !m.onGround() && !Double.isNaN(airPeakY) && m.getY() < airPeakY - 1e-3;
	}

	static boolean isDead() {
		return dead;
	}

	/** A player other than the local player who has hit this mannequin since it spawned. */
	static boolean isAttacker(Entity e) {
		return e instanceof Player && e != Minecraft.getInstance().player && Avatar.uuid() != null && Avatar.uuid().equals(hitsFor)
			&& HITS_BY.containsKey(e.getUUID());
	}

	/** Something to fight: a hostile mob, or a player who started it. */
	static boolean foe(Entity e) {
		return Mobs.hostile(e) || isAttacker(e) && e.isAlive() && !e.isSpectator();
	}

	/**
	 * Says the death message a player would get, through /tellraw so every player sees it. The client
	 * keeps no combat log, so this follows CombatTracker.getDeathMessage from the last damage source:
	 * falls past 5 blocks "fell from a high place" (or "was doomed to fall by" whoever hit it last),
	 * shorter ones "hit the ground too hard", and everything else uses the source's own message.
	 */
	/** CombatTracker's "[Intentional Game Design]" link (:22-24, :100), for a death message's key ("death.attack.<id>"). */
	static Component intentionalGameDesign(String key) {
		return net.minecraft.network.chat.ComponentUtils.wrapInSquareBrackets(Component.translatable(key + ".link"))
			.withStyle(net.minecraft.network.chat.Style.EMPTY
				.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(net.minecraft.util.CommonLinks.INTENTIONAL_GAME_DESIGN_BUG))
				.withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(Component.literal("MCPE-28723"))));
	}

	/** A component as SNBT, for commands (tellraw, CustomName), with the client's registries. */
	static @Nullable String snbt(net.minecraft.client.multiplayer.ClientLevel level, Component c) {
		return ComponentSerialization.CODEC.encodeStart(level.registryAccess().createSerializationContext(NbtOps.INSTANCE), c).result()
			.map(Object::toString).orElse(null);
	}

	private static void announceDeath(Mannequin m) {
		long now = System.currentTimeMillis();
		DamageSource s = lastSource != null && now - lastSourceMs < 10_000 ? lastSource : null;
		Component name = m.getDisplayName();
		Component msg;
		if (s == null) {
			msg = Component.translatable("death.attack.generic", name);
		} else if (s.type().deathMessageType() == DeathMessageType.FALL_VARIANTS
				&& (!Double.isNaN(airPeakY) ? airPeakY - m.getY() : now - lastFallMs < 3000 ? lastFall : 0) > 5) {
			Entity helper = lastAttacker != null && now - lastAttackerMs < 10_000 && lastAttacker != s.getEntity() ? lastAttacker : null;
			msg = helper != null ? Component.translatable("death.fell.assist", name, helper.getDisplayName())
				: Component.translatable("death.fell.accident.generic", name);
		} else if (s.type().deathMessageType() == DeathMessageType.INTENTIONAL_GAME_DESIGN) {
			// CombatTracker.getDeathMessage (:98-101): "[Intentional Game Design]", linked to the bug report.
			String key = "death.attack." + s.getMsgId();
			msg = Component.translatable(key + ".message", name, intentionalGameDesign(key));
		} else {
			msg = s.getLocalizedDeathMessage(m);
		}
		Advancements.killedBy(s);
		lastDeath = msg.getString();
		lastDeathMs = System.currentTimeMillis();
		var level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		var tag = ComponentSerialization.CODEC.encodeStart(level.registryAccess().createSerializationContext(NbtOps.INSTANCE), msg).result();
		if (tag.isPresent()) {
			Chat.dontReport(msg.getString()); // Claude gets its own death event; the chat line isn't news to it
			Avatar.send("tellraw @a " + tag.get());
		}
	}

	/** "; last hit (mob_attack, zombie 2) from behind-left", or nothing if no hit in the last 2 s. */
	static String lastHit() {
		String c = cause();
		return c.isEmpty() ? "" : "; last hit" + c;
	}

	private static String cause() {
		DamageSource s = lastSource;
		if (s == null || System.currentTimeMillis() - lastSourceMs > 2000) {
			return "";
		}
		String type = s.typeHolder().unwrapKey().map(k -> k.identifier().getPath()).orElse("damage");
		Entity by = s.getEntity(), direct = s.getDirectEntity();
		String who = by != null ? name(by) + (direct != null && direct != by ? "'s " + name(direct) : "") : direct != null ? name(direct) : "";
		String count = lastHitCount > 0 ? ", " + ordinal(lastHitCount) + " hit from this player" : "";
		// Where the hit came from, as the hurt camera tilt shows a player; falls, drowning and the like have no source position.
		Vec3 from = s.getSourcePosition();
		Mannequin m = Avatar.entity();
		String dir = from != null && m != null && from.distanceTo(m.getEyePosition()) > 0.3 ? " from " + Hearing.direction(from, m.getEyePosition(), Motor.yaw()) : "";
		return " (" + type + (who.isEmpty() ? "" : ", " + who) + count + ")" + dir;
	}

	private static String ordinal(int n) {
		return n + (n % 100 >= 11 && n % 100 <= 13 ? "th" : switch (n % 10) { case 1 -> "st"; case 2 -> "nd"; case 3 -> "rd"; default -> "th"; });
	}

	/** "your user", "player Steve", or the entity type ("zombie"). */
	static String who(Entity e) {
		return name(e);
	}

	private static String name(Entity e) {
		if (e == Minecraft.getInstance().player) {
			return "your user";
		}
		if (e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart part) {
			return name(part.parentMob);
		}
		return e instanceof Player p ? "player " + p.getName().getString().replaceAll("[^A-Za-z0-9_]", "")
			: e instanceof net.minecraft.world.entity.Mob ? Mobs.label(e) : BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
	}

	/** Where a body that was just summoned should be, until it's seen there; null after a rebind. */
	private static Spawn.@Nullable Place spawnedAt;

	/** Another body: nothing known about the last one holds. "Dead" used to stay on until the new one loaded (2026-12-18). */
	static void newBody(Spawn.@Nullable Place place) {
		dead = loaded = everLoaded = false;
		lastHealth = -1;
		lastPos = null;
		lastKnown = null;
		spawnedAt = place;
	}

	/** Bridge.status: remember the last full report, and hand it back, marked stale, while out of range. */
	static void remember(JsonObject mannequin) {
		lastKnown = mannequin.deepCopy();
		lastKnownMs = System.currentTimeMillis();
	}

	static @Nullable JsonObject lastKnown() {
		if (lastKnown == null) {
			return null;
		}
		JsonObject o = lastKnown.deepCopy();
		o.addProperty("secondsAgo", (System.currentTimeMillis() - lastKnownMs) / 1000);
		return o;
	}

	/** The plain words for "not loaded", used wherever an action can't run. */
	private static boolean wasSimulated = true;

	/** The server's simulation distance in chunks, as this client heard it (ClientboundSetSimulationDistancePacket), or -1. */
	static int simulationDistance(Minecraft mc) {
		try {
			var f = net.minecraft.client.multiplayer.ClientLevel.class.getDeclaredField("serverSimulationDistance");
			f.setAccessible(true);
			return f.getInt(mc.level);
		} catch (ReflectiveOperationException | RuntimeException e) {
			return -1;
		}
	}

	/**
	 * Whether the server simulates the mannequin's chunk: ClientLevel.shouldTickDeath, the server's own rule (entities tick
	 * within simulationDistance chunks of a player's chunk, a square: DistanceManager.getPlayerTicketLevel, ChunkTracker).
	 * Past it the chunk still loads and takes block changes, but nothing there ticks: drops aren't picked up and the
	 * mannequin doesn't move or fall. On a Realm that started about 112 blocks out (seen 2026-12-12).
	 */
	static boolean simulated(Minecraft mc, Mannequin m) {
		return mc.level == null || mc.player == null || mc.level.shouldTickDeath(m);
	}

	/** Why nothing should run where the mannequin stands, or null. Game thread. */
	static @Nullable String unsimulated() {
		Minecraft mc = Minecraft.getInstance();
		Mannequin m = Avatar.entity();
		if (m == null || simulated(mc, m)) {
			return null;
		}
		return String.format(Locale.ROOT, "you're %d chunks from your user, past the server's simulation distance (%d): nothing moves, falls or picks "
			+ "up items where you are, so nothing ran; ask your user to come closer (or look around: mc2p_look still works)",
			m.chunkPosition().getChessboardDistance(mc.player.chunkPosition()), simulationDistance(mc));
	}

	static String outOfRange() {
		if (dead) {
			return "the mannequin is dead; mc2p_spawn makes a new one (its items were dropped where it died)";
		}
		Minecraft mc = Minecraft.getInstance();
		if (spawnedAt != null && !everLoaded && mc.player != null) {
			return String.format(Locale.ROOT, "your new body is alive %s, at about %.0f %.0f %.0f, but not loaded: that's %.0f blocks from your user. "
				+ "It loads when they come near, or they can teleport it to them by typing /mc2p tp; nothing ran", spawnedAt.where(), spawnedAt.at().x, spawnedAt.at().y, spawnedAt.at().z,
				spawnedAt.at().distanceTo(mc.player.position()));
		}
		double away = lastPos != null && mc.player != null ? mc.player.position().distanceTo(lastPos) : 0;
		if (away > (simulationDistance(mc) + 2) * 16) {
			// Nothing runs a body that far off, so it can't have died there.
			return String.format(Locale.ROOT, "your user is %.0f blocks away, too far for the game to run your body: it's standing where you left it, out of your user's range. "
				+ "They can come back, or teleport it to them by typing /mc2p tp; nothing ran", away);
		}
		String far = away > 0 ? String.format(Locale.ROOT, " (your user is %.0f blocks away)", away) : "";
		return "the mannequin is out of your user's range or dead" + far + "; they can teleport it to them by typing /mc2p tp; nothing ran";
	}
}
