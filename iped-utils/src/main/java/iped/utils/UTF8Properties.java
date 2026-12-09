package iped.utils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.Arrays;
import java.util.Properties;

/**
 * Helper class for reading properties from UTF-8 encoded files. Java's default
 * implementation only supports ISO-8859-1 for plain ("Key = Value") property
 * files.
 */
public class UTF8Properties extends Properties {

    private static final long serialVersionUID = -8198271272010610933L;

    private static final String infoMsg =  "\nThis value must be an integer!\nAccepted suffixes are K, M, G and T (powers of 1024).";

    public synchronized void load(File file) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"));
        String str = null;
        boolean first = true;
        while ((str = in.readLine()) != null) {
            if (first) {
                first = false;
                if (str.startsWith("\uFEFF")) {
                    // Ignore UTF-8 BOM
                    str = str.substring(1);
                }
            }
            if (str.isEmpty() || str.charAt(0) == '#') {
                continue;
            }
            int pos = str.indexOf('=');
            while (pos > 0 && str.charAt(pos - 1) == '\\') {
                pos = str.indexOf('=', pos + 1);
            }
            if (pos > 0) {
                String key = str.substring(0, pos).replace("\\=", "=").trim();
                String val = str.substring(pos + 1).replace("\\=", "=").trim();
                super.put(key, val);
            }
        }
        in.close();
    }

    public synchronized void store(File file) throws IOException {
        OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), "UTF-8");
        Object[] keys = this.keySet().toArray();
        Arrays.sort(keys);
        for (Object key : keys) {
            writer.write(key.toString().replace("=", "\\=") + " = " + this.get(key).toString().replace("=", "\\="));
            writer.write("\r\n");
        }
        writer.close();
    }

    public int getIntProperty(String key) {
        String val = getProperty(key);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required integer property: " + key);
        }
        try {
            return SizeParser.parseInt(val);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("Invalid integer property '" + key + "': " + val + infoMsg, e);
        }
    }

    public int getIntProperty(String key, int defaultValue) {
        String val = getProperty(key);
        if (val == null || val.isBlank()) {
            return defaultValue;
        }
        try {
            return SizeParser.parseInt(val);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("Invalid integer property '" + key + "': " + val + infoMsg, e);
        }
    }

    public int getIntProperty(String key, int defaultValue, String ignore) {
        String val = getProperty(key);
        if (val == null || val.isBlank() || val.trim().equalsIgnoreCase(ignore)) {
            return defaultValue;
        }
        try {
            return SizeParser.parseInt(val);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("Invalid integer property '" + key + "': " + val + infoMsg, e);
        }
    }

    public long getLongProperty(String key) {
        String val = getProperty(key);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required long property: " + key);
        }
        try {
            return SizeParser.parseLong(val);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("Invalid long property '" + key + "': " + val + infoMsg, e);
        }
    }

    public long getLongProperty(String key, long defaultValue) {
        String val = getProperty(key);
        if (val == null || val.isBlank()) {
            return defaultValue;
        }
        try {
            return SizeParser.parseLong(val);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("Invalid long property '" + key + "': " + val + infoMsg, e);
        }
    }

    public boolean getBooleanProperty(String key) {
        String val = getProperty(key);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required boolean property: " + key);
        }
        return Boolean.parseBoolean(val.trim());
    }

    public boolean getBooleanProperty(String key, boolean defaultValue) {
        String val = getProperty(key);
        if (val == null || val.isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(val.trim());
    }
}
