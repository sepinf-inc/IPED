package iped.engine.search;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.apache.lucene.document.BinaryDocValuesField;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.Test;

import iped.data.IItemId;
import iped.engine.data.ItemId;
import iped.engine.lucene.SlowCompositeReaderWrapper;
import iped.engine.search.TimelineResults.TimeItemId;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * The timeline table must have one row for each distinct timestamp of each
 * item, with its events and the score of the item.
 */
public class TimelineResultsTest {

    private static String timestamp(int i) {
        return String.format("2026-01-%02dT%02d:%02d:%02dZ", 1 + i / 86400, i / 3600 % 24, i / 60 % 60, i % 60);
    }

    /** Stores the events (timestamp -> event group) like IndexItem.storeTimeStamps() */
    private static Document document(TreeMap<String, String> events) {
        Document doc = new Document();
        TreeMap<String, List<Integer>> positions = new TreeMap<>();
        int pos = 0;
        for (Map.Entry<String, String> e : events.entrySet()) {
            doc.add(new SortedSetDocValuesField(BasicProps.TIMESTAMP, new BytesRef(e.getKey())));
            doc.add(new SortedSetDocValuesField(ExtraProperties.TIME_EVENT_GROUPS, new BytesRef(e.getValue())));
            positions.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(pos++);
        }
        List<String> groups = new ArrayList<>();
        for (List<Integer> p : positions.values()) {
            groups.add(p.toString().replaceAll("[\\[\\] ]", ""));
        }
        doc.add(new BinaryDocValuesField(ExtraProperties.TIME_EVENT_ORDS, new BytesRef(String.join(";", groups))));
        return doc;
    }

    /** Expands the items and compares every row with the events of the items. */
    private static void check(List<TreeMap<String, String>> items) throws IOException {
        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        try (IndexWriter writer = new IndexWriter(dir, new IndexWriterConfig(null))) {
            for (TreeMap<String, String> events : items) {
                writer.addDocument(document(events));
            }
        }
        IItemId[] ids = new IItemId[items.size()];
        float[] scores = new float[ids.length];
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            ids[i] = new ItemId(0, i);
            scores[i] = i + 1;
            for (Map.Entry<String, String> e : items.get(i).entrySet()) {
                expected.add(i + " " + e.getKey() + " " + e.getValue() + " " + scores[i]);
            }
        }
        try (DirectoryReader reader = DirectoryReader.open(dir)) {
            MultiSearchResult result = new TimelineResults(null).expandTimestamps(new MultiSearchResult(ids, scores),
                    SlowCompositeReaderWrapper.wrap(reader), IItemId::getId);
            List<String> rows = new ArrayList<>();
            for (int i = 0; i < result.getLength(); i++) {
                TimeItemId row = (TimeItemId) result.getItem(i);
                rows.add(row.getId() + " " + row.getTimeStampValue() + " " + row.getTimeEventValue() + " "
                        + result.getScore(i));
            }
            assertEquals(expected.size(), rows.size());
            assertEquals(expected, rows);
        }
    }

    private static TreeMap<String, String> events(int count, String... groups) {
        TreeMap<String, String> events = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            events.put(timestamp(i), groups[i % groups.length]);
        }
        return events;
    }

    @Test
    public void testEventsOfSeveralItems() throws IOException {
        check(List.of(events(4, "modified", "accessed | created", "changed"), events(1, "created"),
                events(3, "accessed", "modified")));
    }

    @Test
    public void testScoresAfterItemsWithoutEvents() throws IOException {
        check(List.of(events(0), events(2, "created"), events(0), events(0), events(1, "modified")));
    }

    @Test
    public void testMoreThan1023TimestampsOfSameEvent() throws IOException {
        check(List.of(events(5000, "pdf:annotation:date"), events(1, "created")));
    }

    @Test
    public void testMoreThan32767Timestamps() throws IOException {
        check(List.of(events(40000, "a", "b", "c"), events(2, "created")));
    }

    @Test
    public void testNoItems() throws IOException {
        TimelineResults timeline = new TimelineResults(null);
        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        try (IndexWriter writer = new IndexWriter(dir, new IndexWriterConfig(null))) {
            writer.addDocument(document(events(1, "created")));
        }
        try (DirectoryReader reader = DirectoryReader.open(dir)) {
            assertEquals(0, timeline.expandTimestamps(new MultiSearchResult(new IItemId[0], new float[0]),
                    SlowCompositeReaderWrapper.wrap(reader), IItemId::getId).getLength());
        }
    }
}
