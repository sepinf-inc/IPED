package iped.engine.task.index;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.junit.Test;

import iped.engine.data.DataSource;
import iped.engine.data.Item;
import iped.utils.tika.SyncMetadata;

public class CalculatedFieldsTest {

    private static final String TYPE = "application/x-test";

    private static Document document(Metadata metadata) {
        metadata.set(HttpHeaders.CONTENT_TYPE, TYPE);
        Item item = new Item();
        item.setId(1);
        item.setName("item");
        item.setPath("item");
        item.setDataSource(new DataSource(null));
        item.setMediaType(MediaType.parse(TYPE));
        item.setMetadata(metadata);
        return IndexItem.Document(item, new File("target"));
    }

    private static Set<String> values(Document doc, String field) {
        return new TreeSet<>(Arrays.asList(doc.getValues(field)));
    }

    /**
     * The metadata of an item of a case is restored and indexed again in a report,
     * and may get another name there. The calculated fields must have the same type
     * in all documents, whatever the order of the fields in the metadata is.
     */
    @Test
    public void testRenamedMetadataIsIndexedAgain() throws Exception {
        try (IndexWriter writer = new IndexWriter(new ByteBuffersDirectory(), new IndexWriterConfig(new KeywordAnalyzer()))) {
            // the order depends on the names of the fields
            for (int i = 0; i < 50; i++) {
                String number = "case" + i + ":version", date = "case" + i + ":when";
                Metadata metadata = new SyncMetadata();
                metadata.add(number, "2");
                metadata.add(date, "2026-12-28T10:00:00Z");
                Document doc = document(metadata);

                Metadata restored = new SyncMetadata();
                for (IndexableField f : doc.getFields()) {
                    if (f.name().startsWith("case") && f.fieldType().stored()) {
                        restored.add("new:" + f.name(), f.stringValue() != null ? f.stringValue() : f.numericValue().toString());
                    }
                }
                Document again = document(restored);
                // fails if a field has another type than in the documents before or in this one
                writer.addDocument(again);
                for (String field : new String[] { number, number + ":number", date, date + ":date" }) {
                    assertEquals(field, values(doc, field), values(again, "new:" + field));
                }
            }
        }
    }

    /**
     * Fields of a file with the same suffixes, not calculated from another field.
     */
    @Test
    public void testOtherFieldsWithTheSuffixes() {
        Metadata metadata = new SyncMetadata();
        metadata.add("other:number", "12");
        metadata.add("text", "abc");
        metadata.add("text:number", "13");
        metadata.add("text:date", "2026-12-28T10:00:00Z");
        Document doc = document(metadata);
        assertEquals("12", doc.get("other:number"));
        assertEquals("12.0", doc.get("other:number:number"));
        assertEquals("13", doc.get("text:number"));
        assertEquals("13.0", doc.get("text:number:number"));
        assertEquals("2026-12-28T10:00:00Z", doc.get("text:date:date"));
    }
}
