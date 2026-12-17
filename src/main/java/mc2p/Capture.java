package mc2p;

import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/**
 * One frame rendered from the mannequin's eyes: its colors, its depth buffer, and the camera that
 * drew it, so any pixel can be turned back into the world point it shows.
 *
 * Depth is reversed-Z (Projection.getMatrix swaps near and far): 1 is the near plane, 0 means
 * nothing was drawn there (sky). With GL_ARB_clip_control, depth is NDC z directly; without it,
 * NDC z runs -1..1.
 */
public final class Capture {
	public final int width, height;
	/** ARGB, row 0 at the top. */
	public final int[] argb;
	/** Raw depth, row 0 at the top. */
	public final float[] depth;
	/** Eye position the frame was rendered from. */
	public final Vec3 camPos;
	/** Feet position, eye height below the camera. */
	public final Vec3 feet;
	public final float yaw, pitch;
	public final List<Vision.Mob> mobs;
	public final long timeMs = System.currentTimeMillis();
	private final Matrix4f projView;
	private final Matrix4f invProjView;
	private final boolean zZeroToOne;

	Capture(int width, int height, int[] argb, float[] depth, Vec3 camPos, Vec3 feet, float yaw, float pitch,
			Matrix4f projection, Matrix4f viewRotation, boolean zZeroToOne, List<Vision.Mob> mobs) {
		this.width = width;
		this.height = height;
		this.argb = argb;
		this.depth = depth;
		this.camPos = camPos;
		this.feet = feet;
		this.yaw = yaw;
		this.pitch = pitch;
		this.zZeroToOne = zZeroToOne;
		this.mobs = mobs;
		this.projView = new Matrix4f(projection).mul(viewRotation);
		this.invProjView = new Matrix4f(this.projView).invert();
	}

	/** The world point a pixel shows, or null where only sky was drawn. */
	public @Nullable Vec3 pointAt(int px, int py) {
		float d = depth[py * width + px];
		if (d <= 0f) {
			return null;
		}
		return unproject(px, py, zZeroToOne ? d : d * 2f - 1f);
	}

	/** Unit direction of the ray through a pixel. */
	public Vec3 dirAt(int px, int py) {
		return unproject(px, py, 1f).subtract(camPos).normalize();
	}

	/** Screen pixel a world point lands on, or null when it's behind the camera or off screen. */
	public double @Nullable [] project(Vec3 world) {
		Vector4f v = new Vector4f((float) (world.x - camPos.x), (float) (world.y - camPos.y), (float) (world.z - camPos.z), 1f).mul(projView);
		if (v.w <= 0f) {
			return null;
		}
		double nx = v.x / v.w, ny = v.y / v.w;
		if (nx < -1 || nx > 1 || ny < -1 || ny > 1) {
			return null;
		}
		return new double[] {(nx + 1) / 2 * width, (1 - ny) / 2 * height};
	}

	private Vec3 unproject(int px, int py, float ndcZ) {
		float ndcX = (px + 0.5f) / width * 2f - 1f;
		float ndcY = 1f - (py + 0.5f) / height * 2f;
		Vector4f v = new Vector4f(ndcX, ndcY, ndcZ, 1f).mul(invProjView);
		return camPos.add(v.x / v.w, v.y / v.w, v.z / v.w);
	}
}
