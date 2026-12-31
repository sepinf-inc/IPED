package iped.engine.task.regex;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Reader;
import java.io.Serializable;
import java.io.StringReader;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.CharUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dk.brics.automaton.Automaton;
import dk.brics.automaton.BasicOperations;
import dk.brics.automaton.DatatypesAutomatonProvider;
import dk.brics.automaton.RegExp;
import dk.brics.automaton.RunAutomaton;
import iped.configuration.Configurable;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ExportByKeywordsConfig;
import iped.engine.config.RegexTaskConfig;
import iped.engine.config.RegexTaskConfig.RegexEntry;
import iped.engine.data.Item;
import iped.engine.hashdb.HashDBDataSource;
import iped.engine.lucene.analysis.FastASCIIFoldingFilter;
import iped.engine.task.AbstractTask;
import iped.engine.task.HashTask;
import iped.engine.task.PhotoDNALookup;
import iped.engine.task.index.IndexItem;
import iped.properties.ExtraProperties;

public class RegexTask extends AbstractTask {

    public static final String REGEX_PREFIX = "Regex:"; //$NON-NLS-1$

    private static final String KEYWORDS_NAME = "KEYWORDS"; //$NON-NLS-1$

    private static final int MAX_RESULTS = 50000; // OOME protection for files with tons of hits

    /** Separators of lists that may also be part of URLs */
    private static final String LIST_SEPARATORS = ",;|";

    private static Logger logger = LoggerFactory.getLogger(RegexTask.class);

    /**
     * Not regexAutomata.cache, the file of IPED 4.3.x and older: it has another
     * format, and those versions fail to start if they find this one in its place.
     * Both may be used in the same computer.
     */
    private static final File DEFAULT_CACHE_FILE = new File(System.getProperty("user.home"),
            ".iped/regexAutomata-v2.cache");

    private final File cacheFile;

    private static List<Regex> regexList;

    private static Regex regexFull;

    private static final Set<String> ignoredKeys = new HashSet<String>();
    static {
        // Ignore these keys when reading item's properties to be searched (issue #1988)
        ignoredKeys.add(HashTask.HASH.EDONKEY.toString());
        ignoredKeys.add(HashTask.HASH.MD5.toString());
        ignoredKeys.add(HashTask.HASH.SHA1.toString());
        ignoredKeys.add(HashTask.HASH.SHA256.toString());
        ignoredKeys.add(HashTask.HASH.SHA512.toString());
        ignoredKeys.add(IndexItem.TRACK_ID);
        ignoredKeys.add(IndexItem.PARENT_TRACK_ID);
        ignoredKeys.add(IndexItem.CONTAINER_TRACK_ID);
        ignoredKeys.add(IndexItem.EVIDENCE_UUID);
        ignoredKeys.add(ExtraProperties.GLOBAL_ID);
        ignoredKeys.add(ExtraProperties.HASHDB_PREFIX + HashDBDataSource.ledMd5_512);
        ignoredKeys.add(ExtraProperties.HASHDB_PREFIX + HashDBDataSource.ledMd5_64k);
        ignoredKeys.add(ExtraProperties.HASHDB_PREFIX + HashDBDataSource.photoDna);
        ignoredKeys.add(PhotoDNALookup.PHOTO_DNA_HIT_PREFIX + HashTask.HASH.MD5.name());
        ignoredKeys.add(PhotoDNALookup.PHOTO_DNA_NEAREAST_HASH);
    }

    // One spare position at each end for the virtual word boundaries of the reader.
    private final char[] cbuf = new char[(1 << 20) + 2];

    private static RegexValidator regexValidator;

    private RegexTaskConfig regexConfig;

    public RegexTask() {
        this(DEFAULT_CACHE_FILE);
    }

    RegexTask(File cacheFile) {
        this.cacheFile = cacheFile;
    }

    static class Regex implements Serializable {

        /**
         * 
         */
        private static final long serialVersionUID = 1L;

        String name;
        int prefix, sufix;
        // only needed to build the union of all regexes, not cached nor kept after that
        transient Automaton automaton;
        RunAutomaton pattern;
        boolean ignoreCases;
        boolean leadingBoundary, trailingBoundary;

        public Regex(String name, int prefix, int sufix, boolean ignoreCases, boolean ignoreDiacritics, String regex) {
            this(name, new RegExp(regex).toAutomaton(new DatatypesAutomatonProvider()), ignoreCases, ignoreDiacritics);
            this.prefix = prefix;
            this.sufix = sufix;
        }

        public Regex(String name, Automaton automaton) {
            this(name, automaton, false, false);
        }

        public Regex(String name, Automaton aut, boolean ignoreCases, boolean ignoreDiacritics) {
            if (ignoreCases) {
                aut = ignoreCases(aut);
            }
            if (ignoreDiacritics) {
                aut = ignoreDiacritics(aut);
            }
            this.ignoreCases = ignoreCases;
            this.name = name;
            this.automaton = aut;
            this.pattern = new RunAutomaton(aut);
        }
    }

    private static Automaton ignoreCases(Automaton a) {
        Map<Character, Set<Character>> map = new HashMap<Character, Set<Character>>();
        for (char c1 = 'a'; c1 <= 'ÿ'; c1++) {
            Set<Character> ws = new HashSet<Character>();
            char c2 = Character.toUpperCase(c1);
            ws.add(c1);
            ws.add(c2);
            map.put(c1, ws);
            map.put(c2, ws);
        }
        return a.subst(map);
    }

    private static Automaton ignoreDiacritics(Automaton a) {
        Map<Character, Set<Character>> map = new HashMap<Character, Set<Character>>();
        for (char c1 = 'a'; c1 <= 'ÿ'; c1++) {
            char[] input = { c1 };
            char[] output = new char[4];
            FastASCIIFoldingFilter.foldToASCII(input, 0, output, 0, input.length);
            char c2 = output[0];
            Set<Character> ws = map.get(c2);
            if (ws == null) {
                ws = new HashSet<Character>();
            }
            ws.add(c1);
            ws.add(c2);
            map.put(c1, ws);
            map.put(c2, ws);
        }
        return a.subst(map);
    }

    @Override
    public boolean isEnabled() {
        return regexConfig.isEnabled();
    }

    public List<Configurable<?>> getConfigurables() {
        return Arrays.asList(new RegexTaskConfig());
    }

    @Override
    public void init(ConfigurationManager configurationManager) throws Exception {

        regexConfig = configurationManager.findObject(RegexTaskConfig.class);
        ExportByKeywordsConfig exportConfig = configurationManager.findObject(ExportByKeywordsConfig.class);

        if (regexConfig.isEnabled() && regexList == null) {

            logger.info("Loaded {} regexes from configuration.", regexConfig.getRegexList().size());

            if (loadCache(regexConfig, exportConfig)) {
                logger.info("Regex cache loaded from {}", cacheFile.getAbsolutePath());
            } else {
                regexList = new ArrayList<Regex>();
                for (RegexEntry e : regexConfig.getRegexList()) {
                    Regex regex = new Regex(e.getRegexName(), e.getPrefix(), e.getSuffix(), e.isIgnoreCase(), false,
                            e.getRegex());
                    regex.leadingBoundary = e.hasLeadingBoundary();
                    regex.trailingBoundary = e.hasTrailingBoundary();
                    regexList.add(regex);
                }
                int num = regexList.size();
                logger.info("Created {} automata for each regex configured.", num);

                if (exportConfig.isEnabled()) {
                    for (String keyword : exportConfig.getKeywords()) {
                        String regex = RegexTaskConfig.replace(keyword);
                        regexList.add(new Regex(KEYWORDS_NAME, 0, 0, true, true, regex));
                    }
                }
                logger.info("Created {} automata for each keyword to export configured.", regexList.size() - num);

                ArrayList<Automaton> automatonList = new ArrayList<Automaton>();
                for (Regex regex : regexList) {
                    automatonList.add(regex.automaton);
                }
                Automaton automata = BasicOperations.union(automatonList);
                regexFull = new Regex("FULL", automata); //$NON-NLS-1$
                logger.info("Created the unique automaton for all regexes.");

                // matching only uses the RunAutomaton, free the automata graphs
                for (Regex regex : regexList) {
                    regex.automaton = null;
                }
                regexFull.automaton = null;

                try {
                    writeCache(regexConfig, exportConfig);
                    logger.info("Regex cache saved to {}", cacheFile.getAbsolutePath());
                } catch (IOException | RuntimeException | StackOverflowError e) {
                    logger.warn("Could not save regex cache to {}; continuing without it", cacheFile, e);
                }
            }

            initValidators(new File(output, "scripts"));
        }

    }

    private void writeCache(RegexTaskConfig regexConfig, ExportByKeywordsConfig exportConfig) throws IOException {
        Path target = cacheFile.toPath().toAbsolutePath();
        Files.createDirectories(target.getParent());
        deleteOldTempFiles(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), "regexAutomata-", ".tmp");
        try {
            try (DataOutputStream dos = new DataOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                byte[] md5 = getMd5FromConfigs(regexConfig, exportConfig);
                byte[] list = serializeCache(regexList);
                byte[] full = serializeCache(regexFull);
                dos.write(md5);
                dos.writeInt(list.length);
                dos.write(list);
                dos.writeInt(full.length);
                dos.write(full);
            }
            // This cache is optional: if atomic replacement is unsupported, keep the old cache.
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException e) {
                logger.warn("Could not remove temporary regex cache {}", temporary, e);
            }
        }
    }

    /**
     * Deletes temporary files left by processes killed while saving the cache.
     * Recent ones are kept, as another process may be writing them.
     */
    private static void deleteOldTempFiles(Path dir) {
        long limit = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "regexAutomata-*.tmp")) {
            for (Path file : files) {
                if (Files.getLastModifiedTime(file).toMillis() < limit) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            logger.warn("Could not delete old temporary regex cache files in {}", dir, e);
        }
    }

    @SuppressWarnings("unchecked")
    private boolean loadCache(RegexTaskConfig regexConfig, ExportByKeywordsConfig exportConfig) {
        if (!cacheFile.exists()) {
            return false;
        }
        try {
            List<Regex> loadedList;
            Regex loadedFull;
            try (DataInputStream dis = new DataInputStream(
                    new BufferedInputStream(Files.newInputStream(cacheFile.toPath())))) {
                long size = Files.size(cacheFile.toPath());
                byte[] md5 = getMd5FromConfigs(regexConfig, exportConfig);
                byte[] cacheMd5 = new byte[16];
                dis.readFully(cacheMd5);
                if (!Arrays.equals(md5, cacheMd5)) {
                    return false;
                }
                // Bound both allocations by the file size, excluding the digest and length fields.
                int listLen = dis.readInt();
                if (listLen < 0 || listLen > size - 24) {
                    throw new IOException("Invalid regex list cache length: " + listLen);
                }
                byte[] list = new byte[listLen];
                dis.readFully(list);
                loadedList = (List<Regex>) deserialize(list);
                int fullLen = dis.readInt();
                if (fullLen < 0 || fullLen > size - 24 - listLen) {
                    throw new IOException("Invalid combined regex cache length: " + fullLen);
                }
                byte[] full = new byte[fullLen];
                dis.readFully(full);
                loadedFull = (Regex) deserialize(full);
                if (loadedList == null || loadedFull == null || loadedFull.pattern == null) {
                    throw new IOException("Incomplete regex cache");
                }
                for (Regex regex : loadedList) {
                    if (regex == null || regex.pattern == null) {
                        throw new IOException("Incomplete regex list cache");
                    }
                }
            }
            // Never publish half a cache if reading or deserializing the second part fails.
            regexList = loadedList;
            regexFull = loadedFull;
            return true;
        } catch (Exception | StackOverflowError e) {
            logger.warn("Could not load regex cache from {}; rebuilding it", cacheFile, e);
            return false;
        }
    }

    byte[] serializeCache(Object obj) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(obj);
        }
        return baos.toByteArray();
    }

    private static Object deserialize(byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return ois.readObject();
        }
    }

    private byte[] getMd5FromConfigs(RegexTaskConfig regexConfig, ExportByKeywordsConfig exportConfig)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(regexConfig);
            oos.writeObject(exportConfig);
        }
        return DigestUtils.md5(baos.toByteArray());
    }

    private synchronized void initValidators(File confDir) {
        if (regexValidator == null) {
            regexValidator = new RegexValidator();
            regexValidator.init(confDir);
        }
    }

    @Override
    public void finish() throws Exception {
        regexFull = null;
        regexList = null;
    }

    protected void process(IItem item) throws Exception {

        Item evidence = (Item) item;

        if (evidence.getTextCache() == null || !evidence.isToAddToCase())
            return;

        try (Reader reader = evidence.getTextReader()) {
            processRegex(evidence, reader);
        }

        processRegex(evidence, new StringReader(evidence.getName()));
        
        processRegex(evidence, getExtraAttributeReader(evidence));
    }

    private Reader getExtraAttributeReader(IItem item) {
        StringBuilder sb = new StringBuilder();
        for (String key : item.getExtraAttributeMap().keySet().toArray(new String[0])) {
            if (!key.startsWith(REGEX_PREFIX) && !ignoredKeys.contains(key)) {
                Object val = item.getExtraAttribute(key);
                sb.append(key).append(": ").append(val.toString()).append('\n');
            }
        }
        return new StringReader(sb.toString());
    }

    private static final int NEED_MORE = -2;

    // A virtual character may only satisfy an actual \\b, never e.g. the optional
    // character after a phone, a wildcard, a keyword or a configured literal prefix.
    private static boolean matches(Regex regex, String match, boolean left, boolean right) {
        return (!left || regex.leadingBoundary) && (!right || regex.trailingBoundary) && regex.pattern.run(match);
    }

    private static boolean hasBoundaryMatch(String match, boolean left, boolean right) {
        for (Regex regex : regexList) {
            if (matches(regex, match, left, right)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Longest match at start. A live automaton at the end of a block can still
     * extend even if a shorter match has already been accepted.
     */
    private int findMatchEnd(int start, int length, boolean eof, boolean canRefill, boolean left) {
        RunAutomaton pattern = regexFull.pattern;
        int state = pattern.getInitialState();
        int end = pattern.isAccept(state) ? start : -1;
        for (int i = start; i < length; i++) {
            state = pattern.step(state, cbuf[i]);
            if (state == -1) {
                return end;
            }
            if (pattern.isAccept(state)) {
                end = i + 1;
            }
        }
        if (!eof) {
            return canRefill ? NEED_MORE : end;
        }
        // Only the true end of the input can supply a missing trailing boundary.
        int last = pattern.step(state, cbuf[length]);
        if (last != -1 && pattern.isAccept(last)
                && hasBoundaryMatch(new String(cbuf, start, length + 1 - start), left, true)) {
            return length + 1;
        }
        return end;
    }

    /**
     * Returns how many characters at the end of a match may also be the beginning
     * of the next one: the suffix, which is not part of the hit, or an optional
     * last character that is not an ASCII letter or digit (as \b only handles
     * them), e.g. the separator after a phone.
     */
    private static int getSharedLength(Regex regex, String match) {
        if (regex.sufix > 0 || match.isEmpty()) {
            return regex.sufix;
        }
        int last = match.length() - 1;
        return !CharUtils.isAsciiAlphanumeric(match.charAt(last)) && regex.pattern.run(match.substring(0, last)) ? 1
                : 0;
    }

    /**
     * Returns the index of the first of the given separators, or -1 if there is
     * none.
     */
    private static int findSeparator(char[] text, int start, int end, String separators) {
        for (int i = start; i < end; i++) {
            if (separators.indexOf(text[i]) != -1) {
                return i;
            }
        }
        return -1;
    }

    private String getHit(Regex regex, String match) {
        String hit = match.substring(regex.prefix, match.length() - regex.sufix);
        return regex.ignoreCases && regexConfig.isConvertMatchesToLowerCase() ? hit.toLowerCase() : hit;
    }

    private boolean isValid(String match, boolean left, boolean right) {
        for (Regex regex : regexList) {
            if (matches(regex, match, left, right) && regexValidator.validate(regex, getHit(regex, match))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if all regexes with a valid hit in a match also have it in the
     * match that begins after the shared separator.
     */
    private boolean hasSameHits(String match, String next) {
        for (Regex regex : regexList) {
            if (regex.pattern.run(match)
                    && !(regex.pattern.run(next) && regexValidator.validate(regex, getHit(regex, next)))
                    && regexValidator.validate(regex, getHit(regex, match))) {
                return false;
            }
        }
        return true;
    }

    // Extending the preference to every longer match would let URL consume
    // following CSV fields: both comma and semicolon are valid URL characters.
    private boolean isCompleteEmail(String match) {
        for (Regex regex : regexList) {
            if ("EMAIL".equals(regex.name) && regex.pattern.run(match)) {
                return regexValidator.validate(regex, getHit(regex, match));
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private void processRegex(IItem evidence, Reader reader) throws IOException {

        long totalOffset = -1;
        int off = 1;
        int prevEnd = 0;
        int carried = 0;
        cbuf[0] = '\0';
        boolean eof = false;
        while (!eof) {
            while (off < cbuf.length - 1) {
                int n = reader.read(cbuf, off, cbuf.length - 1 - off);
                if (n == -1) {
                    eof = true;
                    break;
                }
                off += n;
            }
            cbuf[off] = '\0';

            List<Map<String, RegexHits>> hitList = new ArrayList<Map<String, RegexHits>>();
            for (int i = 0; i < regexList.size(); i++) {
                hitList.add(null);
            }

            int start = 0;
            int listEnd = 0;
            int fieldEnd = 0;
            String listSeparator = null;
            while (start < off) {
                int scanLimit = off;
                if (start < listEnd) {
                    // Inside a longer match, search each field separately. Otherwise each URL of a
                    // list could include all the next ones, taking quadratic time and memory.
                    if (start >= fieldEnd - 1) {
                        int separator = findSeparator(cbuf, start + 1, listEnd, listSeparator);
                        fieldEnd = separator == -1 ? off : separator + 1;
                    }
                    scanLimit = fieldEnd;
                }
                boolean left = totalOffset + start == -1;
                // If a single candidate fills the entire buffer, keep the previous
                // length limit rather than growing memory without bound.
                boolean canRefill = start > 0 && scanLimit == off;
                boolean atEof = eof && scanLimit == off;
                int end = findMatchEnd(start, scanLimit, atEof, canRefill, left);
                if (end == NEED_MORE) {
                    break;
                }
                // Also skip matches inside the characters shared with the previous one
                if (end == -1 || (start < prevEnd && end <= prevEnd)) {
                    start++;
                    continue;
                }
                String fullHit = new String(cbuf, start, end - start);
                boolean boundary = (left || !Character.isLetterOrDigit(cbuf[start]))
                        && hasBoundaryMatch(fullHit, true, end > off);
                if (left && !boundary) {
                    start++;
                    continue;
                }
                // Even without a previous hit, a plate or CPF starting on the
                // separator may consume the local part of a longer email (#3281).
                int fieldSeparator = -1;
                int alternative = start < prevEnd ? prevEnd : start + 1;
                if ((start < prevEnd || boundary) && alternative < off) {
                    int nextEnd = findMatchEnd(alternative, scanLimit, atEof, canRefill, false);
                    if (nextEnd == NEED_MORE) {
                        break;
                    }
                    boolean sameHits = start < prevEnd && nextEnd == end && end <= off
                            && hasSameHits(fullHit, new String(cbuf, alternative, end - alternative));
                    if (nextEnd > end || sameHits || (nextEnd != -1 && !isValid(fullHit, left, end > off))) {
                        String next = new String(cbuf, alternative, nextEnd - alternative);
                        if (start < prevEnd || (left ? isValid(next, false, nextEnd > off) : isCompleteEmail(next))) {
                            if (nextEnd > end && (start < prevEnd || left)) {
                                fieldSeparator = findSeparator(cbuf, alternative + 1, nextEnd, LIST_SEPARATORS);
                            }
                            start = alternative;
                            end = nextEnd;
                            fullHit = next;
                            left = false;
                        }
                    }
                }
                int shared = 0;
                int i = 0;
                // A real match (e.g. PHONE) can end alongside a rule requiring
                // a virtual trailing boundary. Keep both without leaking the NUL.
                for (Regex regex : regexList) {
                    int skip = left && !regex.leadingBoundary ? 1 : 0;
                    int limit = fullHit.length() - (end > off && !regex.trailingBoundary ? 1 : 0);
                    String match = fullHit.substring(skip, limit);
                    if (regex.pattern.run(match)) {
                        int overlap = getSharedLength(regex, match);
                        shared = Math.max(shared, overlap);
                        // Preserve the original value when only an optional
                        // separator after a complete hit came from the next read.
                        if (start < carried && end == carried + 1 && end <= off && regex.sufix == 0 && overlap == 1) {
                            match = match.substring(0, match.length() - 1);
                        }
                        String hit = getHit(regex, match);
                        if (regexValidator.validate(regex, hit)) {
                            if (regexConfig.isFormatRegexMatches()) {
                                hit = regexValidator.format(regex, hit);
                            }
                            Map<String, RegexHits> hitMap = hitList.get(i);
                            if (hitMap == null) {
                                hitMap = new HashMap<>();
                                hitList.set(i, hitMap);
                            }
                            RegexHits hits = hitMap.get(hit);
                            if (hits == null) {
                                hits = new RegexHits(hit);
                                hitMap.put(hit, hits);
                            }
                            hits.addOffset(totalOffset + start + skip + regex.prefix);
                        }
                    }
                    i++;
                }
                // The separator between two hits may be consumed by the first one, but be
                // needed by the second one, so it can't be skipped (issue #3275).
                if (fieldSeparator != -1) {
                    // A longer match, e.g. an URL, may include the next fields of a list
                    listSeparator = String.valueOf(cbuf[fieldSeparator]);
                    listEnd = Math.max(listEnd, end);
                    fieldEnd = 0;
                    prevEnd = fieldSeparator + 1;
                    start = fieldSeparator;
                } else {
                    prevEnd = end;
                    start = Math.max(start + 1, end - shared);
                }
            }
            for (int i = 0; i < regexList.size(); i++) {
                if (hitList.get(i) != null) {
                    String key = REGEX_PREFIX + regexList.get(i).name;
                    Collection<RegexHits> prevHits = (Collection<RegexHits>) evidence.getExtraAttribute(key);
                    Map<String, RegexHits> hitsMap = hitList.get(i);
                    if (prevHits == null || prevHits.isEmpty() || !(prevHits.iterator().next() instanceof RegexHits)) {
                        evidence.setExtraAttribute(key, hitsMap.values());
                    } else {
                        if (prevHits.size() >= MAX_RESULTS) {
                            evidence.setExtraAttribute("maxHitsReached" + key, "true");
                        } else {
                            for (RegexHits hits : prevHits) {
                                RegexHits prev = hitsMap.get(hits.getHit());
                                if (prev != null) {
                                    prev.addAll(hits.getOffsets());
                                } else {
                                    hitsMap.put(hits.getHit(), hits);
                                }
                            }
                            evidence.setExtraAttribute(key, hitsMap.values());
                        }
                    }

                    if (regexList.get(i).name.equals(KEYWORDS_NAME))
                        evidence.setToExtract(true);
                }
            }
            if (!eof) {
                // Retry the incomplete candidate (including its separator) in
                // the next block. Only committed hits contribute offsets.
                off -= start;
                carried = off;
                System.arraycopy(cbuf, start, cbuf, 0, off);
                totalOffset += start;
                prevEnd = Math.max(0, prevEnd - start);
            }
        }
    }

}
