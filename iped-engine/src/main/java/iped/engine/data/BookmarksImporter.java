package iped.engine.data;

import java.awt.Color;
import java.io.File;
import java.io.IOException;
import java.io.ObjectStreamException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import javax.swing.KeyStroke;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;
import org.roaringbitmap.RoaringBitmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemId;
import iped.engine.lucene.ConfiguredFSDirectory;
import iped.engine.lucene.DocValuesUtil;
import iped.engine.lucene.SlowCompositeReaderWrapper;
import iped.engine.task.index.IndexItem;
import iped.engine.util.SaveStateThread;
import iped.engine.util.Util;
import iped.properties.BasicProps;

/**
 * Maps the bookmarks saved in a state file of another case to the items of the
 * current case, using the trackId as the matching key.
 * <p>
 * The source case is accessed in a lightweight way: only its index doc values
 * are read. The source case is not opened as an {@link IPEDSource}, so its
 * configuration, sleuthkit database and images are not touched, and nothing is
 * written to it.
 * <p>
 * This class does not change the current case bookmarks, it just computes what
 * should be imported, so the caller can apply the result atomically.
 */
public class BookmarksImporter {

    private static final Logger LOGGER = LoggerFactory.getLogger(BookmarksImporter.class);

    /**
     * A bookmark of the source case and its mapping to the current case.
     */
    public static class ImportedBookmark {

        private final String name;
        private String comment;
        private Color color;
        private KeyStroke keyStroke;
        private boolean inReport;

        private int sourceItems;
        private int sourceItemsWithoutTrackId;
        private int foundSourceItems;
        private final Set<IItemId> targetIds = new HashSet<>();
        private final List<NotFoundItem> notFoundItems = new ArrayList<>();

        private ImportedBookmark(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public String getComment() {
            return comment;
        }

        public Color getColor() {
            return color;
        }

        public KeyStroke getKeyStroke() {
            return keyStroke;
        }

        public boolean isInReport() {
            return inReport;
        }

        /**
         * @return number of bookmarked items in the source case
         */
        public int getSourceItems() {
            return sourceItems;
        }

        /**
         * @return number of bookmarked items in the source case without trackId
         *         (e.g. cases processed by old versions), so they can't be matched
         */
        public int getSourceItemsWithoutTrackId() {
            return sourceItemsWithoutTrackId;
        }

        /**
         * @return number of bookmarked items of the source case found in the
         *         current case
         */
        public int getFoundSourceItems() {
            return foundSourceItems;
        }

        public int getNotFoundSourceItems() {
            return sourceItems - foundSourceItems;
        }

        /**
         * @return items of the current case to be added to this bookmark
         */
        public Set<IItemId> getTargetIds() {
            return targetIds;
        }

        /**
         * @return bookmarked items of the source case not found in the current case
         */
        public List<NotFoundItem> getNotFoundItems() {
            return notFoundItems;
        }
    }

    /**
     * A bookmarked item of the source case not found in the current case.
     */
    public static class NotFoundItem {

        private final File sourceCase;
        private final int id;
        private final List<String> trackIds;
        private final String path;

        private NotFoundItem(File sourceCase, int id, List<String> trackIds, String path) {
            this.sourceCase = sourceCase;
            this.id = id;
            this.trackIds = trackIds != null ? trackIds : Collections.emptyList();
            this.path = path;
        }

        public File getSourceCase() {
            return sourceCase;
        }

        /**
         * @return the item id in the source case
         */
        public int getId() {
            return id;
        }

        /**
         * @return trackIds of the item in the source case, more than one if its text
         *         was split in fragments, empty if the item has no trackId
         */
        public List<String> getTrackIds() {
            return trackIds;
        }

        public String getPath() {
            return path;
        }

        public boolean isWithoutTrackId() {
            return trackIds.isEmpty();
        }
    }

    private final File stateFile;
    // index of each target case by source id
    private final Map<Integer, LeafReader> targetIndexes;
    private final BooleanSupplier isCanceled;

    // true for files saved by the "Save bookmarks" menu
    private boolean savedByUser;

    /**
     * @param stateFile
     *            the bookmarks file to import: the default state file of a case,
     *            one of its backups or a file saved by the "Save bookmarks" menu
     * @param targetCase
     *            the current case
     * @param isCanceled
     *            checked periodically to abort the import
     */
    public BookmarksImporter(File stateFile, IPEDMultiSource targetCase, BooleanSupplier isCanceled) {
        this(stateFile, getIndexes(targetCase), isCanceled);
    }

    BookmarksImporter(File stateFile, Map<Integer, LeafReader> targetIndexes, BooleanSupplier isCanceled) {
        this.stateFile = stateFile;
        this.targetIndexes = targetIndexes;
        this.isCanceled = isCanceled;
    }

    private static Map<Integer, LeafReader> getIndexes(IPEDMultiSource multiSource) {
        Map<Integer, LeafReader> indexes = new LinkedHashMap<>();
        for (IPEDSource source : multiSource.getAtomicSources()) {
            indexes.put(source.getSourceId(), source.getLeafReader());
        }
        return indexes;
    }

    /**
     * @return the source case folder if the file is in it, in its module folder or
     *         in its backup folder, otherwise null
     */
    public static File getCaseFolderFromStateFile(File file) {
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent != null && SaveStateThread.BKP_DIR.equals(parent.getName())) {
            parent = parent.getParentFile();
        }
        if (parent != null && IPEDSource.MODULE_DIR.equals(parent.getName())) {
            File caseFolder = parent.getParentFile();
            if (caseFolder != null && IPEDSource.checkIfIsCaseFolder(caseFolder)) {
                return caseFolder;
            }
        }
        if (parent != null && IPEDSource.checkIfIsCaseFolder(parent)) {
            return parent;
        }
        return null;
    }

    /**
     * Reads the state file, maps its items to the current case and returns the
     * bookmarks to be imported, in the source order.
     *
     * @throws UnsupportedStateFileException
     *             if the file is not a supported bookmarks file
     * @throws SourceCaseNotFoundException
     *             if a source case folder referenced by the file can't be found
     * @throws IncompatibleSourceCaseException
     *             if the item ids of the file are not the ones of the source case
     * @throws CancellationException
     *             if canceled
     */
    public List<ImportedBookmark> computeImport() throws IOException {

        List<BitmapBookmarks> sourceStates = readStateFile();

        // resolve all source cases before processing, to fail fast
        Map<BitmapBookmarks, File> sourceCaseFolders = new LinkedHashMap<>();
        for (BitmapBookmarks state : sourceStates) {
            sourceCaseFolders.put(state, resolveSourceCaseFolder(state, sourceStates.size() == 1));
        }

        // bookmarks with the same name in different source cases are merged
        Map<String, ImportedBookmark> result = new LinkedHashMap<>();
        Map<String, List<SourceBitmap>> pendingItems = new HashMap<>();
        List<SourceIndexInfo> sourceInfos = new ArrayList<>();
        Set<String> neededTrackIds = new HashSet<>();

        for (Map.Entry<BitmapBookmarks, File> entry : sourceCaseFolders.entrySet()) {
            BitmapBookmarks state = entry.getKey();

            RoaringBitmap allBookmarked = new RoaringBitmap();
            Map<String, RoaringBitmap> bitmaps = new LinkedHashMap<>();
            for (Map.Entry<Integer, String> bookmark : state.getBookmarkMap().entrySet()) {
                int bookmarkId = bookmark.getKey();
                String name = bookmark.getValue();
                RoaringBitmap bitmap = state.getBookmarksUnion(Collections.singleton(name));
                bitmaps.put(name, bitmap);
                allBookmarked.or(bitmap);

                ImportedBookmark imported = result.computeIfAbsent(name, ImportedBookmark::new);
                if (imported.comment == null) {
                    imported.comment = state.getBookmarkComment(bookmarkId);
                }
                if (imported.color == null) {
                    imported.color = state.getBookmarkColor(bookmarkId);
                }
                if (imported.keyStroke == null) {
                    imported.keyStroke = state.getBookmarkKeyStroke(bookmarkId);
                }
                imported.inReport |= state.isInReport(bookmarkId);
            }

            SourceIndexInfo info = readSourceTrackIds(entry.getValue(), allBookmarked);
            // The source case may have been processed again, with other ids. Files saved by
            // the user must match exactly, as when they are loaded by the source case. The
            // default state file may be older than items appended to the case
            if (!allBookmarked.isEmpty()
                    && (savedByUser ? state.getLastId() != info.lastId : state.getLastId() > info.lastId)) {
                throw new IncompatibleSourceCaseException(entry.getValue());
            }
            sourceInfos.add(info);

            for (Map.Entry<String, RoaringBitmap> bitmap : bitmaps.entrySet()) {
                pendingItems.computeIfAbsent(bitmap.getKey(), k -> new ArrayList<>())
                        .add(new SourceBitmap(bitmap.getValue(), info));
            }
            info.idToTrackIds.values().forEach(neededTrackIds::addAll);
        }

        Map<String, List<TargetItem>> trackIdToTargetItems = findTargetItems(neededTrackIds);

        for (ImportedBookmark imported : result.values()) {
            for (SourceBitmap ref : pendingItems.getOrDefault(imported.name, Collections.emptyList())) {
                for (int sourceId : ref.bitmap) {
                    if (!ref.info.existingIds.contains(sourceId)) {
                        // id not present in the source index, ignore it
                        continue;
                    }
                    imported.sourceItems++;
                    List<String> trackIds = ref.info.idToTrackIds.get(sourceId);
                    if (trackIds == null) {
                        imported.sourceItemsWithoutTrackId++;
                        ref.info.notFoundIds.add(sourceId);
                        continue;
                    }
                    boolean found = false;
                    for (String trackId : trackIds) {
                        List<TargetItem> targets = trackIdToTargetItems.get(trackId);
                        if (targets != null) {
                            addTargets(targets, ref.info.idToHash.get(sourceId), imported.targetIds);
                            found = true;
                        }
                    }
                    if (found) {
                        imported.foundSourceItems++;
                    } else {
                        ref.info.notFoundIds.add(sourceId);
                    }
                }
            }
        }

        // load the path of not found items to report them
        for (SourceIndexInfo info : sourceInfos) {
            readPaths(info);
        }
        for (ImportedBookmark imported : result.values()) {
            for (SourceBitmap ref : pendingItems.getOrDefault(imported.name, Collections.emptyList())) {
                for (int sourceId : ref.bitmap) {
                    if (ref.info.notFoundIds.contains(sourceId)) {
                        imported.notFoundItems.add(new NotFoundItem(ref.info.caseFolder, sourceId,
                                ref.info.idToTrackIds.get(sourceId), ref.info.paths.get(sourceId)));
                    }
                }
            }
        }

        return new ArrayList<>(result.values());
    }

    /**
     * Different evidences with the same name can have items with the same trackId.
     * If more than one item is found, prefer those with the same hash of the source
     * item. If there is none (e.g. chats decoded by another version), or if the
     * items have no hash, all of them are added.
     */
    private static void addTargets(List<TargetItem> targets, String sourceHash, Set<IItemId> targetIds) {
        boolean sameHash = targets.stream().anyMatch(t -> t.hash.equals(nonNull(sourceHash)));
        for (TargetItem target : targets) {
            if (!sameHash || target.hash.equals(nonNull(sourceHash))) {
                targetIds.add(target.id);
            }
        }
    }

    /**
     * Writes a text report with the bookmarked items not found in the current case.
     *
     * @return number of items written
     */
    public static int writeNotFoundReport(List<ImportedBookmark> imported, File stateFile, File reportFile)
            throws IOException {
        int count = 0;
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(reportFile.toPath(), StandardCharsets.UTF_8))) {
            writer.println("Bookmarks import - items not found in the current case");
            writer.println("Date: " + new Date());
            writer.println("Imported file: " + stateFile.getAbsolutePath());
            writer.println();
            for (ImportedBookmark bookmark : imported) {
                if (bookmark.notFoundItems.isEmpty()) {
                    continue;
                }
                writer.println("Bookmark: " + bookmark.name + " (" + bookmark.notFoundItems.size() + " of "
                        + bookmark.sourceItems + " items not found)");
                writer.println("id\ttrackId\tpath\treason\tsource-case");
                for (NotFoundItem item : bookmark.notFoundItems) {
                    writer.println(item.id + "\t" + String.join(",", item.trackIds) + "\t" + nonNull(item.path) + "\t"
                            + (item.isWithoutTrackId() ? "item without trackId" : "trackId not found") + "\t"
                            + item.sourceCase.getAbsolutePath());
                    count++;
                }
                writer.println();
            }
        }
        return count;
    }

    private static String nonNull(String s) {
        return s != null ? s : "";
    }

    /**
     * Bookmarked items of one source case.
     */
    private static class SourceBitmap {
        private final RoaringBitmap bitmap;
        private final SourceIndexInfo info;

        private SourceBitmap(RoaringBitmap bitmap, SourceIndexInfo info) {
            this.bitmap = bitmap;
            this.info = info;
        }
    }

    /**
     * An item of the current case and its hash, empty if it has no hash.
     */
    private static class TargetItem {
        private final IItemId id;
        private final String hash;

        private TargetItem(IItemId id, String hash) {
            this.id = id;
            this.hash = nonNull(hash);
        }
    }

    /**
     * Information read from the index of one source case.
     */
    private static class SourceIndexInfo {
        private final File caseFolder;
        private final File indexDir;
        private int lastId = -1;
        private final RoaringBitmap existingIds = new RoaringBitmap();
        private final Map<Integer, List<String>> idToTrackIds = new HashMap<>();
        private final Map<Integer, String> idToHash = new HashMap<>();
        private final RoaringBitmap notFoundIds = new RoaringBitmap();
        private final Map<Integer, String> paths = new HashMap<>();

        private SourceIndexInfo(File caseFolder, File indexDir) {
            this.caseFolder = caseFolder;
            this.indexDir = indexDir;
        }
    }

    private List<BitmapBookmarks> readStateFile() throws IOException {
        Object obj;
        try {
            obj = Util.readObject(stateFile.getAbsolutePath());
        } catch (ClassNotFoundException | ObjectStreamException e) {
            // not a serialized bookmarks file or incompatible class
            throw new UnsupportedStateFileException(stateFile, e);
        }
        if (obj instanceof BitmapBookmarks) {
            // default state file of a case or one of its backups
            return Collections.singletonList((BitmapBookmarks) obj);
        }
        if (obj instanceof MultiBitmapBookmarks) {
            // file saved by the "Save bookmarks" menu, maybe from a multicase
            savedByUser = true;
            List<BitmapBookmarks> list = new ArrayList<>();
            for (Object single : ((MultiBitmapBookmarks) obj).map.values()) {
                if (!(single instanceof BitmapBookmarks)) {
                    throw new UnsupportedStateFileException(stateFile, null);
                }
                list.add((BitmapBookmarks) single);
            }
            return list;
        }
        // old formats (Bookmarks / MultiBookmarks) are not supported
        throw new UnsupportedStateFileException(stateFile, null);
    }

    private File resolveSourceCaseFolder(BitmapBookmarks state, boolean singleState) {
        // If the default state file, or a backup, is inside a case folder, that case is
        // the source, even if the case was moved after the state was saved. Files saved
        // by the user can be in the folder of another case, so for them the case path
        // stored in the file comes first
        File enclosingCase = singleState ? getCaseFolderFromStateFile(stateFile) : null;
        if (enclosingCase != null && !savedByUser) {
            return enclosingCase;
        }
        File indexDir = state.getIndexDir();
        File caseFolder = indexDir != null && indexDir.getParentFile() != null
                ? indexDir.getParentFile().getParentFile()
                : null;
        if (caseFolder != null && IPEDSource.checkIfIsCaseFolder(caseFolder)) {
            return caseFolder;
        }
        if (enclosingCase != null) {
            return enclosingCase;
        }
        throw new SourceCaseNotFoundException(caseFolder);
    }

    /**
     * Reads the trackIds of the given item ids from the source case index. Keeps a
     * list per id because an item can be split in many documents (text
     * fragments), each one with its own trackId.
     */
    private SourceIndexInfo readSourceTrackIds(File caseFolder, RoaringBitmap ids) throws IOException {
        File moduleDir = new File(caseFolder, IPEDSource.MODULE_DIR);
        File indexDir = new File(moduleDir, IPEDSource.INDEX_DIR);
        if (!indexDir.exists()) {
            indexDir = IPEDSource.getTempIndexDir(moduleDir);
        }
        SourceIndexInfo info = new SourceIndexInfo(caseFolder, indexDir);
        if (ids.isEmpty()) {
            return info;
        }
        LOGGER.info("Reading trackIds of {} bookmarked items from {}", ids.getCardinality(), indexDir);

        try (DirectoryReader reader = DirectoryReader.open(ConfiguredFSDirectory.open(indexDir))) {
            LeafReader leafReader = SlowCompositeReaderWrapper.wrap(reader);
            NumericDocValues idValues = leafReader.getNumericDocValues(IndexItem.ID);
            if (idValues == null) {
                return info;
            }
            // may be null in old cases without trackId
            SortedDocValues trackIdValues = leafReader.getSortedDocValues(IndexItem.TRACK_ID);
            SortedDocValues hashValues = leafReader.getSortedDocValues(IndexItem.HASH);
            Bits liveDocs = leafReader.getLiveDocs();
            for (int doc = 0; doc < leafReader.maxDoc(); doc++) {
                checkCanceled(doc);
                if (liveDocs != null && !liveDocs.get(doc)) {
                    continue;
                }
                Long id = DocValuesUtil.get(idValues, doc);
                if (id == null) {
                    continue;
                }
                info.lastId = Math.max(info.lastId, id.intValue());
                if (!ids.contains(id.intValue())) {
                    continue;
                }
                info.existingIds.add(id.intValue());
                String trackId = trackIdValues != null ? DocValuesUtil.getVal(trackIdValues, doc) : null;
                if (trackId != null && !trackId.isEmpty()) {
                    info.idToTrackIds.computeIfAbsent(id.intValue(), k -> new ArrayList<>(1)).add(trackId);
                }
                String hash = getHash(hashValues, doc);
                if (hash != null) {
                    info.idToHash.put(id.intValue(), hash);
                }
            }
        }
        return info;
    }

    /**
     * Loads the path of the not found items from the source case index.
     */
    private void readPaths(SourceIndexInfo info) throws IOException {
        if (info.notFoundIds.isEmpty()) {
            return;
        }
        Set<String> fieldsToLoad = Collections.singleton(BasicProps.PATH);
        try (DirectoryReader reader = DirectoryReader.open(ConfiguredFSDirectory.open(info.indexDir))) {
            LeafReader leafReader = SlowCompositeReaderWrapper.wrap(reader);
            NumericDocValues idValues = leafReader.getNumericDocValues(IndexItem.ID);
            StoredFields storedFields = leafReader.storedFields();
            Bits liveDocs = leafReader.getLiveDocs();
            for (int doc = 0; doc < leafReader.maxDoc(); doc++) {
                checkCanceled(doc);
                if (liveDocs != null && !liveDocs.get(doc)) {
                    continue;
                }
                Long id = DocValuesUtil.get(idValues, doc);
                if (id == null || !info.notFoundIds.contains(id.intValue())
                        || info.paths.containsKey(id.intValue())) {
                    continue;
                }
                Document document = storedFields.document(doc, fieldsToLoad);
                info.paths.put(id.intValue(), document.get(BasicProps.PATH));
            }
        }
    }

    /**
     * Finds the items of the current case with the given trackIds.
     */
    private Map<String, List<TargetItem>> findTargetItems(Collection<String> trackIds) throws IOException {
        Map<String, List<TargetItem>> result = new HashMap<>();
        if (trackIds.isEmpty()) {
            return result;
        }
        for (Map.Entry<Integer, LeafReader> target : targetIndexes.entrySet()) {
            LeafReader leafReader = target.getValue();
            NumericDocValues idValues = leafReader.getNumericDocValues(IndexItem.ID);
            SortedDocValues trackIdLookup = leafReader.getSortedDocValues(IndexItem.TRACK_ID);
            if (idValues == null || trackIdLookup == null) {
                continue;
            }
            // map the needed trackIds to the ordinals of this index
            Map<Integer, String> ordToTrackId = new HashMap<>();
            for (String trackId : trackIds) {
                int ord = trackIdLookup.lookupTerm(new BytesRef(trackId));
                if (ord >= 0) {
                    ordToTrackId.put(ord, trackId);
                }
            }
            if (ordToTrackId.isEmpty()) {
                continue;
            }
            // use a new instance to iterate, the lookup one may be positioned
            SortedDocValues trackIdValues = leafReader.getSortedDocValues(IndexItem.TRACK_ID);
            SortedDocValues hashValues = leafReader.getSortedDocValues(IndexItem.HASH);
            Bits liveDocs = leafReader.getLiveDocs();
            for (int doc = 0; doc < leafReader.maxDoc(); doc++) {
                checkCanceled(doc);
                if (liveDocs != null && !liveDocs.get(doc)) {
                    continue;
                }
                int ord = DocValuesUtil.getOrd(trackIdValues, doc);
                String trackId = ord >= 0 ? ordToTrackId.get(ord) : null;
                if (trackId == null) {
                    continue;
                }
                Long id = DocValuesUtil.get(idValues, doc);
                if (id != null) {
                    result.computeIfAbsent(trackId, k -> new ArrayList<>(1))
                            .add(new TargetItem(new ItemId(target.getKey(), id.intValue()), getHash(hashValues, doc)));
                }
            }
        }
        return result;
    }

    private static String getHash(SortedDocValues hashValues, int doc) throws IOException {
        String hash = hashValues != null ? DocValuesUtil.getVal(hashValues, doc) : null;
        return hash != null ? hash.toUpperCase() : null;
    }

    private void checkCanceled(int doc) {
        if ((doc & 0xFFF) == 0 && isCanceled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    public static class UnsupportedStateFileException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public UnsupportedStateFileException(File file, Throwable cause) {
            super("Unsupported bookmarks file: " + file.getAbsolutePath(), cause);
        }
    }

    public static class IncompatibleSourceCaseException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final File caseFolder;

        public IncompatibleSourceCaseException(File caseFolder) {
            super("Bookmarks file does not match the source case: " + caseFolder);
            this.caseFolder = caseFolder;
        }

        public File getCaseFolder() {
            return caseFolder;
        }
    }

    public static class SourceCaseNotFoundException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final File caseFolder;

        public SourceCaseNotFoundException(File caseFolder) {
            super("Source case not found: " + caseFolder);
            this.caseFolder = caseFolder;
        }

        public File getCaseFolder() {
            return caseFolder;
        }
    }
}
