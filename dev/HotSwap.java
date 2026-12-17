import com.sun.jdi.Bootstrap;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Swaps changed method bodies into a dev client started with -PhotSwap. Any HotSpot JDK does it, Mojang's runtime
 * included. Don't use the JetBrains Runtime's enhanced redefinition (new methods and fields too): with the same class
 * names in several agent loaders it crosses them, even with one loader per call.
 *
 *   $JAVA_HOME/bin/java dev/HotSwap.java --mark   (once, after the client starts: only later compiles count)
 *   ./gradlew --no-daemon compileJava && $JAVA_HOME/bin/java dev/HotSwap.java [--all]
 *
 * Finds the mod's class files compiled since the last swap (build/hotswap.stamp; --all takes every one), and redefines
 * every loaded copy of each: the hub's once, and one per agent, since each agent loads its own copy (mc2p.hub.AgentLoader).
 * Each class loader's classes go in their own redefineClasses call. One call holding the same class name from several
 * loaders crosses the copies; an agent's Mc2pClient then reaches into another agent's copy, throws IllegalAccessError,
 * and the game crashes (seen 2026-12-10). A class no agent has loaded yet needs nothing: it loads the new bytes from disk when first used. Mixin classes are left
 * out: they're applied to Minecraft's classes when those load, so a change to one needs a restart. So does any change
 * beyond method bodies (a new method, field or lambda), which the JVM refuses: the helper says so and exits 2.
 */
public class HotSwap {
	public static void main(String[] args) throws Exception {
		Path root = Path.of("build/classes/java/main");
		Path stamp = Path.of("build/hotswap.stamp");
		boolean all = List.of(args).contains("--all");
		if (List.of(args).contains("--mark")) {
			if (!Files.exists(stamp)) {
				Files.writeString(stamp, "");
			}
			Files.setLastModifiedTime(stamp, FileTime.fromMillis(System.currentTimeMillis()));
			System.out.println("marked: only classes compiled from now on get swapped");
			return;
		}
		long since = !all && Files.exists(stamp) ? Files.getLastModifiedTime(stamp).toMillis() : 0;
		long started = System.currentTimeMillis();
		List<Path> changed;
		try (Stream<Path> s = Files.walk(root.resolve("mc2p"))) {
			changed = s.filter(p -> p.toString().endsWith(".class"))
				.filter(p -> !root.relativize(p).toString().startsWith("mc2p/mixin/"))
				.filter(p -> {
					try {
						return Files.getLastModifiedTime(p).toMillis() > since;
					} catch (Exception e) {
						return false;
					}
				}).toList();
		}
		if (changed.isEmpty()) {
			System.out.println("nothing compiled since the last swap");
			return;
		}
		AttachingConnector c = Bootstrap.virtualMachineManager().attachingConnectors().stream()
			.filter(x -> x.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow();
		Map<String, Connector.Argument> a = c.defaultArguments();
		a.get("hostname").setValue("127.0.0.1");
		a.get("port").setValue("47890");
		VirtualMachine vm = c.attach(a);
		try {
			Map<com.sun.jdi.ClassLoaderReference, Map<ReferenceType, byte[]>> byLoader = new HashMap<>();
			int classes = 0, copies = 0;
			for (Path p : changed) {
				String rel = root.relativize(p).toString();
				String name = rel.substring(0, rel.length() - ".class".length()).replace('/', '.');
				List<ReferenceType> loaded = vm.classesByName(name);
				if (!loaded.isEmpty()) {
					byte[] bytes = Files.readAllBytes(p);
					for (ReferenceType rt : loaded) {
						byLoader.computeIfAbsent(rt.classLoader(), k -> new HashMap<>()).put(rt, bytes);
						copies++;
					}
					classes++;
				}
			}
			try {
				for (Map<ReferenceType, byte[]> one : byLoader.values()) {
					vm.redefineClasses(one);
				}
			} catch (UnsupportedOperationException | VerifyError | ClassFormatError e) {
				// The stamp stays put, so the next swap tries these classes again.
				System.out.println("not swapped: " + e + "\nOnly method bodies can change in a running client; this change adds, removes "
					+ "or renames a method, field or lambda (or changes a class's parents): restart the client.");
				System.exit(2);
			}
			System.out.printf("swapped %d changed classes (%d loaded copies in %d loaders); %d changed, not loaded yet%n",
				classes, copies, byLoader.size(), changed.size() - classes);
		} finally {
			vm.dispose();
		}
		if (Files.exists(stamp)) {
			Files.setLastModifiedTime(stamp, FileTime.fromMillis(started));
		} else {
			Files.writeString(stamp, "");
			Files.setLastModifiedTime(stamp, FileTime.fromMillis(started));
		}
	}
}
