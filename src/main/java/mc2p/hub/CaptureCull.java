package mc2p.hub;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import mc2p.mixin.SectionOcclusionGraphAccessor;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Which chunk sections a capture draws (2026-12-16).
 *
 * A frame draws only the sections in the occlusion graph that its extract culls with. Vanilla keeps one graph and
 * rebuilds it on a background thread after a frame is drawn, by flood-filling from that frame's camera through the
 * sections' open faces (SectionOcclusionGraph.scheduleFullUpdate). The player's frame between two capture frames
 * re-centered the view grid on the player, which invalidates the graph, and the rebuild from the player's camera
 * finished before the next capture frame. So every capture culled with the player's graph. In a tunnel the player
 * can't see into, the mannequin saw sky and caves through stone, and the tunnel's sections never compiled: compiles
 * are only queued for sections an extract culled in.
 *
 * Now a capture flood-fills a graph of its own from the mannequin's eyes with vanilla's own methods, on a background
 * thread as vanilla's rebuild runs, and swaps it in for its extract only. Vanilla's rebuild bookkeeping never sees it. During a capture the
 * mixins also keep the view grid and the dirty-section ring centered on the player: re-centering them on the mannequin
 * reset meshes and marked sections dirty at the far edge of the player's view on every capture. The mannequin is
 * always inside the player's grid, since the server only tracks it within the player's view distance.
 */
public final class CaptureCull {
	/** From a capture's extract until its renderLevel returns (LevelRendererMixin, LevelExtractorMixin). */
	public static volatile boolean active;
	/**
	 * While a capture's graph is built on this thread: the center of its octree (GraphStorageMixin), which orders the drawn
	 * sections. Per thread, since vanilla's own rebuilds run on the same pool.
	 */
	private static final ThreadLocal<SectionPos> CENTER = new ThreadLocal<>();

	private static boolean resolved;
	private static boolean warned;
	private static @Nullable Constructor<?> newState;
	private static @Nullable Method storage;
	private static @Nullable Method initQueue;
	private static @Nullable Method runUpdates;
	private static @Nullable Method put;
	private static @Nullable Field nodeMap;
	private static @Nullable Field nodeSection;

	private CaptureCull() {}

	public static @Nullable SectionPos center() {
		return CENTER.get();
	}

	/** A graph flood-filled from the eyes (null if vanilla's internals weren't there), the eye section, the time it took. */
	public record Built(@Nullable Object state, SectionPos at, double ms) {}

	/**
	 * Flood-fills a graph from these eyes on vanilla's background executor. Render thread only: it copies the graph's chunk
	 * sets, which the render thread changes (vanilla's own rebuild copies them too). On the render thread the flood-fill
	 * took 34-38 ms at render distance 32, a stutter on every watcher check (2026-12-16).
	 */
	public static CompletableFuture<Built> buildAsync(LevelRenderer levelRenderer, Vec3 eyes, boolean smartCull) {
		SectionPos at = SectionPos.of(eyes);
		ViewArea viewArea = levelRenderer.viewArea();
		if (viewArea == null || !resolve()) {
			return CompletableFuture.completedFuture(new Built(null, at, 0));
		}
		SectionOcclusionGraph graph = levelRenderer.sectionOcclusionGraph();
		var g = (SectionOcclusionGraphAccessor) graph;
		LongOpenHashSet emptySections = g.mc2p$emptySections().clone();
		LongOpenHashSet loadedChunks = g.mc2p$loadedChunks().clone();
		return CompletableFuture.supplyAsync(() -> {
			long start = System.nanoTime();
			Object state = build(graph, viewArea, eyes, smartCull, emptySections, loadedChunks);
			return new Built(state, at, (System.nanoTime() - start) / 1e6);
		}, Util.backgroundExecutor());
	}

	private static @Nullable Object build(SectionOcclusionGraph graph, ViewArea viewArea, Vec3 eyes, boolean smartCull,
		LongOpenHashSet emptySections, LongOpenHashSet loadedChunks) {
		try {
			Object state;
			CENTER.set(SectionPos.of(eyes));
			try {
				state = newState.newInstance(viewArea);
			} finally {
				CENTER.remove();
			}
			// The steps of scheduleFullUpdate's background task, run against a state nobody else holds.
			Object store = storage.invoke(state);
			Queue<SectionOcclusionGraph.Node> queue = new ArrayDeque<>();
			initQueue.invoke(graph, BlockPos.containing(eyes), queue);
			Object map = nodeMap.get(store);
			for (SectionOcclusionGraph.Node node : queue) {
				put.invoke(map, nodeSection.get(node), node);
			}
			Consumer<SectionRenderDispatcher.RenderSection> ignore = section -> {};
			runUpdates.invoke(graph, store, eyes, queue, smartCull, ignore, emptySections, loadedChunks);
			return state;
		} catch (ReflectiveOperationException | RuntimeException e) {
			fail(e);
			return null;
		}
	}

	/** Makes the capture's graph current for its extract; returns the player's. */
	public static Object swapIn(LevelRenderer levelRenderer, Object own) {
		var g = (SectionOcclusionGraphAccessor) levelRenderer.sectionOcclusionGraph();
		Object players = g.mc2p$currentGraph().getAndSet(own);
		g.mc2p$needsFrustumUpdate().set(true);
		return players;
	}

	/**
	 * Puts the player's graph back. False if a background rebuild of the player's landed meanwhile: that one stays, and
	 * the capture may have culled with it.
	 */
	public static boolean restore(LevelRenderer levelRenderer, Object own, Object players) {
		var g = (SectionOcclusionGraphAccessor) levelRenderer.sectionOcclusionGraph();
		boolean stillOurs = g.mc2p$currentGraph().compareAndSet(own, players);
		g.mc2p$needsFrustumUpdate().set(true);
		return stillOurs;
	}

	private static synchronized boolean resolve() {
		if (resolved) {
			return newState != null;
		}
		resolved = true;
		try {
			Class<?> stateClass = null;
			Class<?> storageClass = null;
			Class<?> mapClass = null;
			for (Class<?> c : SectionOcclusionGraph.class.getDeclaredClasses()) {
				switch (c.getSimpleName()) {
					case "GraphState" -> stateClass = c;
					case "GraphStorage" -> storageClass = c;
					case "SectionToNodeMap" -> mapClass = c;
					default -> {
					}
				}
			}
			if (stateClass == null || storageClass == null || mapClass == null) {
				throw new NoSuchFieldException("SectionOcclusionGraph's nested classes changed");
			}
			storage = open(stateClass.getDeclaredMethod("storage"));
			nodeMap = open(storageClass.getDeclaredField("sectionToNodeMap"));
			put = open(mapClass.getDeclaredMethod("put", SectionRenderDispatcher.RenderSection.class, SectionOcclusionGraph.Node.class));
			nodeSection = open(SectionOcclusionGraph.Node.class.getDeclaredField("section"));
			initQueue = open(SectionOcclusionGraph.class.getDeclaredMethod("initializeQueueForFullUpdate", BlockPos.class, Queue.class));
			runUpdates = open(SectionOcclusionGraph.class.getDeclaredMethod("runUpdates", storageClass, Vec3.class, Queue.class,
				boolean.class, Consumer.class, LongOpenHashSet.class, LongOpenHashSet.class));
			Constructor<?> ctor = stateClass.getDeclaredConstructor(ViewArea.class);
			ctor.setAccessible(true);
			newState = ctor;
			return true;
		} catch (ReflectiveOperationException | RuntimeException e) {
			fail(e);
			return false;
		}
	}

	private static <T extends java.lang.reflect.AccessibleObject> T open(T member) {
		member.setAccessible(true);
		return member;
	}

	private static void fail(Throwable e) {
		if (!warned) {
			warned = true;
			Hub.LOG.warn("mc2p: captures can't build their own section graph and use the player's", e);
		}
	}
}
