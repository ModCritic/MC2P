package mc2p;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.npc.villager.Villager;

/**
 * Whether a spot is a village, the way the server decides it for Bad Omen (ServerLevel.isVillage): a village POI that
 * a villager has claimed (PoiManager.isVillageCenter wants IS_OCCUPIED) in the spot's section or one of the 26 around it
 * (SectionTracker spreads one step per neighboring section; isCloseToVillage(pos, 1)). The client can't see POI
 * claims, but a villager keeps each one it holds in its brain (home, job_site, potential_job_site, meeting_point), which
 * `/data get entity <villager> Brain.memories` shows. So the villagers in view are asked now and then, and their claims
 * kept for the test. A claim held by a villager out of the client's view isn't seen.
 */
final class Village {
	private static final Pattern CLAIM = Pattern.compile("\"minecraft:(home|job_site|potential_job_site|meeting_point)\": \\{value: \\{[^}]*?pos: \\[I; (-?\\d+), (-?\\d+), (-?\\d+)\\]");
	/** Each villager's claims as last read, with when. */
	private static final Map<UUID, Set<BlockPos>> CLAIMS = new HashMap<>();
	private static long askedMs;

	private Village() {}

	/** Asks the villagers within 64 blocks for their claims, at most every 5 s. */
	static void refresh(ClientLevel level, Mannequin m) {
		long now = System.currentTimeMillis();
		if (now - askedMs < 5000) {
			return;
		}
		askedMs = now;
		var near = level.getEntitiesOfClass(Villager.class, m.getBoundingBox().inflate(64));
		CLAIMS.keySet().retainAll(near.stream().map(Villager::getUUID).toList());
		for (Villager v : near) {
			UUID id = v.getUUID();
			Feedback.expectAlways(Set.of("commands.data.entity.query", "arguments.nbtpath.nothing_found", "argument.entity.notfound.entity"), 4000)
				.whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
					Set<BlockPos> claims = new java.util.HashSet<>();
					if (r != null && BlockUses.first(r).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.entity.query")) {
						var mt = CLAIM.matcher(((Component) tc.getArgs()[tc.getArgs().length - 1]).getString());
						while (mt.find()) {
							claims.add(new BlockPos(Integer.parseInt(mt.group(2)), Integer.parseInt(mt.group(3)), Integer.parseInt(mt.group(4))));
						}
					}
					CLAIMS.put(id, claims);
				}));
			Avatar.send("data get entity " + id + " Brain.memories");
		}
	}

	/**
	 * ServerLevel.isVillage(pos) from the claims last read, counting only those still standing: a villager gone from
	 * view, or a claimed block gone (the server drops a POI with its block), no longer makes a village. Without this, a
	 * village just torn down still turned Bad Omen into Raid Omen until the next read (seen 2026-12-02).
	 */
	static boolean isVillage(ClientLevel level, BlockPos pos) {
		SectionPos s = SectionPos.of(pos);
		Set<UUID> here = new java.util.HashSet<>();
		for (var e : level.entitiesForRendering()) {
			if (e instanceof Villager v && v.isAlive()) {
				here.add(v.getUUID());
			}
		}
		for (var en : CLAIMS.entrySet()) {
			if (!here.contains(en.getKey())) {
				continue;
			}
			for (BlockPos c : en.getValue()) {
				if (level.getBlockState(c).isAir()) {
					continue;
				}
				SectionPos cs = SectionPos.of(c);
				if (Math.abs(cs.x() - s.x()) <= 1 && Math.abs(cs.y() - s.y()) <= 1 && Math.abs(cs.z() - s.z()) <= 1) {
					return true;
				}
			}
		}
		return false;
	}
}
