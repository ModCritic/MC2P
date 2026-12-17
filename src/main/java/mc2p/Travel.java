package mc2p;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndGatewayBlock;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Where the mannequin is, across dimensions. A portal takes it at once
 * (non-players wait 0 ticks), but the client only has its own player's dimension, so it vanishes from view. When it
 * vanishes standing in a portal, the mod asks the server where it went (`execute at <it> if dimension ...`), fires the
 * dimension triggers, and tells Claude it can't see or act until the local player follows (since 2026-11-30). Also: blocks it steps
 * into (enter_block: the End gateway), how high a levitation
 * carried it, and its effects (read from the server; clients aren't told another entity's effects).
 */
final class Travel {
	private static @Nullable ResourceKey<Level> dim;
	private static @Nullable Vec3 lastPos, netherEntry;
	private static boolean asking, backFromNether;
	private static @Nullable Block portal;
	private static int asks;
	private static final Set<BlockPos> INSIDE = new HashSet<>();
	private static @Nullable Vec3 levStart;
	private static int levTicks, ticks;
	static final Set<String> EFFECTS = new HashSet<>();

	private Travel() {}

	static void tick(Minecraft mc) {
		ClientLevel level = mc.level;
		if (level == null || mc.player == null) {
			return;
		}
		ticks++;
		Mannequin m = Avatar.entity();
		if (m != null) {
			ResourceKey<Level> here = level.dimension();
			if (dim != null && !dim.equals(here)) {
				changed(dim, here); // seen again in another dimension: the local player followed, or it came into theirs
			}
			dim = here;
			if (backFromNether && here == Level.OVERWORLD && netherEntry != null) {
				Vec3 entry = netherEntry, exit = m.position();
				backFromNether = false;
				netherEntry = null;
				Advancements.netherTravel(entry, exit);
			}
			// Back in view in the same dimension, far from where it vanished beside an end gateway: it went through,
			// whether or not the question below got asked first. A player who follows (the tests' dev follower does) can
			// bring it back into view within the second between questions, and without this check the trip went
			// uncounted (Remote Getaway, 2026-12-02).
			if (portal instanceof EndGatewayBlock && lastPos != null && lastPos.distanceTo(m.position()) > 16 && !gatewayCounted) {
				portal = null;
				gatewayTrip(mc);
			}
			gatewayCounted = false;
			lastPos = m.position();
			Block nowIn = touching(level, m);
			if (portal != null && nowIn == null || changedNow) {
				// A player's portal wait is 10 ticks (Player.getDimensionChangingDelay), anything else's 300, and standing in a
				// portal restarts it. Copied: on stepping out of a portal, or arriving, the wait is cut to a player's. Without
				// it, the mannequin stood in a second portal for minutes (seen 2026-12-02).
				Avatar.send("data merge entity " + m.getUUID() + " {PortalCooldown:10}");
				changedNow = false;
			}
			portal = nowIn;
			asks = 0;
			enterBlocks(level, m);
			levitation(m);
			// Every 10 ticks: movement, mining and the captures go by these (Stats, Sight), and an effect from
			// something else (a witch's potion, the local player's command) should change them about as soon as a player's.
			if (ticks % 10 == 0 || effectsChanged) {
				effectsChanged = false;
				readEffects(m);
			}
			return;
		}
		// Gone from view while standing in a portal: ask the server where it is now, one dimension a second. The portal
		// keeps the chunk it lands in loaded for 15 s (300 ticks, PLACE_PORTAL_TICKET); after that it can't be found.
		if (portal != null && dim != null && Avatar.uuid() != null && !asking && ticks % 20 == 0 && asks < 12) {
			List<ResourceKey<Level>> order = new ArrayList<>();
			if (portal instanceof EndGatewayBlock) {
				order.add(dim); // an end gateway sends it somewhere else in the same dimension
			}
			for (ResourceKey<Level> d : List.of(Level.OVERWORLD, Level.NETHER, Level.END)) {
				if (!d.equals(dim)) {
					order.add(d);
				}
			}
			ResourceKey<Level> to = order.get(asks++ % order.size());
			asking = true;
			Feedback.expectAlways(Set.of("commands.execute.conditional.pass", "commands.execute.conditional.fail", "argument.entity.notfound.entity"), 5000).whenComplete((r, err) -> mc.execute(() -> {
				asking = false;
				if (r == null || portal == null || !(BlockUses.first(r).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.execute.conditional.pass"))) {
					return;
				}
				Block through = portal;
				portal = null;
				if (to.equals(dim)) {
					gatewayTrip(mc);
					return;
				}
				ResourceKey<Level> from = dim;
				changed(from, to);
				dim = to;
				Events.addUrgent("you went through the " + (through instanceof EndPortalBlock ? "end portal" : "portal") + " into " + name(to)
					+ ". Your user's player is in " + name(mc.level.dimension())
					+ ", and the game only shows them their own dimension, so you can't see or act until they come through after you.", null);
			}));
			Avatar.send("execute at " + Avatar.uuid() + " if dimension " + to.identifier());
		}
	}

	/**
	 * Through an end gateway: still in the End, but out of the local player's range. It went into the gateway block, which
	 * the client may not have seen (the trip happens the tick after it steps in), so enter_block fires here too.
	 */
	/** Set when the server answered first, so the mannequin's reappearing far away isn't counted again. */
	private static boolean gatewayCounted;

	private static void gatewayTrip(Minecraft mc) {
		gatewayCounted = true;
		Advancements.enteredBlock(Blocks.END_GATEWAY.defaultBlockState());
		Feedback.expectAlways(Set.of("commands.data.entity.query", "argument.entity.notfound.entity", "arguments.nbtpath.nothing_found"), 5000).whenComplete((r, err) -> mc.execute(() -> {
			String where = "";
			if (r != null && BlockUses.first(r).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.entity.query")) {
				var mt = java.util.regex.Pattern.compile("-?\\d+(?:\\.\\d+)?").matcher(((Component) tc.getArgs()[tc.getArgs().length - 1]).getString());
				double[] xyz = new double[3];
				int i = 0;
				while (i < 3 && mt.find()) {
					xyz[i++] = Double.parseDouble(mt.group());
				}
				if (i == 3) {
					where = String.format(Locale.ROOT, " to about %.0f %.0f %.0f", xyz[0], xyz[1], xyz[2]);
				}
			}
			Events.addUrgent("you went through the end gateway" + where + ", too far from your user for the game to show you, so you can't see or act until they come", null);
		}));
		Avatar.send("data get entity " + Avatar.uuid() + " Pos");
	}

	private static String name(ResourceKey<Level> d) {
		return d == Level.NETHER ? "the Nether" : d == Level.END ? "the End" : "the Overworld";
	}

	private static boolean changedNow;

	private static void changed(ResourceKey<Level> from, ResourceKey<Level> to) {
		changedNow = true;
		if (from == Level.OVERWORLD && to == Level.NETHER && lastPos != null) {
			netherEntry = lastPos; // ServerPlayer.triggerDimensionChangeTriggers: where it left the Overworld
		}
		if (from == Level.NETHER && to == Level.OVERWORLD) {
			backFromNether = true;
		}
		Advancements.changedDimension(from, to);
	}

	/** The portal block it's touching or about to step into, if any. */
	private static @Nullable Block touching(ClientLevel level, Mannequin m) {
		AABB box = m.getBoundingBox().inflate(0.3);
		for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			var b = level.getBlockState(p).getBlock();
			if (b instanceof NetherPortalBlock || b instanceof EndPortalBlock || b instanceof EndGatewayBlock) {
				return b;
			}
		}
		return null;
	}

	/** Entity.checkInsideBlocks: each block the body newly overlaps (enter_block, e.g. Remote Getaway's end gateway). */
	private static void enterBlocks(ClientLevel level, Mannequin m) {
		AABB box = m.getBoundingBox().deflate(1e-5);
		Set<BlockPos> now = new HashSet<>();
		for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			BlockState s = level.getBlockState(p);
			if (!s.isAir()) {
				now.add(p.immutable());
				if (!INSIDE.contains(p)) {
					Advancements.enteredBlock(s);
				}
			}
		}
		INSIDE.clear();
		INSIDE.addAll(now);
	}

	/** ServerPlayer's levitation tracking: from where the effect began, how far it has carried the body. */
	private static void levitation(Mannequin m) {
		if (!EFFECTS.contains("minecraft:levitation")) {
			levStart = null;
			levTicks = 0;
			return;
		}
		if (levStart == null) {
			levStart = m.position();
		}
		levTicks++;
		Advancements.levitated(levStart, m.position(), levTicks);
	}

	/** Set when the mod sends an /effect command for the mannequin (Avatar.send): read its effects on the next tick, not up to 10 ticks later. */
	static boolean effectsChanged;

	/** The server's list of the mannequin's effects (`data get entity ... active_effects`), for effects_changed and levitation. */
	private static void readEffects(Mannequin m) {
		Feedback.expectAlways(Set.of("commands.data.entity.query", "arguments.nbtpath.nothing_found", "argument.entity.notfound.entity"), 5000).thenAccept(r -> Minecraft.getInstance().execute(() -> {
			Set<String> got = new HashSet<>();
			EFFECT_TICKS.clear();
			EFFECT_AMP.clear();
			if (BlockUses.first(r).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.entity.query")) {
				// Each effect's own compound, at the top level only: a weaker effect of the same kind sits inside it as
				// hidden_effect {...} with a duration of its own and no id (MobEffectInstance.Details).
				String text = ((Component) tc.getArgs()[tc.getArgs().length - 1]).getString();
				int depth = 0, duration = 0, amplifier = 0;
				for (int i = 0; i < text.length(); i++) {
					char ch = text.charAt(i);
					if (ch == '{') {
						depth++;
					} else if (ch == '}') {
						depth--;
					} else if (depth == 1 && text.startsWith("amplifier: ", i)) {
						var am = java.util.regex.Pattern.compile("-?\\d+").matcher(text).region(i + 11, text.length());
						amplifier = am.lookingAt() ? Integer.parseInt(am.group()) : 0;
					} else if (depth == 1 && text.startsWith("duration: ", i)) {
						var dm = java.util.regex.Pattern.compile("-?\\d+").matcher(text).region(i + 10, text.length());
						duration = dm.lookingAt() ? Integer.parseInt(dm.group()) : 0;
					} else if (depth == 1 && text.startsWith("id: \"", i)) {
						int end = text.indexOf('"', i + 5);
						if (end > 0) {
							got.add(text.substring(i + 5, end));
							EFFECT_TICKS.put(text.substring(i + 5, end), duration);
							EFFECT_AMP.put(text.substring(i + 5, end), amplifier);
							amplifier = 0; // keys come in order (amplifier, duration, ..., id): a compound without one is level I
						}
					}
				}
			}
			if (!got.equals(EFFECTS)) {
				EFFECTS.clear();
				EFFECTS.addAll(got);
				Advancements.effectsChanged(got);
			}
			if (Avatar.entity() != null) {
				Sight.sync(Avatar.entity(), EFFECT_TICKS, EFFECT_AMP);
			}
		}));
		Avatar.send("data get entity " + m.getUUID() + " active_effects");
	}

	/** Each effect's ticks left at the last read (-1 for infinite), for rules that look at what's left (Effects). */
	private static final java.util.Map<String, Integer> EFFECT_TICKS = new java.util.HashMap<>();

	private static final java.util.Map<String, Integer> EFFECT_AMP = new java.util.HashMap<>();

	/** An effect's amplifier (0 for level I) at the last read. */
	static int effectAmp(String id) {
		return EFFECT_AMP.getOrDefault(id, 0);
	}

	static boolean hasEffect(String id) {
		return EFFECTS.contains(id);
	}

	static Set<String> effectIds() {
		return new HashSet<>(EFFECTS);
	}

	/** Ticks left on an effect at the last read; 0 when it wasn't there. */
	static int effectTicks(String id) {
		int t = EFFECT_TICKS.getOrDefault(id, 0);
		return t < 0 ? Integer.MAX_VALUE : t;
	}

	static String describeEffects() {
		return EFFECTS.isEmpty() ? "none" : String.join(", ", EFFECTS.stream().map(e -> e.replace("minecraft:", "")).sorted().toList()).toLowerCase(Locale.ROOT);
	}

	@SuppressWarnings("unused")
	private static ResourceKey<Level> key(String id) {
		return ResourceKey.create(Registries.DIMENSION, Identifier.parse(id));
	}
}
