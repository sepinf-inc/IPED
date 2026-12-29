package iped.engine.lucene;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.MultiDocValues.MultiSortedDocValues;
import org.apache.lucene.index.MultiDocValues.MultiSortedSetDocValues;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The composite reader of a case or multicase builds an OrdinalMap for the
 * global ords of sorted doc values, which is slow on big cases: it must build
 * it only once per field, also in multicases, whose MultiReader has no cache
 * helper.
 */
public class SlowCompositeReaderWrapperTest {

    private static final int DOCS_PER_SEGMENT = 50;

    // two cases with two segments each
    private static DirectoryReader[] cases = new DirectoryReader[2];

    @BeforeClass
    public static void setUp() throws IOException {
        for (int c = 0; c < cases.length; c++) {
            ByteBuffersDirectory dir = new ByteBuffersDirectory();
            IndexWriterConfig config = new IndexWriterConfig(null);
            config.setMergePolicy(NoMergePolicy.INSTANCE);
            try (IndexWriter writer = new IndexWriter(dir, config)) {
                for (int s = 0; s < 2; s++) {
                    for (int i = 0; i < DOCS_PER_SEGMENT; i++) {
                        Document doc = new Document();
                        doc.add(new SortedDocValuesField("name", new BytesRef("name" + (c * 31 + s * 7 + i) % 60)));
                        doc.add(new SortedSetDocValuesField("tags", new BytesRef("tag" + i % 9)));
                        doc.add(new SortedSetDocValuesField("tags", new BytesRef("tag" + (i + c) % 13)));
                        writer.addDocument(doc);
                    }
                    writer.commit();
                }
            }
            cases[c] = DirectoryReader.open(dir);
        }
    }

    @AfterClass
    public static void tearDown() throws IOException {
        for (DirectoryReader reader : cases) {
            reader.close();
        }
    }

    private static LeafReader multicase() throws IOException {
        // like IPEDMultiSource
        return SlowCompositeReaderWrapper.wrap(new MultiReader(cases, false));
    }

    private static List<String> values(SortedDocValues dv, int maxDoc) throws IOException {
        List<String> list = new ArrayList<>();
        for (int doc = 0; doc < maxDoc; doc++) {
            list.add(dv.advanceExact(doc) ? dv.lookupOrd(dv.ordValue()).utf8ToString() + "/" + dv.ordValue() : null);
        }
        return list;
    }

    private static List<String> values(SortedSetDocValues dv, int maxDoc) throws IOException {
        List<String> list = new ArrayList<>();
        for (int doc = 0; doc < maxDoc; doc++) {
            StringBuilder sb = new StringBuilder();
            if (dv.advanceExact(doc)) {
                for (int i = 0; i < dv.docValueCount(); i++) {
                    long ord = dv.nextOrd();
                    sb.append(dv.lookupOrd(ord).utf8ToString()).append('/').append(ord).append(' ');
                }
            }
            list.add(sb.toString());
        }
        return list;
    }

    @Test
    public void testOrdinalMapsCachedInMulticase() throws IOException {
        LeafReader reader = multicase();
        MultiSortedDocValues sdv1 = (MultiSortedDocValues) reader.getSortedDocValues("name");
        MultiSortedDocValues sdv2 = (MultiSortedDocValues) reader.getSortedDocValues("name");
        assertSame(sdv1.mapping, sdv2.mapping);
        assertEquals(values(sdv1, reader.maxDoc()), values(sdv2, reader.maxDoc()));

        MultiSortedSetDocValues ssdv1 = (MultiSortedSetDocValues) reader.getSortedSetDocValues("tags");
        MultiSortedSetDocValues ssdv2 = (MultiSortedSetDocValues) reader.getSortedSetDocValues("tags");
        assertSame(ssdv1.mapping, ssdv2.mapping);
        assertEquals(values(ssdv1, reader.maxDoc()), values(ssdv2, reader.maxDoc()));
    }

    @Test
    public void testOrdinalMapsCachedInSingleCase() throws IOException {
        LeafReader reader = SlowCompositeReaderWrapper.wrap(new MultiReader(new IndexReader[] { cases[0] }, false));
        MultiSortedDocValues sdv1 = (MultiSortedDocValues) reader.getSortedDocValues("name");
        MultiSortedDocValues sdv2 = (MultiSortedDocValues) reader.getSortedDocValues("name");
        assertSame(sdv1.mapping, sdv2.mapping);
        assertEquals(values(sdv1, reader.maxDoc()), values(sdv2, reader.maxDoc()));
    }
}
