package iped.app.ui;

import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.bootstrap.Bootstrap;
import iped.app.bootstrap.UnicodeArgs;
import iped.app.config.LogConfiguration;
import iped.app.ui.splash.StartUpControlClient;
import iped.app.ui.utils.UiLanguage;
import iped.app.ui.utils.UiScale;
import iped.engine.Version;
import iped.engine.config.AnalysisConfig;
import iped.engine.config.Configuration;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.LocaleConfig;
import iped.engine.core.Manager;
import iped.engine.util.Util;
import iped.io.URLUtil;
import iped.localization.LocaleResolver;
import iped.utils.ChildProcessArgs;
import iped.utils.IOUtil;

public class AppMain {

    private static final String appLogFileName = "IPED-SearchApp.log"; //$NON-NLS-1$
    private static StartUpControlClient startUpControlClient;

    /**
     * Folder in user home where the bundled JRE is copied on Windows, named after
     * its version and build, like ".iped/jre-25.0.5.1+5". It must match the JRE
     * search path of iped.exe and IPED-SearchApp.exe (see bundled.jre.release in
     * iped-app/pom.xml).
     *
     * @param runtimeVersion
     *            the java.runtime.version of the JRE, like "25.0.5.1+5-LTS"
     */
    public static String getHomeJreFolder(String runtimeVersion) {
        return ".iped/jre-" + getJreRelease(runtimeVersion);
    }

    /**
     * @return the version and build of a runtime version, without the optional
     *         information after the build: "25.0.5.1+5" for "25.0.5.1+5-LTS"
     */
    static String getJreRelease(String runtimeVersion) {
        int plus = runtimeVersion.indexOf('+');
        if (plus == -1) {
            return runtimeVersion;
        }
        int end = plus + 1;
        while (end < runtimeVersion.length() && Character.isDigit(runtimeVersion.charAt(end))) {
            end++;
        }
        return runtimeVersion.substring(0, end);
    }

    /**
     * @return JAVA_RUNTIME_VERSION from the release file of the JRE, or null if not
     *         found
     */
    private static String getJreVersion(File jreHome) {
        try {
            for (String line : Files.readAllLines(new File(jreHome, "release").toPath(), StandardCharsets.UTF_8)) {
                if (line.startsWith("JAVA_RUNTIME_VERSION=")) {
                    return line.substring("JAVA_RUNTIME_VERSION=".length()).replace("\"", "").trim();
                }
            }
        } catch (IOException e) {
            LoggerFactory.getLogger(AppMain.class).warn("Could not read bundled JRE version: {}", e.toString());
        }
        return null;
    }

    /**
     * Font configuration shipped in the bundled JRE, adding fonts present in
     * Windows 10/11 to the fallback list, so Swing displays all scripts.
     */
    private static final String FONT_CONFIG_FILE = "lib/fontconfig.properties";

    File casePath;

    // configure to debug the analysis UI with some case
    File testPath = null;// = new File("E:\\teste\\case-to-debug");

    boolean isMultiCase = false;
    boolean nolog = false;
    File casesPathFile = null;
    File libDir;

    public static void main(String[] args) {
        // BootstrapUI passes arguments and properties with characters the launcher would lose encoded
        Bootstrap.decodeChildSystemProperties();
        args = UnicodeArgs.recoverWindowsArgs(args, Collections.singleton(AppMain.class.getName()));
        args = ChildProcessArgs.decodeArgs(args);

        // The language chosen by the user must be applied before any localized text is loaded
        applyUserLanguage();

        // Start up control client should be is created as soon as possible
        // and only when main is called (not when AppMain is instantiated directly).
        startUpControlClient = new StartUpControlClient();
        startUpControlClient.start();

        // Set the UiScale (must be before any UI-related code).
        UiScale.loadUserSetting();

        checkJavaVersion();
        AppMain appMain = new AppMain();
        try {
            appMain.detectCasePath();
            appMain.start(args);

        } catch (Exception e) {
            e.printStackTrace();
            showError(e);
        }
    }

    /**
     * Applies the language chosen by the user in the interface, if any. It is kept
     * by LocaleConfig when the configuration is loaded.
     */
    private static void applyUserLanguage() {
        Locale userLocale = UiLanguage.loadUserSetting();
        if (userLocale != null) {
            System.setProperty(LocaleConfig.USER_LOCALE_SYS_PROP, userLocale.toLanguageTag());
            LocaleResolver.setLocale(userLocale);
        }
    }

    private static void checkJavaVersion() {
        try {
            if (System.getProperty("iped.javaVersionChecked") != null) //$NON-NLS-1$
                return;

            SwingUtilities.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    String warn = Util.getJavaVersionWarn();
                    if (warn != null) {
                        JOptionPane.showMessageDialog(null, warn, Messages.getString("AppMain.warn.Title"), //$NON-NLS-1$
                                JOptionPane.WARNING_MESSAGE);
                    }
                    Messages.resetLocale();
                }
            });
            System.setProperty("iped.javaVersionChecked", "true"); //$NON-NLS-1$

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void start(String[] args) {
        start(casePath, null, args);
    }

    private void detectCasePath() throws URISyntaxException {
        if (testPath != null) {
            casePath = testPath;
            libDir = new File(casePath + "/iped/lib");
            return;
        }

        libDir = detectLibDir();
        casePath = libDir.getParentFile().getParentFile();

        if (!new File(casePath, "iped").exists()) //$NON-NLS-1$
            casePath = null;
    }

    private File detectLibDir() throws URISyntaxException {
        URL url = URLUtil.getURL(AppMain.class);
        File jarFile = null;
        if (url.toURI().getAuthority() == null)
            jarFile = new File(url.toURI());
        else
            jarFile = new File(url.toURI().getSchemeSpecificPart());

        return jarFile.getParentFile();
    }

    private void loadArgs(String[] args) {
        if (args == null)
            return;

        boolean skipNext = false;
        for (int i = 0; i < args.length; i++) {
            if (skipNext) {
                skipNext = false;
                continue;
            }
            if (args[i].equals("--nologfile")) { //$NON-NLS-1$
                nolog = true;
            } else if (args[i].equals("-multicases")) { //$NON-NLS-1$
                isMultiCase = true;
                casesPathFile = new File(args[i + 1]).getAbsoluteFile();
                skipNext = true;

                if (!casesPathFile.exists()) {
                    System.out.println(Messages.getString("AppMain.NoCasesFile") + args[1]); //$NON-NLS-1$
                    System.exit(1);
                }
            } else {
                throw new IllegalArgumentException("Unknown option " + args[i]); //$NON-NLS-1$
            }
        }
    }

    public void start(File casePath, Manager processingManager, String[] args) {

        try {
            loadArgs(args);

            if (casesPathFile == null)
                casesPathFile = casePath;

            File logParent = casesPathFile;
            if (isMultiCase && casesPathFile.isFile())
                logParent = casesPathFile.getParentFile();

            File logFile = new File(logParent, appLogFileName).getCanonicalFile();
            if ((logFile.exists() && !IOUtil.canWrite(logFile)) || !IOUtil.canCreateFile(logFile.getParentFile())) {
                logFile = new File(System.getProperty("java.io.tmpdir"), appLogFileName);
            }

            if (libDir == null)
                libDir = detectLibDir();

            LogConfiguration logConfiguration = null;
            PrintStream SystemOut = System.out; // this is redirected by LogConfiguration

            if (processingManager == null) {
                logConfiguration = new LogConfiguration(libDir.getParentFile().getAbsolutePath(), logFile);
                logConfiguration.configureLogParameters(nolog);

                Logger LOGGER = LoggerFactory.getLogger(AppMain.class);
                LOGGER.info(Version.APP_FULL_NAME);
                LOGGER.info("   Java Version: " + System.getProperty("java.version"));
                LOGGER.info("   Java Home: " + System.getProperty("java.home"));
                LOGGER.info("   Java VM Name: " + System.getProperty("java.vm.name"));

                Configuration.getInstance().loadIpedRoot();
            }

            Configuration.getInstance().loadConfigurables(libDir.getParentFile().getAbsolutePath(), true);

            SystemOut.println(Bootstrap.SUB_PROCESS_TEMP_FOLDER + System.getProperty("java.io.tmpdir"));

            App.get().init(logConfiguration, isMultiCase, casesPathFile, processingManager, libDir.getAbsolutePath());

            if (startUpControlClient != null) {
                startUpControlClient.finish();
                startUpControlClient = null;
            }

            if (!App.get().isVisible()) {
                if (processingManager != null) {
                    return;
                } else {
                    System.exit(1);
                }
            }

            UICaseDataLoader init = new UICaseDataLoader(processingManager);
            init.execute();

            copyBundledJREToHome(casePath);

        } catch (Exception e) {
            e.printStackTrace();
            showError(e);
        }

    }

    private static void showError(Exception e) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (PrintStream ps = new PrintStream(baos, true, StandardCharsets.UTF_8)) {
            e.printStackTrace(ps);
        }
        JOptionPane.showMessageDialog(null, "Error: " + new String(baos.toByteArray(), StandardCharsets.UTF_8),
                Messages.getString("AppLazyInitializer.errorTitle"), JOptionPane.ERROR_MESSAGE); //$NON-NLS-1$
    }

    private void copyBundledJREToHome(File casePath) {
        // Check if OS is Windows
        String os = System.getProperty("os.name");
        if (os == null || !os.toLowerCase().startsWith("windows")) {
            return;
        }

        // Check if user home is valid
        File userHome = new File(System.getProperty("user.home"));
        if (userHome == null || !userHome.exists() || !userHome.isDirectory()) {
            return;
        }

        // Check if bundled JRE should be copied to user home
        AnalysisConfig analysisConfig = ConfigurationManager.get().findObject(AnalysisConfig.class);
        if (!analysisConfig.getCopyJREToUserHome()) {
            return;
        }

        // Check if the bundled JRE is present
        File bundledJrePath = new File(casePath, "iped/jre");
        if (bundledJrePath == null || !bundledJrePath.exists() || !bundledJrePath.isDirectory()) {
            return;
        }

        // Check if java executable is present (at least bundled JRE is not empty)
        File bundledJava = new File(bundledJrePath, "bin/java.exe");
        if (bundledJava == null || !bundledJava.exists() || !bundledJava.isFile()) {
            return;
        }

        String jreVersion = getJreVersion(bundledJrePath);
        if (jreVersion == null || jreVersion.isEmpty()) {
            return;
        }

        // Check if JRE is already present in user home
        File userJrePath = new File(userHome, getHomeJreFolder(jreVersion));
        File userJava = new File(userJrePath, "bin/java.exe");
        if (userJava != null && userJava.exists()) {
            // copies made by older versions lack the font fallback configuration
            syncJreFile(bundledJrePath, userJrePath, FONT_CONFIG_FILE);
            return;
        }

        // Start a thread to copy in the background
        Thread thread = new Thread() {
            public void run() {
                try {
                    File userTmpJrePath = new File(userHome, getHomeJreFolder(jreVersion) + "-tmp");
                    if (userTmpJrePath.exists()) {
                        IOUtil.deleteDirectory(userTmpJrePath, false);
                    }
                    IOUtil.copyDirectory(bundledJrePath, userTmpJrePath, true);
                    if (userJrePath.exists()) {
                        IOUtil.deleteDirectory(userJrePath, false);
                    }
                    userTmpJrePath.renameTo(userJrePath);

                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        };
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Updates the font configuration of the JRE copy in the user home when this JVM
     * runs from it. iped.exe and IPED-SearchApp.exe prefer that copy to the bundled
     * JRE, and a copy made by an older version lacks the font fallback list. A JVM
     * reads that file when it first uses a font, so the update at the end of
     * start() only takes effect in the next session: Bootstrap calls this before it
     * draws on the splash screen and starts the child JVM.
     */
    public static void syncUserJreFontConfig(File bundledJrePath, File javaHome) {
        try {
            if (!new File(bundledJrePath, FONT_CONFIG_FILE).isFile()) {
                return;
            }
            String jreVersion = getJreVersion(bundledJrePath);
            if (jreVersion == null || jreVersion.isEmpty()) {
                return;
            }
            // the same folder copyBundledJREToHome() creates and the launchers look for
            File userJrePath = new File(System.getProperty("user.home"), getHomeJreFolder(jreVersion));
            if (userJrePath.isDirectory() && javaHome.isDirectory()
                    && Files.isSameFile(userJrePath.toPath(), javaHome.toPath())) {
                syncJreFile(bundledJrePath, userJrePath, FONT_CONFIG_FILE);
            }
        } catch (Exception e) {
            LoggerFactory.getLogger(AppMain.class).warn("Could not check the user JRE copy: {}", e.toString());
        }
    }

    /**
     * Copies a file from the bundled JRE to the user JRE copy if missing or
     * different.
     */
    private static void syncJreFile(File bundledJrePath, File userJrePath, String relativePath) {
        try {
            File source = new File(bundledJrePath, relativePath);
            File target = new File(userJrePath, relativePath);
            if (source.isFile() && (!target.isFile()
                    || !Arrays.equals(Files.readAllBytes(source.toPath()), Files.readAllBytes(target.toPath())))) {
                Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            LoggerFactory.getLogger(AppMain.class).warn("Could not update {} in user JRE copy: {}", relativePath,
                    e.toString());
        }
    }
}
