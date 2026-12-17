package mc2p.hub;

import java.io.IOException;
import java.io.InputStream;

/**
 * One agent's copy of the mod's classes. Every mc2p class is defined again here from the jar's bytes, so each agent has
 * its own statics; mc2p.hub and mc2p.mixin come from Fabric's loader, shared, since the game's classes and the mixins
 * link to those. The bytes read back equal what Fabric's Knot loader defines for them while no mixin targets an mc2p
 * class and the mod has no access widener or @Environment annotations (Knot's FabricTransformer and mixin transformer
 * are what it applies; read in fabric-loader 0.20.1, 2026-12-09).
 */
final class AgentLoader extends ClassLoader {
	AgentLoader(String agent, ClassLoader parent) {
		super("mc2p-" + agent, parent);
	}

	static boolean ownCopy(String name) {
		return name.startsWith("mc2p.") && !name.startsWith("mc2p.hub.") && !name.startsWith("mc2p.mixin.");
	}

	@Override
	protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
		if (!ownCopy(name)) {
			return super.loadClass(name, resolve);
		}
		synchronized (getClassLoadingLock(name)) {
			Class<?> c = findLoadedClass(name);
			if (c == null) {
				try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
					if (in == null) {
						throw new ClassNotFoundException(name);
					}
					byte[] b = in.readAllBytes();
					c = defineClass(name, b, 0, b.length);
				} catch (IOException e) {
					throw new ClassNotFoundException(name, e);
				}
			}
			if (resolve) {
				resolveClass(c);
			}
			return c;
		}
	}
}
