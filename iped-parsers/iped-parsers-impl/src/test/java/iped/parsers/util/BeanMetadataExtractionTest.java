package iped.parsers.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import iped.parsers.ares.AresEntry;
import iped.parsers.emule.KnownMetEntry;
import iped.parsers.shareaza.AlbumFolder;

public class BeanMetadataExtractionTest {

    private final BeanMetadataExtraction bme = new BeanMetadataExtraction("p2p", "application/x-test");

    @Test
    public void testPropertiesAndText() {
        AresEntry entry = new AresEntry();
        entry.setHash("3caf8ead5f326604bfbc7eae5274a15fb7840d08");
        entry.setTitle("some title");

        assertEquals("sha-1:3caf8ead5f326604bfbc7eae5274a15fb7840d08", bme.parseQuery("sha-1:${hash}", entry));
        assertEquals("Share-Entry-[some title].dat", bme.parseQuery("Share-Entry-[${title}].dat", entry));
        assertEquals("some title/3caf8ead5f326604bfbc7eae5274a15fb7840d08", bme.parseQuery("${title}/${hash}", entry));
        assertEquals("no expression", bme.parseQuery("no expression", entry));
    }

    @Test
    public void testConditions() {
        AresEntry entry = new AresEntry();
        entry.setHash("3caf8ead5f326604bfbc7eae5274a15fb7840d08");

        entry.setShared(true);
        assertEquals("3caf8ead5f326604bfbc7eae5274a15fb7840d08", bme.parseQuery("${shared ? hash : null}", entry));
        assertEquals("sha-1:3caf8ead5f326604bfbc7eae5274a15fb7840d08", bme.parseQuery("${hash != null ? \"sha-1:\" + hash : null}", entry));

        // a null result is replaced by an empty string
        entry.setShared(false);
        assertEquals("", bme.parseQuery("${shared ? hash : null}", entry));
    }

    @Test
    public void testNullProperties() {
        // name and sent are null
        KnownMetEntry entry = new KnownMetEntry();
        entry.setHash("77481ddd95730681cba7686a8fa7e613");

        assertEquals("Known-Entry-[].met", bme.parseQuery("Known-Entry-[${name}].met", entry));
        assertEquals("", bme.parseQuery("${sent != null && sent ? hash : null}", entry));
        assertEquals("77481ddd95730681cba7686a8fa7e613", bme.parseQuery("${name != null ? name : hash}", entry));
    }

    @Test
    public void testStringUtilsFunction() {
        AlbumFolder album = new AlbumFolder();
        album.getAlbumFileIndexes().add(3);
        album.getAlbumFileIndexes().add(15);
        album.getAlbumFileIndexes().add(42);

        assertEquals("p2p\\:index:(3,15,42)", bme.parseQuery("p2p\\:index:(${str:join(albumFileIndexes, ',')})", album));
    }

    @Test
    public void testInvalidExpressionIsKept() {
        AresEntry entry = new AresEntry();

        assertEquals("${unknownProperty}", bme.parseQuery("${unknownProperty}", entry));
    }

}
