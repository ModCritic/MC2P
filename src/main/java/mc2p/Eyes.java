package mc2p;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice.MappedView;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import mc2p.hub.CaptureCull;
import mc2p.mixin.GameRendererAccessor;
import mc2p.mixin.LevelExtractorAccessor;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Renders the world from the mannequin's eyes, the way vanilla's panorama screenshot does
 * (Minecraft.grabPanoramixScreenshot): swap the camera entity, extract, renderLevel(), read back.
 * It runs at the very start of a frame, so the normal frame then clears and redraws the player's own
 * view over it and the player never sees the swap.
 *
 * render3dHud would clear the main depth buffer at the end of renderLevel; GameRendererMixin skips
 * that clear while a capture renders, so color and depth are both read back after renderLevel
 * returns. (Reading back from inside renderLevel fails with GL_INVALID_OPERATION.)
 *
 * A capture culls with a section graph flood-filled from the mannequin's eyes (mc2p.hub.CaptureCull,
 * 2026-12-16). Sections it reaches that changed or never compiled are compiled in the background, and
 * each one compiled lets the flood-fill reach further, so a capture renders one frame per game frame
 * until a frame finds nothing new to compile (at most MAX_FRAMES) and reads back the last. Before,
 * it rendered a fixed four frames, all culled with the player's graph.
 */
public final class Eyes {
	public record Shot(byte[] bytes, String mime, int width, int height) {}

	private record Grab(CompletableFuture<Capture> out, Vec3 camPos, Vec3 feet, float yaw, float pitch,
		Matrix4f projection, Matrix4f view, boolean zZeroToOne, List<Vision.Mob> mobs) {}

	private static final int MAX_FRAMES = 12;
	public static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "mc2p-worker");
		t.setDaemon(true);
		return t;
	});

	private static CompletableFuture<Capture> pending;
	private static int framesRendered;
	/** Sections in the look's range whose new mesh isn't drawn yet, and how long this capture has waited for such in all. */
	private static List<mc2p.hub.MeshAge> redrawing = List.of();
	private static long redrawAskedMs;
	private static long redrawWaitedMs;
	private static final int REDRAW_WAIT_MS = 1000;
	/** The previous capture frame's sections: drawn, and drawn but never compiled. */
	private static int lastVisible;
	private static int lastUncompiled;
	/** The longest graph build of the capture in progress, then for GameLog: frames the last capture took and that. */
	private static double buildMs;
	/** The capture's next section graph, built on a background thread (CaptureCull.buildAsync), and when it was asked for. */
	private static CompletableFuture<CaptureCull.Built> building; // null when none is under way
	private static long buildAskedMs;
	private static volatile int lastFrames;
	private static volatile double lastBuildMs;
	/** The longest render-thread time one frame of the capture in progress took (for GameLog). */
	private static volatile double frameMs;
	private static Grab grab;
	/** Set once the readback is queued; the request then just waits for the GPU callbacks. */
	private static boolean readbackQueued;
	/** True only while a capture's renderLevel runs (GameRendererMixin keeps the depth buffer then). */
	private static boolean capturing;

	public static boolean capturing() {
		return capturing;
	}

	/** True when the pending capture is only the watcher's check: weather is left out (WeatherEffectRendererMixin). */
	private static boolean noWeather;

	public static boolean noWeather() {
		return noWeather;
	}

	/** Render thread only. A check-only request leaves weather out, unless a look shares the capture. */
	public static CompletableFuture<Capture> request(boolean watcherCheck) {
		boolean joining = pending != null && !pending.isDone();
		CompletableFuture<Capture> f = request();
		noWeather = joining ? noWeather && watcherCheck : watcherCheck;
		return f;
	}

	/** When true the local player's own screen shows the mannequin's view ("spectate Claude"). */
	public static boolean watching;

	private Eyes() {}

	/** Render thread only. Two requests before the frame happens share one capture. */
	public static CompletableFuture<Capture> request() {
		if (pending != null && !pending.isDone()) {
			return pending;
		}
		framesRendered = 0;
		redrawing = List.of();
		redrawWaitedMs = 0;
		lastVisible = -1;
		lastUncompiled = -1;
		buildMs = 0;
		frameMs = 0;
		building = null;
		readbackQueued = false;
		pending = new CompletableFuture<>();
		return pending;
	}

	/** A look is waiting for its frame to be rendered (the hub gives one agent a turn at a time). */
	static boolean wantsCapture() {
		return pending != null && !pending.isDone() && !readbackQueued;
	}

	/**
	 * Called through the hub from the Minecraft.renderFrame mixin right before the normal frame's GameRenderer.update().
	 * mayCapture: it's this agent's turn to render a look (one agent's per frame).
	 */
	/** Sections the last capture drew, for GameLog (-1 when the log is off). */
	private static volatile int lastSections = -1;

	/** Dev only (/dev/flip): read the rows the wrong way round, to show the look's off-center depth check catches it. */
	static volatile boolean devFlipRows;

	static void beforeFrame(Minecraft mc, boolean mayCapture) {
		Mannequin m = Avatar.entity();
		if (watching) {
			if (m != null && mc.getCameraEntity() != m) {
				mc.setCameraEntity(m);
			} else if (m == null && mc.player != null && mc.getCameraEntity() != mc.player) {
				mc.setCameraEntity(mc.player);
			}
		}
		if (!mayCapture || pending == null || pending.isDone() || readbackQueued) {
			return;
		}
		if (m == null || mc.level == null) {
			pending.completeExceptionally(new IllegalStateException(Body.outOfRange()));
			return;
		}
		// Meshes the last capture frame found on their way arrive with the player's frames (a frame's end uploads them), and
		// the graph is built after that: it goes by the meshes' open faces.
		if (!redrawing.isEmpty()) {
			long waited = System.currentTimeMillis() - redrawAskedMs;
			if (redrawWaitedMs + waited < REDRAW_WAIT_MS && redrawing.stream().anyMatch(mc2p.hub.MeshAge::mc2p$waiting)) {
				return;
			}
			redrawWaitedMs += waited;
			redrawing = List.of();
		}
		// A capture frame waits for its section graph, flood-filled from the eyes on a background thread, up to half a
		// second; then it goes on with the player's graph and doesn't count toward settling.
		if (building == null) {
			building = CaptureCull.buildAsync(mc.levelRenderer, m.getEyePosition(mc.getDeltaTracker().getGameTimeDeltaPartialTick(true)), mc.smartCull);
			buildAskedMs = System.currentTimeMillis();
		}
		if (!building.isDone() && System.currentTimeMillis() - buildAskedMs < 500) {
			return;
		}
		CaptureCull.Built built = building.isDone() && !building.isCompletedExceptionally() ? building.join() : null;
		building = null;
		long frameStart = System.nanoTime();
		GameRenderer gr = mc.gameRenderer;
		Entity prevCamera = mc.getCameraEntity();
		CameraType prevType = mc.options.getCameraType();
		LevelExtractorAccessor extractor = (LevelExtractorAccessor) mc.levelExtractor;
		try {
			mc.options.setCameraType(CameraType.FIRST_PERSON);
			mc.setCameraEntity(m);
			gr.setRenderBlockOutline(false);
			extractor.mc2p$setPrevCamRotX(Double.NaN); // force a frustum re-cull for this camera
			DeltaTracker dt = mc.getDeltaTracker();
			gr.update(dt);
			Sight.lightmapNeedsUpdate(gr); // worked out for this camera: the mannequin's effects (LightmapExtractorMixin)
			// The fog settings go into a ring buffer slot that renderLevel maps and writes; the player's frame writes the
			// same slot until GameRenderer.render's endFrame rotates it, so the GPU would draw the capture with the
			// player's fog (without this, the player's Night Vision lit the mannequin's night sky, 2026-12-02). A slot of its own,
			// before and after: rotate() fences the slot it leaves, and currentBuffer() waits on that fence.
			((GameRendererAccessor) gr).mc2p$fogRenderer().endFrame();
			// Cull with a graph flood-filled from the mannequin's eyes, swapped in for this extract only (CaptureCull).
			CameraRenderState eyes = new CameraRenderState();
			gr.mainCamera().extractRenderState(eyes, dt);
			// Vanilla stops culling for a spectating player whose camera is inside a block (Camera.extractRenderState); the
			// mannequin is no spectator, so a spectating player no longer gives it x-ray sight when its head is in stone.
			eyes.smartCull = mc.smartCull;
			Object own = built == null ? null : built.state();
			if (built != null) {
				buildMs = Math.max(buildMs, built.ms());
			}
			CaptureCull.active = true;
			// Without a graph of its own the frame culls with the player's: fine if CaptureCull can't build one at all, but
			// a build that timed out, or one from an eye section the mannequin has since left, doesn't settle a capture.
			boolean culledRight = built != null;
			if (own != null) {
				Object players = CaptureCull.swapIn(mc.levelRenderer, own);
				try {
					gr.extract(dt, true); // GameRendererMixin drops the player's hand from this extract
				} finally {
					culledRight = CaptureCull.restore(mc.levelRenderer, own, players)
						&& built.at().equals(net.minecraft.core.SectionPos.of(eyes.pos));
				}
			} else {
				gr.extract(dt, true);
			}
			Sight.drawLightmap(gr);

			RenderTarget target = gr.mainRenderTarget();
			RenderSystem.getDevice().createCommandEncoder()
				.clearColorAndDepthTextures(target.getColorTexture(), new org.joml.Vector4f(0f, 0f, 0f, 1f), target.getDepthTexture(), 0.0);
			GameRenderState s = gr.gameRenderState();
			((GameRendererAccessor) gr).mc2p$globalSettings().update(
				s.windowRenderState.width,
				s.windowRenderState.height,
				s.optionsRenderState.glintStrength,
				s.levelRenderState.gameTime,
				s.levelRenderState.worldPartialTicks,
				s.optionsRenderState.menuBackgroundBlurriness,
				s.levelRenderState.cameraRenderState.pos,
				s.optionsRenderState.textureFiltering == TextureFilteringMethod.RGSS
			);
			// Done when this frame queued nothing to compile, nothing it draws has a newer mesh on its way (the player's frame
			// may have asked for it: MeshAge) and nothing drawn is waiting for its first compile, or the flood-fill stopped
			// growing (sections at the edge of the loaded chunks never compile). Only sections within the look's range count:
			// farther ones (the player's view may never have needed them) keep compiling in the background for later looks. In
			// open terrain they kept captures going for 8-9 frames for blocks the look doesn't list (2026-12-16).
			int queued = 0;
			for (var update : s.levelRenderState.sectionUpdateRenderStates) {
				queued += inLookRange(update.sectionNode(), eyes.pos) ? 1 : 0;
			}
			int near = 0;
			int uncompiled = 0;
			int waiting = 0;
			for (var section : mc.levelRenderer.visibleSections()) {
				if (inLookRange(section.getSectionNode(), eyes.pos)) {
					near++;
					uncompiled += section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED ? 1 : 0;
					waiting += ((mc2p.hub.MeshAge) section).mc2p$waiting() ? 1 : 0;
				}
			}
			framesRendered++;
			boolean settled = culledRight && queued == 0 && waiting == 0
				&& (uncompiled == 0 || near == lastVisible && uncompiled == lastUncompiled);
			lastVisible = near;
			lastUncompiled = uncompiled;
			// Where blocks never stop changing, it takes what's there after waiting this long in all.
			boolean last = settled || framesRendered >= MAX_FRAMES || redrawWaitedMs >= REDRAW_WAIT_MS;
			if (last) {
				lastFrames = framesRendered;
				lastBuildMs = buildMs;
				CameraRenderState cs = s.levelRenderState.cameraRenderState;
				Vec3 feet = cs.pos.subtract(0, m.getEyeHeight(), 0);
				boolean z01 = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
				Matrix4f proj = new Matrix4f(cs.projectionMatrix);
				Matrix4f view = new Matrix4f(cs.viewRotationMatrix);
				Capture probe = new Capture(target.width, target.height, new int[0], new float[0], cs.pos, feet, cs.yRot, cs.xRot,
					proj, view, z01, List.of());
				grab = new Grab(pending, cs.pos, feet, cs.yRot, cs.xRot, proj, view, z01, Vision.visibleMobs(probe, mc.level, m));
			}
			capturing = true;
			try {
				gr.renderLevel();
				lastSections = GameLog.on ? GameLog.drawnSections(mc) : -1;
			} finally {
				capturing = false;
				CaptureCull.active = false;
				((GameRendererAccessor) gr).mc2p$fogRenderer().endFrame();
				// The clouds' uniform buffer is a 3-slot ring too (CloudRenderer, rotated by LevelRenderer.endFrame). On Vulkan
				// the draws run at submit, after the player's frame has written the shared slot, so the capture would draw the
				// clouds and their depth from the player's camera (found 2026-12-14). One rotation after the capture gives the player's frame the
				// next slot. Rotating before it as well (three a frame with the frame's own) brings the ring round to a slot
				// fenced in this same submit, and the game stops: "Cannot wait on a fence for the current submit" (2026-12-15).
				mc.levelRenderer.endFrame();
			}
			if (!last) {
				List<mc2p.hub.MeshAge> on = new java.util.ArrayList<>();
				for (var section : mc.levelRenderer.visibleSections()) {
					if (((mc2p.hub.MeshAge) section).mc2p$waiting() && inLookRange(section.getSectionNode(), eyes.pos)) {
						on.add((mc2p.hub.MeshAge) section);
					}
				}
				redrawing = on;
				redrawAskedMs = System.currentTimeMillis();
			}
			if (!last && redrawing.isEmpty()) { // the next frame's graph, built while the player's frame draws
				building = CaptureCull.buildAsync(mc.levelRenderer, eyes.pos, mc.smartCull);
				buildAskedMs = System.currentTimeMillis();
			}
			readBack(gr);
		} catch (Exception e) {
			Mc2pClient.LOG.error("mc2p eye capture failed", e);
			pending.completeExceptionally(e);
		} finally {
			if (grab != null) {
				grab.out().completeExceptionally(new IllegalStateException("the depth readback hook never ran"));
				grab = null;
			}
			CaptureCull.active = false;
			frameMs = Math.max(frameMs, (System.nanoTime() - frameStart) / 1e6);
			mc.setCameraEntity(watching ? m : prevCamera);
			mc.options.setCameraType(prevType);
			gr.setRenderBlockOutline(true);
			Sight.lightmapNeedsUpdate(gr); // the next frame's lightmap is the local player's again
			extractor.mc2p$setPrevCamRotX(Double.NaN);
		}
	}

	/** Right after a capture's renderLevel: queue the color and depth copies. */
	private static void readBack(GameRenderer gr) {
		Grab g = grab;
		if (g == null) {
			return;
		}
		grab = null;
		readbackQueued = true;
		RenderTarget target = gr.mainRenderTarget();
		int w = target.width, h = target.height;
		GpuTexture color = target.getColorTexture();
		GpuTexture depthTex = target.getDepthTexture();
		if (color == null || depthTex == null || depthTex.getFormat() != GpuFormat.D32_FLOAT) {
			g.out().completeExceptionally(new IllegalStateException("main render target has no readable color + D32_FLOAT depth"));
			return;
		}
		int[] argb = new int[w * h];
		float[] depth = new float[w * h];
		AtomicInteger parts = new AtomicInteger(2);
		Runnable partDone = () -> {
			if (parts.decrementAndGet() == 0) {
				GameLog.capture(w, h, depth, g.camPos(), lastSections, lastFrames, lastBuildMs, frameMs);
				g.out().complete(new Capture(w, h, argb, depth, g.camPos(), g.feet(), g.yaw(), g.pitch(), g.projection(), g.view(),
					g.zZeroToOne(), g.mobs()));
			}
		};
		var device = RenderSystem.getDevice();
		var encoder = device.createCommandEncoder();
		int cbs = color.getFormat().blockSize();
		int dbs = depthTex.getFormat().blockSize();
		GpuBuffer cbuf = device.createBuffer(() -> "mc2p color readback", 9, (long) w * h * cbs);
		GpuBuffer dbuf = device.createBuffer(() -> "mc2p depth readback", 9, (long) w * h * dbs);
		// Rows come back bottom-up (Screenshot.takeScreenshot flips them the same way).
		encoder.copyTextureToBuffer(color, cbuf, 0L, 0);
		RenderSystem.queueFencedTask(() -> { // 26.4: the copy, then a fenced task reads it (Screenshot.takeScreenshot)
			try (MappedView read = cbuf.map(true, false)) {
				ByteBuffer data = read.data();
				for (int y = 0; y < h; y++) {
					int row = (devFlipRows ? y : h - 1 - y) * w;
					for (int x = 0; x < w; x++) {
						argb[row + x] = ARGB.fromABGR(data.getInt((x + y * w) * cbs)) | 0xFF000000;
					}
				}
			}
			cbuf.close();
			partDone.run();
		});
		encoder.copyTextureToBuffer(depthTex, dbuf, 0L, 0);
		RenderSystem.queueFencedTask(() -> {
			try (MappedView read = dbuf.map(true, false)) {
				ByteBuffer data = read.data();
				for (int y = 0; y < h; y++) {
					int row = (devFlipRows ? y : h - 1 - y) * w;
					for (int x = 0; x < w; x++) {
						depth[row + x] = data.getFloat((x + y * w) * dbs);
					}
				}
			}
			dbuf.close();
			partDone.run();
		});
	}

	/** A section whose middle is within the look's block-list range of the eyes, give or take half its diagonal. */
	private static boolean inLookRange(long sectionNode, Vec3 eyes) {
		double reach = Vision.RANGE + 14;
		return net.minecraft.core.SectionPos.of(sectionNode).center().distToCenterSqr(eyes) <= reach * reach;
	}

	public static Shot encode(int[] argb, int w, int h, int maxW, boolean useJpeg) throws Exception {
		BufferedImage full = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		full.setRGB(0, 0, w, h, argb, 0, w);
		BufferedImage out = full;
		if (w > maxW) {
			int nh = Math.round(h * (maxW / (float) w));
			out = new BufferedImage(maxW, nh, BufferedImage.TYPE_INT_RGB);
			var g = out.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			g.drawImage(full, 0, 0, maxW, nh, null);
			g.dispose();
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		if (useJpeg) {
			Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
			ImageWriter writer = writers.next();
			ImageWriteParam param = writer.getDefaultWriteParam();
			param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			param.setCompressionQuality(0.85f);
			try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(bytes)) {
				writer.setOutput(ios);
				writer.write(null, new IIOImage(out, null, null), param);
			}
			writer.dispose();
			return new Shot(bytes.toByteArray(), "image/jpeg", out.getWidth(), out.getHeight());
		}
		ImageIO.write(out, "png", bytes);
		return new Shot(bytes.toByteArray(), "image/png", out.getWidth(), out.getHeight());
	}
}
