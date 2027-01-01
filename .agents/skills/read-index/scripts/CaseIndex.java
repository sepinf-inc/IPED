import java.io.Closeable;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.DocumentStoredFieldVisitor;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.index.CodecReader;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FieldInfos;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.PointValues;
import org.apache.lucene.index.PointValues.IntersectVisitor;
import org.apache.lucene.index.PointValues.Relation;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.TermVectors;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.FieldExistsQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Matches;
import org.apache.lucene.search.MatchesIterator;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.Scorer;
import org.apache.lucene.search.Weight;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.store.FilterDirectory;
import org.apache.lucene.store.IOContext;
import org.apache.lucene.store.IndexOutput;
import org.apache.lucene.store.Lock;
import org.apache.lucene.store.NoLockFactory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.QueryBuilder;
import org.apache.lucene.util.StringHelper;

import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.FastASCIIFoldingFilter;
import iped.engine.lucene.analysis.StandardASCIIAnalyzer;

/**
 * The index of a case, opened only for reading. The evidence is never opened, and of the other files of the case only the
 * one with the state of the processing.
 *
 * The index has a document for each item, with its fields, after one or more documents with the words of its text.
 */
public class CaseIndex implements Closeable {

    private static final int WORDS_AROUND = 6;
    private static final int DOCS_PER_PART = 16384;
    private static final Pattern SLEUTHKIT_NUMBER = Pattern.compile("(?<=/Unalloc_)[0-9]+(?=_)", Pattern.CASE_INSENSITIVE);

    /** Refuses every operation that could change the index. */
    private static class ReadOnlyDirectory extends FilterDirectory {

        ReadOnlyDirectory(Directory directory) {
            super(directory);
        }

        private static UnsupportedOperationException refuse() {
            return new UnsupportedOperationException("The index is only read");
        }

        @Override
        public IndexOutput createOutput(String name, IOContext context) {
            throw refuse();
        }

        @Override
        public IndexOutput createTempOutput(String prefix, String suffix, IOContext context) {
            throw refuse();
        }

        @Override
        public void copyFrom(Directory from, String src, String dest, IOContext context) {
            throw refuse();
        }

        @Override
        public void deleteFile(String name) {
            throw refuse();
        }

        @Override
        public void rename(String source, String dest) {
            throw refuse();
        }

        @Override
        public void sync(Collection<String> names) {
            throw refuse();
        }

        @Override
        public void syncMetaData() {
            throw refuse();
        }

        @Override
        public Lock obtainLock(String name) {
            throw refuse();
        }
    }

    public interface ItemVisitor {
        void item(int doc, Map<String, List<String>> fields);
    }

    public interface WordVisitor {
        void word(int item, int text, BytesRef word, int position);
    }

    private final Directory directory;
    private final DirectoryReader reader;
    private final BitSet items = new BitSet();

    /** Opens the case in this folder, the one given to IPED with the option -o. */
    public CaseIndex(Path caseFolder) throws IOException {
        Path index = caseFolder.resolve("iped").resolve("index");
        // Lucene would create a folder that doesn't exist
        if (!Files.isDirectory(index)) {
            throw new IOException("No index in " + index);
        }
        directory = new ReadOnlyDirectory(FSDirectory.open(index, NoLockFactory.INSTANCE));
        reader = DirectoryReader.open(directory);
        for (LeafReaderContext segment : reader.leaves()) {
            NumericDocValues ids = segment.reader().getNumericDocValues("id");
            Bits live = segment.reader().getLiveDocs();
            for (int doc; ids != null && (doc = ids.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS;) {
                items.set(segment.docBase + doc, live == null || live.get(doc));
            }
        }
        if (items.isEmpty()) {
            throw new IOException("No items in " + index + ". The processing is still running or was aborted.");
        }
    }

    @Override
    public void close() throws IOException {
        reader.close();
        directory.close();
    }

    /**
     * The evidences in this case that weren't processed to the end: only some of their items can be there. IPED writes them to a
     * file in the class EvidenceStatus. Only the types that it writes there are read.
     */
    @SuppressWarnings("unchecked")
    public static List<String> unfinishedEvidences(Path caseFolder) throws IOException {
        if (!Files.isDirectory(caseFolder.resolve("iped"))) {
            throw new IOException("No case in " + caseFolder);
        }
        Path data = caseFolder.resolve("iped").resolve("data");
        Path file = data.resolve("evidences_processing_status");
        if (!Files.exists(file)) {
            // older versions only wrote another file, at the end
            return Files.exists(data.resolve("processing_finished")) ? List.of() : List.of("all evidences");
        }
        try (ObjectInputStream in = new ObjectInputStream(Files.newInputStream(file))) {
            in.setObjectInputFilter(ObjectInputFilter.Config.createFilter("maxdepth=2;java.util.HashMap;java.util.Map$Entry;java.lang.Boolean;!*"));
            Map<String, Boolean> finished = (Map<String, Boolean>) in.readObject();
            return finished.keySet().stream().filter(evidence -> !finished.get(evidence)).toList();
        } catch (ClassNotFoundException e) {
            throw new IOException(e);
        }
    }

    /** All document numbers are smaller than this one. */
    public int maxDoc() {
        return reader.maxDoc();
    }

    /** The document numbers of all items. */
    public BitSet items() {
        return (BitSet) items.clone();
    }

    /** The document numbers of the items with this id: normally one. */
    public BitSet withId(int id) throws IOException {
        return itemsOf(IntPoint.newExactQuery("id", id), false);
    }

    /** The names in the index of these fields, in all spellings with upper and lower case. */
    public Set<String> spellings(Collection<String> names) {
        Set<String> wanted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        wanted.addAll(names);
        Set<String> found = new HashSet<>();
        FieldInfos.getMergedFieldInfos(reader).forEach(field -> {
            if (wanted.contains(field.name)) {
                found.add(field.name);
            }
        });
        return found;
    }

    /** Visits these items with the fields with these names, or with all fields if null. The visitor is called by several threads. */
    public void forEachItem(BitSet items, Collection<String> names, ItemVisitor visitor) {
        Set<String> spellings = names == null ? null : spellings(names);
        forEachPart(items, (segment, from, end) -> {
            // The fields of many items are compressed together. The usual reader decompresses some of them again for each item,
            // the one that Lucene has for merging segments all of them once. That is faster if enough of these items are read.
            boolean many = items.get(from, end).cardinality() > (end - from) / 10;
            StoredFields stored = many ? ((CodecReader) segment.reader()).getFieldsReader().getMergeInstance() : segment.reader().storedFields();
            for (int doc = from; doc != -1 && doc < end; doc = items.nextSetBit(doc + 1)) {
                DocumentStoredFieldVisitor fields = spellings == null ? new DocumentStoredFieldVisitor() : new DocumentStoredFieldVisitor(spellings);
                stored.document(doc - segment.docBase, fields);
                visitor.item(doc, fields(fields.getDocument()));
            }
        });
    }

    /** The fields of the item with this document number. */
    public Map<String, List<String>> fields(int doc) {
        try {
            return fields(reader.storedFields().document(doc));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The names ignore the case: IPED keeps the spelling that it sees first, which can be another one in the next run. */
    private static Map<String, List<String>> fields(Document doc) {
        Map<String, List<String>> fields = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (IndexableField field : doc) {
            String value = field.stringValue();
            if (value == null) {
                BytesRef bytes = field.binaryValue();
                CRC32 crc = new CRC32();
                crc.update(bytes.bytes, bytes.offset, bytes.length);
                value = "(" + bytes.length + " bytes, CRC " + Long.toHexString(crc.getValue()) + ")";
            }
            fields.computeIfAbsent(field.name(), name -> new ArrayList<>(1)).add(value);
        }
        return fields;
    }

    /** The items that only exist for the tree. IPED leaves them out of its searches. */
    public BitSet treeNodes() throws IOException {
        return itemsOf(new FieldExistsQuery("treeNode"), false);
    }

    /** The paths of these items as the index has them for sorting: in lower case and without accents. */
    public Set<String> paths(BitSet items) {
        Set<String> paths = ConcurrentHashMap.newKeySet();
        forEachPath(items, (doc, path) -> paths.add(path));
        return paths;
    }

    /** All items with these paths, which can be of another case. */
    public BitSet withPaths(Set<String> paths) {
        BitSet found = new BitSet();
        forEachPath(items, (doc, path) -> {
            if (paths.contains(path)) {
                synchronized (found) {
                    found.set(doc);
                }
            }
        });
        return found;
    }

    /** For each id, a number for the path of its item, which is the same in all cases, or 0 if there is no such item. */
    public long[] pathNumbers() throws IOException {
        long[] numbers = new long[IntPoint.decodeDimension(PointValues.getMaxPackedValue(reader, "id"), 0) + 1];
        int[] ids = new int[reader.maxDoc()];
        forEachSegment(segment -> {
            NumericDocValues idsOfSegment = segment.reader().getNumericDocValues("id");
            for (int doc; idsOfSegment != null && (doc = idsOfSegment.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS;) {
                ids[segment.docBase + doc] = (int) idsOfSegment.longValue();
            }
        });
        forEachPath(items, (doc, path) -> numbers[ids[doc]] = StringHelper.murmurhash3_x64_128(new BytesRef(path))[0]);
        return numbers;
    }

    /**
     * The Sleuthkit gives unallocated areas names such as Unalloc_150_39129088_67108864. The first number is its own one for
     * the disk image and can be another one in the next run.
     */
    public static String withoutSleuthkitNumber(String path) {
        return SLEUTHKIT_NUMBER.matcher(path).replaceAll("");
    }

    /** Reads the paths for sorting, which is much faster than reading the fields. */
    private void forEachPath(BitSet items, BiConsumer<Integer, String> visitor) {
        forEachPart(items, (segment, from, end) -> {
            SortedDocValues paths = segment.reader().getSortedDocValues("path");
            for (int doc = from; doc != -1 && doc < end; doc = items.nextSetBit(doc + 1)) {
                if (paths == null || !paths.advanceExact(doc - segment.docBase)) {
                    throw new IOException("An item has no path for sorting");
                }
                visitor.accept(doc, withoutSleuthkitNumber(paths.lookupOrd(paths.ordValue()).utf8ToString()));
            }
        });
    }

    /** The first words of the text of these items in their order, as they were indexed: in lower case and without accents. */
    public Map<Integer, List<String>> words(BitSet items, int max) {
        record Word(int text, int position, String word) {
        }
        Comparator<Word> order = Comparator.comparingInt(Word::text).thenComparingInt(Word::position);
        // the last one of the words to keep comes first, to drop it if there is an earlier one
        Map<Integer, PriorityQueue<Word>> found = new ConcurrentHashMap<>();
        forEachWord(items, (item, text, word, position) -> {
            PriorityQueue<Word> words = found.computeIfAbsent(item, i -> new PriorityQueue<>(order.reversed()));
            if (words.size() < max || !words.isEmpty() && order.compare(words.peek(), new Word(text, position, null)) > 0) {
                words.add(new Word(text, position, word.utf8ToString()));
                if (words.size() > max) {
                    words.poll();
                }
            }
        });
        Map<Integer, List<String>> words = new HashMap<>();
        items.stream().forEach(item -> words.put(item, !found.containsKey(item) ? List.of()
                : found.get(item).stream().sorted(order).map(Word::word).toList()));
        return words;
    }

    /** The number of words in the text of these items, or of all items if null, by document number. */
    public int[] wordCounts(BitSet items) {
        int[] counts = new int[reader.maxDoc()];
        forEachWord(items, (item, text, word, position) -> counts[item]++);
        return counts;
    }

    /**
     * Visits the words in the text of these items, or of all items if null. They don't come in the order of the text. The
     * visitor is called by several threads, but always by the same one for the same item.
     */
    public void forEachWord(BitSet items, WordVisitor visitor) {
        forEachSegment(segment -> {
            Terms terms = segment.reader().terms("content");
            if (terms == null) {
                return;
            }
            int[] itemOfText = itemOfText(segment, items);
            TermsEnum words = terms.iterator();
            PostingsEnum texts = null;
            if (items == null || !segment.reader().getFieldInfos().fieldInfo("content").hasTermVectors()) {
                for (BytesRef word; (word = words.next()) != null;) {
                    texts = words.postings(texts, PostingsEnum.POSITIONS);
                    for (int text; (text = texts.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS;) {
                        visitText(segment, itemOfText[text], text, word, texts, visitor);
                    }
                }
                return;
            }
            // for some items it is faster to look up the words that their texts have
            TermVectors vectors = segment.reader().termVectors();
            for (int text = 0; text < itemOfText.length; text++) {
                Terms vector = itemOfText[text] == -1 ? null : vectors.get(text, "content");
                TermsEnum wordsOfText = vector == null ? TermsEnum.EMPTY : vector.iterator();
                for (BytesRef word; (word = wordsOfText.next()) != null;) {
                    if (words.seekExact(word)) {
                        texts = words.postings(texts, PostingsEnum.POSITIONS);
                        if (texts.advance(text) == text) {
                            visitText(segment, itemOfText[text], text, word, texts, visitor);
                        }
                    }
                }
            }
        });
    }

    private static void visitText(LeafReaderContext segment, int item, int text, BytesRef word, PostingsEnum positions, WordVisitor visitor)
            throws IOException {
        if (item != -1) {
            for (int i = positions.freq(); i > 0; i--) {
                visitor.word(segment.docBase + item, segment.docBase + text, word, positions.nextPosition());
            }
        }
    }

    /**
     * The items whose text contains this text, like the search content:"text" in IPED. It is split into words like the text
     * of the items, with the default settings of IndexTaskConfig.txt.
     */
    public BitSet find(String text) throws IOException {
        return itemsOf(query(text), true);
    }

    private Query query(String text) throws IOException {
        Map<String, String> data = reader.getIndexCommit().getUserData();
        if (Integer.parseInt(data.getOrDefault(AnalyzerVersion.COMMIT_DATA_KEY, "0")) > AnalyzerVersion.LATEST) {
            // IPED would only write a warning to its log
            throw new IOException("The case was made by a newer version of IPED. Search it with a release of that version: this one could miss items.");
        }
        StandardASCIIAnalyzer analyzer = new StandardASCIIAnalyzer();
        analyzer.setAnalyzerVersion(AnalyzerVersion.fromCommitData(data));
        // IPED replaces accents and special letters before it splits a search into words
        char[] folded = new char[4 * text.length()];
        int length = FastASCIIFoldingFilter.foldToASCII(text.toCharArray(), 0, folded, 0, text.length());
        Query query = new QueryBuilder(analyzer).createPhraseQuery("content", new String(folded, 0, length));
        if (query == null) {
            throw new IllegalArgumentException("IPED finds nothing without letters or digits: " + text);
        }
        return query;
    }

    private Weight weight(Query query) throws IOException {
        IndexSearcher searcher = new IndexSearcher(reader);
        return searcher.createWeight(searcher.rewrite(query), ScoreMode.COMPLETE_NO_SCORES, 1);
    }

    /** The items found by a query, or those of the texts found by it. */
    private BitSet itemsOf(Query query, boolean texts) throws IOException {
        Weight weight = weight(query);
        BitSet found = new BitSet();
        forEachSegment(segment -> {
            Scorer scorer = weight.scorer(segment);
            if (scorer == null) {
                return;
            }
            int[] itemOfText = texts ? itemOfText(segment, null) : null;
            DocIdSetIterator docs = scorer.iterator();
            for (int doc; (doc = docs.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS;) {
                int item = texts ? itemOfText[doc] : doc;
                if (item != -1 && items.get(segment.docBase + item)) {
                    synchronized (found) {
                        found.set(segment.docBase + item);
                    }
                }
            }
        });
        return found;
    }

    /** For these items, the number of places where this text is found and the words around the first one. */
    public Map<Integer, String> hits(BitSet items, String text) throws IOException {
        record Place(int text, int start, int end) {
        }
        Weight weight = weight(query(text));
        Map<Integer, Place> first = new ConcurrentHashMap<>();
        Map<Integer, Integer> counts = new ConcurrentHashMap<>();
        forEachSegment(segment -> {
            int[] itemOfText = itemOfText(segment, items);
            for (int doc = 0; doc < itemOfText.length; doc++) {
                Matches matches = itemOfText[doc] == -1 ? null : weight.matches(segment, doc);
                MatchesIterator places = matches == null ? null : matches.getMatches("content");
                while (places != null && places.next()) {
                    first.putIfAbsent(segment.docBase + itemOfText[doc], new Place(segment.docBase + doc, places.startPosition(), places.endPosition()));
                    counts.merge(segment.docBase + itemOfText[doc], 1, Integer::sum);
                }
            }
        });
        Map<Integer, Map<Integer, String>> around = new ConcurrentHashMap<>();
        BitSet found = new BitSet();
        first.keySet().forEach(found::set);
        forEachWord(found, (item, textOfItem, word, position) -> {
            Place place = first.get(item);
            if (textOfItem == place.text && position >= place.start - WORDS_AROUND && position <= place.end + WORDS_AROUND) {
                around.computeIfAbsent(item, i -> new TreeMap<>()).put(position,
                        (position == place.start ? "[" : "") + word.utf8ToString() + (position == place.end ? "]" : ""));
            }
        });
        Map<Integer, String> hits = new HashMap<>();
        first.keySet().forEach(item -> hits.put(item, counts.get(item) + ": " + String.join(" ", around.get(item).values())));
        return hits;
    }

    /**
     * For each document with text, the document of its item, or -1 if it isn't one of these items (null: all). The texts of
     * an item are right before it and have its id. The first one has the number 1: an older text can be before it, because
     * texts stay in the index when their item is removed, and new items can get the id of a removed one.
     */
    private int[] itemOfText(LeafReaderContext segment, BitSet wanted) throws IOException {
        LeafReader leaf = segment.reader();
        int[] itemOfText = new int[leaf.maxDoc()];
        Arrays.fill(itemOfText, -1);
        BitSet docs = (wanted == null ? items : wanted).get(segment.docBase, segment.docBase + leaf.maxDoc());
        if (docs.isEmpty()) {
            return itemOfText;
        }
        int[] idOfText = points(leaf, "fragParentId");
        int[] numberOfText = points(leaf, "fragNum");
        NumericDocValues ids = leaf.getNumericDocValues("id");
        for (int item = docs.nextSetBit(0); item != -1; item = docs.nextSetBit(item + 1)) {
            ids.advance(item);
            for (int text = item - 1; text >= 0 && idOfText[text] == ids.longValue(); text--) {
                itemOfText[text] = item;
                if (numberOfText[text] == 1) {
                    break;
                }
            }
        }
        return itemOfText;
    }

    /** The values of a number that is neither stored nor in the doc values, only in the points. */
    private static int[] points(LeafReader segment, String field) throws IOException {
        int[] values = new int[segment.maxDoc()];
        Arrays.fill(values, -1);
        PointValues points = segment.getPointValues(field);
        if (points != null) {
            points.intersect(new IntersectVisitor() {
                @Override
                public void visit(int doc) {
                    throw new IllegalStateException();
                }

                @Override
                public void visit(int doc, byte[] value) {
                    values[doc] = IntPoint.decodeDimension(value, 0);
                }

                @Override
                public Relation compare(byte[] min, byte[] max) {
                    return Relation.CELL_CROSSES_QUERY;
                }
            });
        }
        return values;
    }

    private interface SegmentVisitor {
        void segment(LeafReaderContext segment) throws IOException;
    }

    private void forEachSegment(SegmentVisitor visitor) {
        reader.leaves().parallelStream().forEach(segment -> {
            try {
                visitor.segment(segment);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private interface PartVisitor {
        /** The part starts with the item from and has the items before end. These are document numbers of the whole index. */
        void part(LeafReaderContext segment, int from, int end) throws IOException;
    }

    /** Visits these items in parts. A segment can have most of the items: as a whole, it would keep a single thread busy. */
    private void forEachPart(BitSet items, PartVisitor visitor) {
        record Part(LeafReaderContext segment, int from, int end) {
        }
        List<Part> parts = new ArrayList<>();
        for (LeafReaderContext segment : reader.leaves()) {
            int endOfSegment = segment.docBase + segment.reader().maxDoc();
            for (int from = items.nextSetBit(segment.docBase); from != -1 && from < endOfSegment;) {
                int end = from + Math.min(DOCS_PER_PART, endOfSegment - from);
                parts.add(new Part(segment, from, end));
                from = items.nextSetBit(end);
            }
        }
        parts.parallelStream().forEach(part -> {
            try {
                visitor.part(part.segment, part.from, part.end);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
