package iped.utils;

import java.lang.module.ModuleFinder;
import java.util.List;

/**
 * JVM flags IPED and its libraries need on Java 25, for the JVMs IPED starts.
 * Each one gets only the flags it needs: see {@link #all()},
 * {@link #forParsers()}, {@link #forGraphImport()} and
 * {@link #NATIVE_AND_UNSAFE_NO_JAVAFX}. Keep {@link #all()} in sync with
 * iped.jvm.flags in the root pom.xml, used by the tests.
 */
public final class JvmFlags {

    /**
     * JavaFX modules that load native libraries. They come from the Java runtime
     * (JDK/JRE with JavaFX bundled), so they are named modules, not covered by
     * ALL-UNNAMED.
     */
    private static final List<String> JAVAFX_NATIVE_MODULES = List.of( //
            "javafx.graphics", "javafx.web", "javafx.media");

    /**
     * Native access (JEP 472) for JNI/JNA users: sleuthkit, sqlite, jep,
     * javacpp... and for JavaFX, and sun.misc.Unsafe memory access (JEP 498) for
     * neo4j, lucene, kryo...
     */
    public static final List<String> NATIVE_AND_UNSAFE = List.of( //
            nativeAccess(),
            "--sun-misc-unsafe-memory-access=allow");

    /**
     * Same as {@link #NATIVE_AND_UNSAFE}, for JVMs that do not use JavaFX.
     */
    public static final List<String> NATIVE_AND_UNSAFE_NO_JAVAFX = List.of( //
            "--enable-native-access=ALL-UNNAMED",
            "--sun-misc-unsafe-memory-access=allow");

    /**
     * Deep reflection into JDK internals by serialization libraries, neo4j
     * (java.nio.DirectByteBuffer), etc.
     */
    public static final List<String> ADD_OPENS = List.of( //
            "--add-opens=java.base/java.util=ALL-UNNAMED",
            "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED",
            "--add-opens=java.base/java.math=ALL-UNNAMED",
            "--add-opens=java.base/java.net=ALL-UNNAMED",
            "--add-opens=java.base/java.io=ALL-UNNAMED",
            "--add-opens=java.base/java.nio=ALL-UNNAMED",
            "--add-opens=java.base/java.text=ALL-UNNAMED",
            "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED");

    /**
     * Incubator module with the Vector API, used by Lucene for its vectorized
     * (SIMD) code. Without it Lucene falls back to slower scalar code.
     */
    public static final String VECTOR_MODULE = "jdk.incubator.vector";

    /**
     * Since Java 25, File.delete() fails for read-only files on Windows
     * (JDK-8355954). The known cases use IOUtil.deleteFile(); this keeps the
     * previous behavior for the other ones, like cases copied from a read-only
     * media. It is a compatibility option that may be removed from the JDK.
     */
    public static final String DELETE_READ_ONLY_FILES = "-Djdk.io.File.allowDeleteReadOnlyFiles=true";

    private JvmFlags() {
    }

    /**
     * Native access for the code in the classpath and for the JavaFX modules this
     * Java runtime has: the JVM warns about modules it does not know.
     */
    private static String nativeAccess() {
        StringBuilder flag = new StringBuilder("--enable-native-access=ALL-UNNAMED");
        for (String module : JAVAFX_NATIVE_MODULES) {
            if (ModuleFinder.ofSystem().find(module).isPresent()) {
                flag.append(',').append(module);
            }
        }
        return flag.toString();
    }

    /**
     * Flag that enables the Vector API, or no flag if this Java runtime does not
     * have the module (e.g. a reduced JRE): the JVM refuses to start when asked
     * to add a module it does not have.
     */
    public static List<String> vectorApi() {
        if (ModuleFinder.ofSystem().find(VECTOR_MODULE).isPresent()) {
            return List.of("--add-modules=" + VECTOR_MODULE);
        }
        return List.of();
    }

    /** All the flags above, for the processing and analysis process. */
    public static List<String> all() {
        List<String> flags = new java.util.ArrayList<>(NATIVE_AND_UNSAFE);
        flags.addAll(ADD_OPENS);
        flags.addAll(vectorApi());
        flags.add(DELETE_READ_ONLY_FILES);
        return flags;
    }

    /**
     * Flags for the JVMs of forked parsers, which run any parser: the same of the
     * main process, without JavaFX and without the Vector API, only used by Lucene
     * (the JVM prints a warning about incubator modules when it is enabled).
     */
    public static List<String> forParsers() {
        List<String> flags = new java.util.ArrayList<>(NATIVE_AND_UNSAFE_NO_JAVAFX);
        flags.addAll(ADD_OPENS);
        flags.add(DELETE_READ_ONLY_FILES);
        return flags;
    }

    /**
     * Flags for the graph import, run by neo4j: it needs e.g. java.nio opened (the
     * import failed on Java 17+ without it) and uses Lucene.
     */
    public static List<String> forGraphImport() {
        List<String> flags = new java.util.ArrayList<>(NATIVE_AND_UNSAFE_NO_JAVAFX);
        flags.addAll(ADD_OPENS);
        flags.addAll(vectorApi());
        return flags;
    }
}
