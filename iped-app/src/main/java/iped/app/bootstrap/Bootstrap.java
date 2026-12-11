package iped.app.bootstrap;

import iped.utils.JavaExecutable;
import iped.utils.JvmFlags;
import iped.utils.CharsetUtil;
import iped.utils.ChildProcessArgs;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tika.utils.SystemUtils;

import ag.ion.bion.officelayer.application.IOfficeApplication;
import iped.app.config.LogConfiguration;
import iped.app.processing.Main;
import iped.app.ui.AppMain;
import iped.app.ui.splash.SplashScreenManager;
import iped.app.ui.splash.StartUpControl;
import iped.engine.config.Configuration;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.LocalConfig;
import iped.engine.config.PluginConfig;
import iped.engine.data.IPEDSource;
import iped.engine.util.Util;
import iped.utils.IOUtil;
import iped.utils.UTF8Properties;
import iped.viewers.util.LibreOfficeFinder;
import iped.viewers.util.UNOLibFinder;

/**
 * Bootstrap class to start the main application process with a custom classpath
 * with plugin jars.
 * 
 * @author Luís Nassif
 *
 */
public class Bootstrap {

    public static final String UI_REPORT_SYS_PROP = "iped.ui.report";
    public static final String SUB_PROCESS_TEMP_FOLDER = "IpedSubProcessTempFolder: ";

    private static String separator = SystemUtils.IS_OS_WINDOWS ? ";" : ":";

    private static volatile File subProcessTempFolder;

    // Printed by the child JVM at startup because of JvmFlags.vectorApi(). Not shown
    // in the console, the JVM arguments of the child process are written to the log.
    private static final String INCUBATOR_MODULE_WARNING = "WARNING: Using incubator modules: "
            + JvmFlags.VECTOR_MODULE;

    // encoding of the stdout and stderr of the child process, piped to this process
    private static final Charset CHILD_OUTPUT_CHARSET = StandardCharsets.UTF_8;

    public static void main(String args[]) {
        new Bootstrap().run(args);
    }

    protected boolean isToDecodeArgs() {
        return true;
    }

    protected String getDefaultClassPath(Main iped) {
        if (System.getProperty(UI_REPORT_SYS_PROP) == null)
            return iped.getRootPath() + "/iped.jar";
        else
            return iped.getRootPath() + "/lib/iped-search-app.jar";
    }

    protected String getMainClassName() {
        return Main.class.getCanonicalName();
    }

    protected float getRAMToHeapFactor() {
        return 0.25f;
    }

    protected void run(String args[]) {

        // on Windows, characters outside the ANSI code page were replaced by '?' before reaching main()
        args = UnicodeArgs.recoverWindowsArgs(args, Arrays.asList(getClass().getName(), Bootstrap.class.getName()));

        if (this instanceof BootstrapUI && Arrays.asList(args).contains("-readonly")) {
            IPEDSource.enableReadOnlyView();
        }

        List<String> heapArgs = new ArrayList<>();
        List<String> finalArgs = new ArrayList<>();
        boolean XmxDefined = false;
        long totalMemSize = ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize();
        for (String arg : args) {
            if (arg.startsWith("-Xms") || arg.startsWith("-Xmx")) {
                if (arg.charAt(3) == 'x') {
                    XmxDefined = true;
                }
                StringBuffer argStr = new StringBuffer();
                int i = 4;
                for (; i < arg.length(); i++) {
                    if (Character.isDigit(arg.charAt(i))) {
                        argStr.append(arg.charAt(i));
                    } else {
                        break;
                    }
                }
                long parmSize = Integer.parseInt(argStr.toString());
                switch (Character.toUpperCase(arg.charAt(i))) {
                    case 'T':
                        parmSize *= 1024;
                    case 'G':
                        parmSize *= 1024;
                    case 'M':
                        parmSize *= 1024;
                    case 'K':
                        parmSize *= 1024;
                        break;
                    default:
                        break;
                }
                long memSize = parmSize;
                if (memSize > totalMemSize) {
                    memSize = totalMemSize;
                    System.out.println("-Xms/-Xmx parameter value greater than memory size. It was adjusted to the memory: " + memSize / (1024 * 1024) + "M");
                }
                heapArgs.add(arg.substring(0, 4) + memSize / (1024 * 1024) + "M");
            } else {
                finalArgs.add(arg);
            }
        }

        if (!XmxDefined) {
            // if -Xmx is not specified, set it, up to 32500MB
            long memSize = Math.min((long) (totalMemSize * getRAMToHeapFactor()), 32500L * 1024 * 1024);
            heapArgs.add("-Xmx" + (memSize / (1024 * 1024)) + "M");
        }

        Main iped = new Main(finalArgs.toArray(new String[0]), isToDecodeArgs());
        int exit = -1;
        try {
            iped.setConfigPath();
            LogConfiguration logConfig = new LogConfiguration(iped, null);
            logConfig.configureLogParameters(true);
            iped.setLogConfiguration(logConfig);

            Configuration.getInstance().loadConfigurables(iped.getConfigPath(), false);

            if (SystemUtils.IS_OS_WINDOWS) {
                // iped.exe and IPED-SearchApp.exe prefer the JRE copy in the user home: update its
                // font list before this JVM (splash screen) and the child JVM, which runs on the
                // same JRE, read it
                AppMain.syncUserJreFontConfig(new File(iped.getRootPath(), "jre"),
                        new File(System.getProperty("java.home")));
            }
            
            configLoaded();
            
            String classpath = getDefaultClassPath(iped);
            
            PluginConfig pluginConfig = ConfigurationManager.get().findObject(PluginConfig.class);
            
            if (pluginConfig.getTskJarFile() != null) {
                classpath += separator + pluginConfig.getTskJarFile().getAbsolutePath();
            }
            if (pluginConfig.getPluginFolder() != null) {
                classpath += separator + pluginConfig.getPluginFolder().getAbsolutePath() + "/*";
            }

            classpath = fillClassPathWithLibreOfficeJars(iped, classpath, iped.getCmdLineArgs().isNogui());

            if (SystemUtils.IS_OS_WINDOWS) {
                File javaHome = new File(System.getProperty("java.home"));
                File embeddedJRE = new File(iped.getRootPath() + "/jre");
                if (!javaHome.equals(embeddedJRE)) {
                    String warn = Util.getJavaVersionWarn();
                    if (warn != null) {
                        System.err.println(warn);
                    }
                }
            }
            // use the running JVM, not the "java" in the PATH: the JVM flags below are
            // computed for this runtime and the classes need at least its version
            String javaBin = JavaExecutable.getPath();

            Map<String, String> childEnv = new HashMap<>();
            List<String> cmd = new ArrayList<>();
            cmd.addAll(Arrays.asList(javaBin, "-cp", classpath));
            cmd.addAll(heapArgs);
            cmd.addAll(getCurrentJVMArgs());
            cmd.addAll(getCustomJVMArgs());
            cmd.addAll(getSystemProperties());
            cmd.addAll(getTempDirArgs(childEnv));
            // The output of the child process is piped to this one, use a fixed encoding in
            // both sides: its System.out would use the OS charset and log4j the default one.
            cmd.add("-Dstdout.encoding=" + CHILD_OUTPUT_CHARSET.name());
            cmd.add("-Dstderr.encoding=" + CHILD_OUTPUT_CHARSET.name());
            if (SystemUtils.IS_OS_WINDOWS) {
                cmd.add("-Djavax.net.ssl.trustStoreType=WINDOWS-ROOT"); // fix for #1719
            }
            cmd.add("-Djava.net.useSystemProxies=true"); // fix for #1446
            cmd.add(getMainClassName());
            // arguments with characters the child launcher would lose are passed encoded
            cmd.addAll(ChildProcessArgs.encodeArgs(finalArgs));

            new SplashScreenManager().start(subProcessTempFolder);

            ProcessBuilder pb = new ProcessBuilder();
            // pb.directory(directory)
            pb.command(cmd);
            pb.environment().putAll(childEnv);

            Process process = pb.start();
            System.setProperty(StartUpControl.ipedChildProcessPID, String.valueOf(process.pid()));

            redirectStream(process.getInputStream(), CHILD_OUTPUT_CHARSET, System.out);
            redirectStream(process.getErrorStream(), CHILD_OUTPUT_CHARSET, System.err);
            redirectStream(System.in, CharsetUtil.NATIVE, process.getOutputStream());

            Runtime.getRuntime().addShutdownHook(new Thread() {
                @Override
                public void run() {
                    // should we destroy the forked process, possibly forcibly?
                    // currently it closes itself if this process dies
                    // process.destroy();
                }
            });

            exit = process.waitFor();

        } catch (IllegalArgumentException e) {
            System.err.println(e.toString());

        } catch (Throwable t) {
            t.printStackTrace();
        }

        cleanTempFolder();

        System.exit(exit);
    }
    
    private static void cleanTempFolder() {
        if (subProcessTempFolder != null && subProcessTempFolder.isDirectory()) {
            for (File file : subProcessTempFolder.listFiles()) {
                if (!file.getName().equals("index")) {
                    IOUtil.deleteDirectory(file);
                }
            }
            if (!new File(subProcessTempFolder, "index").exists()) {
                subProcessTempFolder.delete();
            }
        }
    }

    /**
     * Called when loadConfigurables is done, inside run. Allow subclasses do custom
     * actions at this execution point.
     */
    protected void configLoaded() {
    }
    
    private static List<String> getCustomJVMArgs(){
        List<String> args = new ArrayList<>(Arrays.asList("-XX:+IgnoreUnrecognizedVMOptions",
                "-XX:+HeapDumpOnOutOfMemoryError"));
        args.addAll(JvmFlags.all());
        return args;
    }

    private static List<String> getCurrentJVMArgs() {
        RuntimeMXBean bean = ManagementFactory.getRuntimeMXBean();
        List<String> args = new ArrayList<>();
        for (String arg : bean.getInputArguments()) {
            if (arg.startsWith("-Xms") || arg.startsWith("-Xmx")) {
                throw new IllegalArgumentException(
                        "Please use -Xms/-Xmx arguments after iped.jar not after java command, since processing will occur in a forked process using those params.");
            }
            if ((arg.startsWith("-Xrunjdwp") || arg.startsWith("-agentlib:jdwp")) && arg.contains("server=y")) {
                // workaround as discussed in PR #1119
                Matcher matcher = Pattern.compile("address=(\\d+)").matcher(arg);
                if (matcher.find()) {
                    String match = matcher.group(0);
                    Integer port = Integer.valueOf(matcher.group(1));
                    arg = arg.replace(match, "address=" + (++port));
                }
            }
            args.add(arg);
        }
        return args;
    }

    /**
     * Decodes the system properties passed encoded by getTempDirArgs(). Called first
     * by the main method of the child process.
     */
    public static void decodeChildSystemProperties() {
        ChildProcessArgs.decodeSystemProperties(LocalConfig.SYS_PROP_IPED_TEMP, "java.io.basetmpdir");
    }

    /**
     * Creates the temp folder of the child process and returns the JVM arguments
     * that make it its java.io.tmpdir. It must be given at JVM startup: since
     * Java 21 the JVM reads java.io.tmpdir only at startup, changing it later
     * does not change where File.createTempFile() creates its files.
     * <p>
     * If the path has characters the command line would replace by '?' (see
     * {@link ChildProcessArgs}), java.io.tmpdir is set through the TMP and TEMP
     * environment variables of the child instead, from which the JVM computes it
     * on Windows, and the other properties are passed encoded.
     */
    private static List<String> getTempDirArgs(Map<String, String> childEnv) throws IOException {
        UTF8Properties localConfig = new UTF8Properties();
        File localConfigFile = new File(Configuration.getInstance().appRoot, LocalConfig.CONFIG_FILE);
        if (localConfigFile.exists()) {
            localConfig.load(localConfigFile);
        }
        File ipedTemp = LocalConfig.createIpedTemp(LocalConfig.getConfiguredTemp(localConfig, null));
        if (!ipedTemp.isDirectory()) {
            return new ArrayList<>();
        }
        // cleaned when the child process ends, even if it never reports its temp folder
        subProcessTempFolder = ipedTemp;
        String tempPath = ipedTemp.getAbsolutePath();
        List<String> args = new ArrayList<>(ChildProcessArgs.tempDirArgs(tempPath, childEnv));
        // decoded by the child, see ChildProcessArgs.decodeSystemProperties()
        args.add(ChildProcessArgs.systemPropertyArg(LocalConfig.SYS_PROP_IPED_TEMP, tempPath));
        args.add(ChildProcessArgs.systemPropertyArg("java.io.basetmpdir", System.getProperty("java.io.basetmpdir")));
        return args;
    }

    private static List<String> getSystemProperties() {
        List<String> props = new ArrayList<>();
        for (Entry<Object, Object> e : System.getProperties().entrySet()) {
            String key = e.getKey().toString();
            // java.io.tmpdir and java.io.basetmpdir are set by getTempDirArgs(),
            // stdout.encoding and stderr.encoding are set to CHILD_OUTPUT_CHARSET
            if (!key.equals("java.class.path") && !key.equals("sun.boot.library.path")
                    && !key.equals("java.io.tmpdir") && !key.equals("java.io.basetmpdir")
                    && !key.equals("stdout.encoding") && !key.equals("stderr.encoding")) {
                String value = e.getValue().toString();
                if (!ChildProcessArgs.canPassOnCommandLine(key + value)) {
                    // would reach the child with characters replaced by '?'. JVM provided properties like
                    // user.dir are computed correctly by the child itself.
                    continue;
                }
                props.add("-D" + key + "=" + value.replace("\"", "\\\""));
            }
        }
        return props;
    }

    private static String fillClassPathWithLibreOfficeJars(Main iped, String classpath, boolean isNogui)
            throws URISyntaxException, IOException {
        System.setProperty(IOfficeApplication.NOA_NATIVE_LIB_PATH,
                new File(iped.getRootPath(), "lib/nativeview").getAbsolutePath());
        LibreOfficeFinder loFinder = new LibreOfficeFinder(new File(iped.getRootPath()));
        if (loFinder.getLOPath(isNogui) != null) {
            List<File> jars = new ArrayList<>();
            UNOLibFinder.addUNOJars(loFinder.getLOPath(isNogui), jars);
            for (File jar : jars) {
                classpath += separator + jar.getCanonicalPath();
            }
        }
        return classpath;
    }

    private static void redirectStream(InputStream is, Charset isCharset, OutputStream os) {
        Thread t = new Thread() {
            public void run() {
                try {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(is, isCharset));
                    // Write through the PrintStream itself (e.g. System.out), so its encoding is used
                    // (the console encoding on Windows), instead of wrapping it with another charset.
                    PrintStream writer = os instanceof PrintStream ? (PrintStream) os
                            : new PrintStream(os, true, CharsetUtil.NATIVE);
                    String line = null;
                    while ((line = reader.readLine()) != null) {
                        // always swallow this line, the folder may already be known from getTempDirArgs()
                        if (line.startsWith(SUB_PROCESS_TEMP_FOLDER)) {
                            subProcessTempFolder = new File(line.substring(SUB_PROCESS_TEMP_FOLDER.length()));
                        } else if (!line.equals(INCUBATOR_MODULE_WARNING)) {
                            writer.println(line);
                        }
                    }
                } catch (Exception e) {
                    // ignore
                }
            }
        };
        t.setDaemon(true);
        t.start();
    }

}
