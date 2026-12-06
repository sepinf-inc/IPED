package iped.app.ui.utils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.SystemUtils;

import iped.utils.UTF8Properties;

public class UiScale {

    public static final String AUTO = "auto";
    private static final File file = new File(System.getProperty("user.home") + "/.iped", "UiScale.txt");
    private static final String key = "uiScale";
    private static final String PROPERTY = "sun.java2d.uiScale";
    private static final double DEFAULT_DPI = 96;
    private static final int XRDB_TIMEOUT_SECONDS = 2;
    private static final Pattern XFT_DPI = Pattern.compile("Xft\\.dpi:\\s*([0-9]+(\\.[0-9]+)?)\\s*");

    public static String loadUserSetting() {
        try {
            if (!file.exists()) {
                saveUserSetting(AUTO);
            } else {
                UTF8Properties prop = new UTF8Properties();
                prop.load(file);
                String value = prop.getProperty(key);
                if (value != null) {
                    value = value.trim();
                    if (!value.equalsIgnoreCase(AUTO)) {
                        double factor = Double.parseDouble(value);
                        DecimalFormat df = new DecimalFormat("0.000", DecimalFormatSymbols.getInstance(Locale.US));
                        String val = df.format(factor);
                        System.setProperty(PROPERTY, val);
                        return val;
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        applyDesktopScale();
        return AUTO;
    }

    /**
     * On Linux, Java only reads the scale from GDK_SCALE, J2D_UISCALE and the GNOME
     * scaling-factor setting, not from Xft.dpi, set by KDE (and by GNOME with
     * fractional scaling) for X11 applications. So the automatic scale is taken
     * from Xft.dpi, unless the user set a scale. Java on Linux only supports
     * integer scales, the nearest one is used (e.g. 2 for 150%).
     */
    private static void applyDesktopScale() {
        if (!SystemUtils.IS_OS_LINUX || System.getProperty(PROPERTY) != null || System.getenv("GDK_SCALE") != null
                || System.getenv("J2D_UISCALE") != null || System.getenv("DISPLAY") == null) {
            return;
        }
        Double dpi = getXftDpi();
        if (dpi != null) {
            long scale = getScale(dpi);
            if (scale > 1) {
                System.setProperty(PROPERTY, Long.toString(scale));
            }
        }
    }

    static long getScale(double xftDpi) {
        return Math.max(1, Math.round(xftDpi / DEFAULT_DPI));
    }

    private static Double getXftDpi() {
        try {
            Process process = new ProcessBuilder("xrdb", "-query").redirectErrorStream(true).start();
            List<String> lines;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                lines = reader.lines().collect(Collectors.toList());
            }
            if (!process.waitFor(XRDB_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return parseXftDpi(lines);
        } catch (IOException e) {
            // xrdb not installed
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static Double parseXftDpi(List<String> xResources) {
        for (String line : xResources) {
            Matcher matcher = XFT_DPI.matcher(line);
            if (matcher.matches()) {
                double dpi = Double.parseDouble(matcher.group(1));
                return dpi > 0 ? dpi : null;
            }
        }
        return null;
    }

    public static void saveUserSetting(String value) {
        try {
            Files.deleteIfExists(file.toPath());
            if (file.getParentFile() != null && !file.getParentFile().exists())
                file.getParentFile().mkdirs();
            // Create a file with the default setting
            List<String> l = new ArrayList<String>();
            l.add("# Sets the user interface scaling factor.");
            l.add("# \"" + AUTO + "\" to use the default automatic scaling based on the screen resolution,");
            l.add("# or on Linux the scale of the desktop (Xft.dpi), rounded to an integer.");
            l.add("# Use a float point value to set a fixed scale, e.g. " + key + " = 1.5");
            l.add(key + " = " + value);
            Files.write(file.toPath(), l, StandardOpenOption.CREATE_NEW);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
