package iped.utils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class EmojiUtil {
    private static final Map<String, String> base64ImagesPerCode = new HashMap<String, String>();
    private static final Map<Integer, Character> specialCharsReplacement = new HashMap<Integer, Character>();

    // Maximum number of code points (excluding the first one) of the available emoji sequences
    private static int maxSequenceExtraCodePoints;

    static {
        initEmojiImages();
        initSpecialChars();
    }

    public static String clean(String s, char replacement) {
        int len = s.length();
        boolean found = false;
        for (int i = 0; i < len;) {
            int c = s.codePointAt(i);
            if (c > 0x2000) {
                found = true;
                break;
            }
            i += Character.charCount(c);
        }
        if (!found) {
            return s;
        }
        StringBuilder ret = new StringBuilder();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len;) {
            int c = s.codePointAt(i);
            if (c > 0x2000) {
                Character rep = specialCharsReplacement.get(c);
                if (rep != null) {
                    i += Character.charCount(c);
                    ret.append(rep);
                    continue;
                }
                sb.delete(0, sb.length());
                sb.append(format(c));
                if (base64ImagesPerCode.containsKey(sb.toString())) {
                    i += Character.charCount(c);
                    int skip = i;
                    int j = i;
                    int cnt = 0;
                    while (j < len && cnt < maxSequenceExtraCodePoints) {
                        int next = s.codePointAt(j);
                        j += Character.charCount(next);
                        if (isVariationSelector(next)) {
                            // Variation selectors are not part of the image names
                            continue;
                        }
                        cnt++;
                        sb.append('_').append(format(next));
                        if (base64ImagesPerCode.containsKey(sb.toString())) {
                            skip = j;
                        }
                    }
                    ret.append(replacement);
                    i = skip;
                    if (i < len) {
                        int next = s.codePointAt(i);
                        if (isVariationSelector(next)) {
                            i += Character.charCount(next);
                        }
                    }
                    continue;
                }
                if (!Character.isLetterOrDigit(c)) {
                    i += Character.charCount(c);
                    ret.append(replacement);
                    continue;
                }
            }
            ret.append(s.charAt(i));
            i++;
        }
        return ret.toString();
    }

    public static String replaceByImages(String inStr) {
        byte[] inBytes = inStr.getBytes(StandardCharsets.UTF_8);
        byte[] outBytes = replaceByImages(inBytes);
        return new String(outBytes, StandardCharsets.UTF_8);
    }

    public static byte[] replaceByImages(byte[] inBytes) {
        BufferedReader in = null;
        try {
            in = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(inBytes), StandardCharsets.UTF_8));
            in.mark(inBytes.length);
            String s = null;
            Set<String> usedEmojis = new HashSet<String>();
            Map<Integer, String> replacedLines = new HashMap<Integer, String>();
            int idx = 0;
            boolean insidePrev = false;
            while ((s = in.readLine()) != null) {
                final int len = s.length();
                boolean found = false;
                boolean inside = insidePrev;
                for (int i = 0; i < len;) {
                    int c = s.codePointAt(i);
                    if (c == '<') {
                        inside = true;
                    } else if (c == '>') {
                        inside = false;
                    } else if (!inside && c > 0x2000 && base64ImagesPerCode.containsKey(format(c))) {
                        found = true;
                        break;
                    }
                    i += Character.charCount(c);
                }
                if (found) {
                    StringBuilder line = new StringBuilder();
                    StringBuilder sb = new StringBuilder();
                    String key = "";
                    inside = insidePrev;
                    for (int i = 0; i < len;) {
                        int c = s.codePointAt(i);
                        if (c == '<') {
                            inside = true;
                        } else if (c == '>') {
                            inside = false;
                        } else if (!inside && c > 0x2000) {
                            sb.delete(0, sb.length());
                            sb.append(format(c));
                            if (base64ImagesPerCode.containsKey(sb.toString())) {
                                key = sb.toString();
                                i += Character.charCount(c);
                                int skip = i;
                                int j = i;
                                int cnt = 0;
                                while (j < len && cnt < maxSequenceExtraCodePoints) {
                                    int next = s.codePointAt(j);
                                    j += Character.charCount(next);
                                    if (isVariationSelector(next)) {
                                        // Variation selectors are not part of the image names
                                        continue;
                                    }
                                    cnt++;
                                    sb.append('_').append(format(next));
                                    if (base64ImagesPerCode.containsKey(sb.toString())) {
                                        key = sb.toString();
                                        skip = j;
                                    }
                                }
                                line.append("<i class=\"mj e").append(key).append("\"></i>");
                                usedEmojis.add(key);
                                i = skip;
                                if (i < len) {
                                    int next = s.codePointAt(i);
                                    if (isVariationSelector(next)) {
                                        i += Character.charCount(next);
                                    }
                                }
                                continue;
                            }
                        }
                        line.append(s.charAt(i));
                        i++;
                    }
                    replacedLines.put(idx, line.toString());
                }
                insidePrev = inside;
                idx++;
            }
            if (!replacedLines.isEmpty()) {
                in.reset();
                ByteArrayOutputStream outBytes = new ByteArrayOutputStream(inBytes.length + inBytes.length / 4);
                PrintWriter out = new PrintWriter(new OutputStreamWriter(outBytes, StandardCharsets.UTF_8));
                boolean styleFound = false;
                boolean bodyFound = false;
                idx = 0;
                while ((s = in.readLine()) != null) {
                    if (!styleFound) {
                        out.println(s);
                        if (s.indexOf("<style>") >= 0) {
                            styleFound = true;
                            out.println("i.mj{display:inline-block;width:18px;height:18px;margin:0 1px;vertical-align:middle;background-size:18px 18px;background-repeat:no-repeat;background-position:center;-webkit-print-color-adjust:exact;print-color-adjust:exact;}");
                            for (String c : usedEmojis) {
                                out.print("i.e");
                                out.print(c);
                                out.print("{background-image:url('data:image/png;base64,");
                                out.print(base64ImagesPerCode.get(c));
                                out.println("');}");
                            }
                        }
                    } else if (!bodyFound) {
                        out.println(s);
                        if (s.indexOf("<body") >= 0) {
                            bodyFound = true;
                        }
                    } else {
                        String line = replacedLines.get(idx);
                        out.println(line == null ? s : line);
                    }
                    idx++;
                }
                out.flush();
                return outBytes.toByteArray();
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            IOUtil.closeQuietly(in);
        }
        return inBytes;
    }

    private static boolean isVariationSelector(int c) {
        return c == 0xFE0E || c == 0xFE0F;
    }

    private static final String format(int c) {
        return String.format("%04x", c);
    }

    private static final void initEmojiImages() {
        try {
            String path = "iped/utils/emoji/";
            CodeSource src = EmojiUtil.class.getProtectionDomain().getCodeSource();
            if (src != null) {
                List<String> names = new ArrayList<String>();
                URL location = src.getLocation();
                File dir = "file".equals(location.getProtocol()) ? new File(location.toURI()) : null;
                if (dir != null && dir.isDirectory()) {
                    // Classes not packed in a jar (e.g. when running unit tests)
                    File[] files = new File(dir, path).listFiles();
                    if (files != null) {
                        for (File file : files) {
                            names.add(path + file.getName());
                        }
                    }
                } else {
                    try (ZipInputStream zip = new ZipInputStream(location.openStream())) {
                        ZipEntry e;
                        while ((e = zip.getNextEntry()) != null) {
                            names.add(e.getName());
                        }
                    }
                }
                for (String name : names) {
                    if (name.startsWith(path)) {
                        int pos = name.indexOf(".png");
                        if (pos > 0) {
                            String code = name.substring(path.length(), pos);
                            byte[] bytes = EmojiUtil.class.getResourceAsStream("/" + name).readAllBytes();
                            String base64 = Base64.getEncoder().encodeToString(bytes);
                            base64ImagesPerCode.put(code, base64);
                            int extra = code.split("_").length - 1;
                            if (extra > maxSequenceExtraCodePoints) {
                                maxSequenceExtraCodePoints = extra;
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void initSpecialChars() {
        char c = 'A';
        for (int i = 0x1D400; i <= 0x1D6A3; i++) {
            specialCharsReplacement.put(i, c);
            c = c == 'Z' ? 'a' : c == 'z' ? 'A' : (char) (c + 1);
        }
        c = '0';
        for (int i = 0x1D7CE; i <= 0x1D7FF; i++) {
            specialCharsReplacement.put(i, c);
            c = c == '9' ? '0' : (char) (c + 1);
        }
    }
}
