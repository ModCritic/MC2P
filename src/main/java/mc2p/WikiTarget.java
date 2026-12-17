package mc2p;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The bridge's /target, for the MCP server's mc2p_wiki "look": what the mannequin's crosshair is on, by its English game
 * name (the Minecraft Wiki's page titles are English). Farther than reach, up to 64 blocks, the range the look's block
 * list covers: a player can look up anything they can see. Mobs and dropped items in front of the block count first.
 */
final class WikiTarget {
	private WikiTarget() {}

	private static final double RANGE = 64;
	private static Map<String, String> english;

	/** On the game thread. */
	static JsonObject target() {
		Minecraft mc = Minecraft.getInstance();
		var m = Avatar.entity();
		JsonObject out = new JsonObject();
		if (m == null || mc.level == null) {
			out.addProperty("error", "no mannequin bound; call mc2p_spawn first");
			return out;
		}
		Vec3 eye = m.getEyePosition(), dir = Hands.look(), end = eye.add(dir.scale(RANGE));
		// Fluids count: looking at a lake asks about water.
		BlockHitResult bh = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, m));
		double limit = bh.getType() == HitResult.Type.BLOCK ? bh.getLocation().distanceTo(eye) : RANGE;
		Entity best = null;
		for (Entity e : mc.level.getEntities(m, m.getBoundingBox().expandTowards(dir.scale(RANGE)).inflate(1.0),
				x -> Hands.pickable(x) || x instanceof ItemEntity)) {
			var hit = e.getBoundingBox().inflate(Math.max(e.getPickRadius(), e instanceof ItemEntity ? 0.1 : 0)).clip(eye, end);
			if (hit.isPresent() && hit.get().distanceTo(eye) < limit) {
				limit = hit.get().distanceTo(eye);
				best = e;
			}
		}
		if (best instanceof ItemEntity item) {
			out.addProperty("kind", "dropped item");
			out.addProperty("id", BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString());
			out.addProperty("name", english(item.getItem().getItem().getDescriptionId()));
		} else if (best != null) {
			out.addProperty("kind", "entity");
			out.addProperty("id", BuiltInRegistries.ENTITY_TYPE.getKey(best.getType()).toString());
			out.addProperty("name", english(best.getType().getDescriptionId()));
		} else if (bh.getType() == HitResult.Type.BLOCK) {
			var state = mc.level.getBlockState(bh.getBlockPos());
			var block = state.isAir() ? mc.level.getFluidState(bh.getBlockPos()).createLegacyBlock().getBlock() : state.getBlock();
			out.addProperty("kind", "block");
			out.addProperty("id", BuiltInRegistries.BLOCK.getKey(block).toString());
			out.addProperty("name", english(block.getDescriptionId()));
		} else {
			out.addProperty("kind", "nothing");
			return out;
		}
		out.addProperty("distance", Math.round(limit * 10) / 10.0);
		return out;
	}

	/** A translation key's English text from the game's own en_us.json, whatever language the client is set to. */
	static String english(String key) {
		if (english == null) {
			Map<String, String> map = new HashMap<>();
			try {
				var res = Minecraft.getInstance().getResourceManager().getResource(Identifier.withDefaultNamespace("lang/en_us.json"));
				if (res.isPresent()) {
					try (var in = new InputStreamReader(res.get().open(), StandardCharsets.UTF_8)) {
						JsonParser.parseReader(in).getAsJsonObject().entrySet().forEach(en -> map.put(en.getKey(), en.getValue().getAsString()));
					}
				}
			} catch (Exception e) {
				Mc2pClient.LOG.warn("(MC)²P couldn't read en_us.json for wiki names", e);
			}
			english = map;
		}
		String s = english.get(key);
		return s != null ? s : Component.translatable(key).getString();
	}
}
