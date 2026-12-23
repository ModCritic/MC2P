package mc2p.hub;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Whether a chunk section is drawn as its blocks are now (RenderSectionMixin puts this on every section, 2026-12-24).
 *
 * A changed section gets a compile task from whichever frame sees it first, the player's or a capture's, and its new mesh
 * is drawn once a frame's end has uploaded it. Vanilla keeps no mark for the time in between: the task is done, the mesh
 * isn't in yet. A look taken then showed the old blocks (4 of 24 looks within 0.2 s of a change, at the 10 frames a second
 * the game drops to after ten minutes without input).
 */
public interface MeshAge {
	/** A newer mesh than the one drawn has been asked for. */
	boolean mc2p$waiting();

	/** Older meshes kept from replacing a newer one (RenderSectionMixin), for /dev/sections. */
	AtomicInteger LATE = new AtomicInteger();

	/** Dev only (/dev/sections {"keepOrder": false}): vanilla's behavior, to show the test catches it. */
	final class Dev {
		public static volatile boolean keepOrder = true;

		private Dev() {}
	}
}
