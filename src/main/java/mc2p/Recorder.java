package mc2p;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.jspecify.annotations.Nullable;

/**
 * Dev only (since 2026-11-30): records how the local player plays a building or digging example, so the plan tools can copy a
 * player's timing. Stepping onto a pressure plate starts a recording named after that plate; the next plate stepped
 * on (any) ends it, as do 90 s. Each tick: position, look, the movement/jump/sneak/sprint/use/attack keys, the
 * sneak and sprint states, slot, held item and what the crosshair is on; plus a line for every block placed, hit
 * or broken. Saved as JSONL under ~/.mc2p/recordings/.
 */
public final class Recorder {
	private static final Path DIR = Path.of(System.getProperty("user.home"), ".mc2p", "recordings");
	private static final int MAX_TICKS = 90 * 20;
	/** Plate positions to names ("bridge", "tunnel"), set by /dev/record when the example platform is built. */
	static final Map<Long, String> PLATE_NAMES = new HashMap<>();
	private static @Nullable String name;
	private static final List<String> lines = new ArrayList<>();
	private static int ticks;
	private static boolean wasOnPlate;
	private static final List<String> SAVED = new ArrayList<>();

	private Recorder() {}

	static boolean enabled() {
		return Boolean.getBoolean("mc2p.dev");
	}

	static void init() {
		if (!enabled()) {
			return;
		}
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			if (level.isClientSide() && name != null && player == Minecraft.getInstance().player) {
				event("use", hit.getBlockPos(), hit.getDirection().getName(), BuiltInRegistries.ITEM.getKey(player.getItemInHand(hand).getItem()).getPath());
			}
			return InteractionResult.PASS;
		});
		AttackBlockCallback.EVENT.register((player, level, hand, pos, dir) -> {
			if (level.isClientSide() && name != null && player == Minecraft.getInstance().player) {
				event("hit", pos, dir.getName(), BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath());
			}
			return InteractionResult.PASS;
		});
		ClientPlayerBlockBreakEvents.AFTER.register((level, player, pos, state) -> {
			if (name != null) {
				event("broke", pos, "", BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath());
			}
		});
	}

	private static void event(String kind, BlockPos pos, String face, String what) {
		JsonObject o = new JsonObject();
		o.addProperty("t", ticks);
		o.addProperty("ev", kind);
		o.addProperty("pos", pos.getX() + " " + pos.getY() + " " + pos.getZ());
		if (!face.isEmpty()) {
			o.addProperty("face", face);
		}
		o.addProperty("what", what);
		lines.add(o.toString());
	}

	static void tick(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (!enabled() || p == null || mc.level == null) {
			return;
		}
		BlockPos feet = p.blockPosition();
		boolean onPlate = mc.level.getBlockState(feet).getBlock() instanceof BasePressurePlateBlock;
		if (onPlate && !wasOnPlate) {
			// A plate toggles: it starts a recording, or ends the one running.
			if (name != null) {
				stop();
			} else {
				start(PLATE_NAMES.getOrDefault(feet.asLong(), "plate " + feet.getX() + " " + feet.getY() + " " + feet.getZ()), p);
			}
		}
		wasOnPlate = onPlate;
		if (name == null) {
			return;
		}
		var o = mc.options;
		JsonObject t = new JsonObject();
		t.addProperty("t", ticks);
		t.addProperty("x", round(p.getX(), 3));
		t.addProperty("y", round(p.getY(), 3));
		t.addProperty("z", round(p.getZ(), 3));
		t.addProperty("yaw", round(p.getYRot(), 1));
		t.addProperty("pitch", round(p.getXRot(), 1));
		t.addProperty("ground", p.onGround());
		StringBuilder keys = new StringBuilder();
		if (o.keyUp.isDown()) keys.append('W');
		if (o.keyLeft.isDown()) keys.append('A');
		if (o.keyDown.isDown()) keys.append('S');
		if (o.keyRight.isDown()) keys.append('D');
		if (o.keyJump.isDown()) keys.append(" jump");
		if (o.keyShift.isDown()) keys.append(" sneakKey");
		if (o.keySprint.isDown()) keys.append(" sprintKey");
		if (o.keyUse.isDown()) keys.append(" use");
		if (o.keyAttack.isDown()) keys.append(" attack");
		t.addProperty("keys", keys.toString().trim());
		t.addProperty("sneaking", p.isShiftKeyDown());
		t.addProperty("sprinting", p.isSprinting());
		t.addProperty("slot", p.getInventory().getSelectedSlot() + 1);
		t.addProperty("held", BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem()).getPath());
		HitResult hit = mc.hitResult;
		if (hit instanceof BlockHitResult bh && hit.getType() == HitResult.Type.BLOCK) {
			BlockPos b = bh.getBlockPos();
			t.addProperty("looking", "block " + b.getX() + " " + b.getY() + " " + b.getZ() + " " + bh.getDirection().getName());
		} else if (hit instanceof EntityHitResult eh) {
			t.addProperty("looking", BuiltInRegistries.ENTITY_TYPE.getKey(eh.getEntity().getType()).getPath());
		}
		lines.add(t.toString());
		if (++ticks >= MAX_TICKS) {
			stop();
		}
	}

	private static void start(String label, LocalPlayer p) {
		name = label;
		ticks = 0;
		lines.clear();
		p.sendOverlayMessage(Component.literal("recording \"" + label + "\": step on any plate when you're done"));
	}

	/** Saves the running recording, if any. */
	static @Nullable String stop() {
		if (name == null) {
			return null;
		}
		String file = name.replaceAll("[^A-Za-z0-9_-]+", "_") + "-" + LocalTime.now().format(DateTimeFormatter.ofPattern("HHmmss")) + ".jsonl";
		try {
			Files.createDirectories(DIR);
			Files.write(DIR.resolve(file), lines);
			SAVED.add(file);
		} catch (IOException e) {
			Mc2pClient.LOG.error("mc2p recorder: couldn't save " + file, e);
		}
		LocalPlayer p = Minecraft.getInstance().player;
		if (p != null) {
			p.sendOverlayMessage(Component.literal("saved \"" + name + "\" (" + ticks / 20 + " s)"));
		}
		name = null;
		lines.clear();
		return file;
	}

	/** /dev/record: {"plates": [{"x","y","z","name"}...]} names plates; {"stop": true} ends a run; always lists the saved files. */
	static JsonObject handle(JsonObject body) {
		if (body.has("plates")) {
			PLATE_NAMES.clear();
			for (var el : body.getAsJsonArray("plates")) {
				JsonObject pl = el.getAsJsonObject();
				PLATE_NAMES.put(BlockPos.asLong(pl.get("x").getAsInt(), pl.get("y").getAsInt(), pl.get("z").getAsInt()), pl.get("name").getAsString());
			}
		}
		JsonObject out = new JsonObject();
		if (body.has("stop") && body.get("stop").getAsBoolean()) {
			String f = stop();
			if (f != null) {
				out.addProperty("stopped", f);
			}
		}
		out.addProperty("recording", name);
		out.addProperty("plates", PLATE_NAMES.size());
		JsonArray files = new JsonArray();
		SAVED.forEach(files::add);
		out.add("saved", files);
		out.addProperty("dir", DIR.toString());
		return out;
	}

	private static double round(double v, int places) {
		double f = Math.pow(10, places);
		return Math.round(v * f) / f;
	}
}
