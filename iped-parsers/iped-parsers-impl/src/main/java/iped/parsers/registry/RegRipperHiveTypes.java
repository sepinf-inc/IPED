package iped.parsers.registry;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The type of a hive for RegRipper, chosen deterministically.
 *
 * RegRipper may guess more than one type for a hive: the name stored in the
 * hive and the types that its keys look like. The DEFAULT hive is guessed as
 * "default" and "ntuser". With "rip -a", RegRipper takes one of them in the
 * (random) order of a Perl hash: when it takes "default", no plugin runs and
 * the report is empty. Here the type with a folder of profiles is preferred,
 * and the plugins of that type are run from a profile file, as "rip -a" would.
 */
class RegRipperHiveTypes {

    static final String ALL_PLUGINS_FOLDER = "iped-all";

    private static final Pattern HIVE_PATTERN = Pattern.compile("['\"]?hive['\"]?\\s*=>\\s*(\"([^\"]*)\"|'([^']*)')");

    private static final Map<String, String> profiles = new ConcurrentHashMap<>();

    /**
     * @param guesses
     *            the lines printed by "rip -g"
     * @return the type to use, or null if there is none
     */
    static String chooseType(List<String> guesses, File pluginsDir) {
        List<String> types = new ArrayList<>();
        for (String guess : guesses) {
            guess = guess.strip().toLowerCase(Locale.ROOT);
            if (!guess.isEmpty() && !types.contains(guess)) {
                types.add(guess);
            }
        }
        Collections.sort(types);
        for (String type : types) {
            if (new File(pluginsDir, "profiles/" + type).isDirectory()) {
                return type;
            }
        }
        return types.isEmpty() ? null : types.get(0);
    }

    /**
     * The plugins that "rip -a" runs for a type of hive: those that declare it,
     * except the timeline ones, by name.
     */
    static List<String> getPlugins(File pluginsDir, String type) throws IOException {
        List<String> plugins = new ArrayList<>();
        File[] files = pluginsDir.listFiles((dir, name) -> name.endsWith(".pl"));
        if (files == null) {
            return plugins;
        }
        for (File file : files) {
            String name = file.getName().split("\\.", 2)[0];
            if (name.endsWith("tln")) {
                continue;
            }
            Matcher matcher = HIVE_PATTERN.matcher(Files.readString(file.toPath(), StandardCharsets.ISO_8859_1));
            if (!matcher.find()) {
                continue;
            }
            String hives = matcher.group(2) != null ? matcher.group(2).replace("\\", "") : matcher.group(3);
            for (String hive : hives.split(",")) {
                hive = hive.toLowerCase(Locale.ROOT).replaceFirst("\\.dat$", "").replaceFirst("^\\s+", "");
                if (hive.equals(type)) {
                    plugins.add(name);
                    break;
                }
            }
        }
        Collections.sort(plugins);
        return plugins;
    }

    /**
     * @return the profile with all plugins of the type, relative to the folder of
     *         plugins as "rip -f" takes it, or null if it can not be created
     */
    static String getAllPluginsProfile(File pluginsDir, String type) {
        String profile = ALL_PLUGINS_FOLDER + "/" + type;
        String key = pluginsDir.getAbsolutePath() + File.pathSeparator + type;
        if (profiles.containsKey(key)) {
            return profiles.get(key);
        }
        try {
            List<String> plugins = getPlugins(pluginsDir, type);
            if (plugins.isEmpty()) {
                return null;
            }
            Path path = new File(pluginsDir, profile).toPath();
            Files.createDirectories(path.getParent());
            Path tmp = Files.createTempFile(path.getParent(), type, ".tmp");
            Files.write(tmp, plugins, StandardCharsets.UTF_8);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            profiles.put(key, profile);
            return profile;

        } catch (IOException e) {
            return null;
        }
    }

}
