// Starts a program of this folder: java Run.java <release> <ReadIndex or CompareCases> <arguments of the program>
//
// Java can also start them directly, with -cp "<release>/lib/*". But with all the jars of IPED, more than 500, compiling the
// programs and opening an index take longer than most searches. Here they only get those of Lucene, SLF4J and IPED's API and engine.

import javax.tools.*;

static final List<String> PROGRAMS = List.of("ReadIndex", "CompareCases");
static final List<String> JARS = List.of("iped-api-", "iped-engine-", "lucene-", "slf4j-api-");

void main(String[] args) {
    if (args.length < 2 || !PROGRAMS.contains(args[1])) {
        IO.println("Usage: java Run.java <release> <" + String.join(" or ", PROGRAMS) + "> <arguments of the program>");
        System.exit(2);
    }
    try {
        run(Path.of(args[0], "lib"), args[1], Arrays.copyOfRange(args, 2, args.length));
    } catch (Throwable e) {
        (e instanceof InvocationTargetException ? e.getCause() : e).printStackTrace();
        // not 1: for CompareCases that would mean that the cases are different
        System.exit(2);
    }
}

void run(Path lib, String program, String[] args) throws Exception {
    List<Path> jars;
    try (Stream<Path> files = Files.list(lib)) {
        jars = files.filter(file -> JARS.stream().anyMatch(file.getFileName().toString()::startsWith)).sorted().toList();
    }
    // no warning that there is no jar for writing the log of IPED
    System.setProperty("slf4j.internal.verbosity", "ERROR");
    Class<?> type = compile(program, jars).loadClass(program);
    Constructor<?> constructor = type.getDeclaredConstructor();
    constructor.setAccessible(true);
    Method main = type.getDeclaredMethod("main", String[].class);
    main.setAccessible(true);
    main.invoke(constructor.newInstance(), (Object) args);
}

/** Compiles the program and the classes that it uses. They stay in memory: nothing is written, and they can't be outdated. */
ClassLoader compile(String program, List<Path> jars) throws Exception {
    Path folder = Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
    Map<String, ByteArrayOutputStream> classes = new HashMap<>();
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null);
    files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of(folder));
    files.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
    JavaFileManager memory = new ForwardingJavaFileManager<>(files) {
        @Override
        public JavaFileObject getJavaFileForOutput(Location location, String name, JavaFileObject.Kind kind, FileObject source) {
            return new SimpleJavaFileObject(URI.create(name), kind) {
                @Override
                public OutputStream openOutputStream() {
                    ByteArrayOutputStream code = new ByteArrayOutputStream();
                    classes.put(name, code);
                    return code;
                }
            };
        }
    };
    if (!compiler.getTask(null, memory, null, null, null, files.getJavaFileObjects(folder.resolve(program + ".java"))).call()) {
        throw new IOException("The program can't be compiled with these jars: " + jars);
    }
    List<URL> urls = new ArrayList<>();
    for (Path jar : jars) {
        // Path.toUri() would give another form for network paths, which IPED can't read
        urls.add(jar.toFile().toURI().toURL());
    }
    return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader()) {
        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            ByteArrayOutputStream code = classes.get(name);
            return code == null ? super.findClass(name) : defineClass(name, code.toByteArray(), 0, code.size());
        }
    };
}
