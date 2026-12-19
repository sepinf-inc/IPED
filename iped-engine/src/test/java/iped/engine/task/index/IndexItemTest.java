package iped.engine.task.index;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;

import org.apache.lucene.document.Document;
import org.apache.tika.metadata.Metadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.data.DataSource;
import iped.engine.data.Item;
import iped.engine.tika.SyncMetadata;
import iped.parsers.browsers.chrome.CacheIndexParser;

public class IndexItemTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private Document index(String contentType) throws Exception {
        Item item = new Item();
        item.setId(1);
        item.setDataSource(new DataSource(folder.getRoot()));
        item.setName("page.html");
        Metadata metadata = new SyncMetadata();
        metadata.set(Metadata.CONTENT_TYPE, contentType);
        metadata.set("http:server", "nginx");
        metadata.set(CacheIndexParser.CACHE_URL, "https://example.com/page.html");
        metadata.set("URL", "https://example.com/page.html");
        // read from the content of an HTML
        metadata.set("html:generator", "some editor");
        item.setMetadata(metadata);
        File output = folder.newFolder();
        return IndexItem.Document(item, output);
    }

    @Test
    public void testOnlyUnknownMetadataReadFromHtmlIsNotIndexed() throws Exception {
        Document doc = index("text/html");
        assertEquals("nginx", doc.get("http:server"));
        assertEquals("https://example.com/page.html", doc.get(CacheIndexParser.CACHE_URL));
        assertEquals("https://example.com/page.html", doc.get("URL"));
        // unknown metadata read from the page is still not indexed
        assertNull(doc.get("html:generator"));
    }

    @Test
    public void testUnknownMetadataOfOtherTypesIsIndexed() throws Exception {
        Document doc = index("image/png");
        assertEquals("nginx", doc.get("http:server"));
        assertEquals("some editor", doc.get("html:generator"));
        assertEquals("https://example.com/page.html", doc.get(CacheIndexParser.CACHE_URL));
    }

}
