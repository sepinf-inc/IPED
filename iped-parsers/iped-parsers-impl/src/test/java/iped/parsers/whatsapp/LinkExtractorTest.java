package iped.parsers.whatsapp;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

import java.io.BufferedInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.io.FileUtils;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.mockito.MockedConstruction;

import iped.data.IItemReader;
import iped.parsers.standard.StandardParser;
import iped.search.IItemSearcher;
import iped.utils.SeekableFileInputStream;

/**
 * Tests getting the media links from a database with a link that is only in its
 * WAL. Nothing is downloaded, as the creation of the downloaders is mocked.
 */
public class LinkExtractorTest extends AbstractPkgTest {

    private static final String LINK = "https://mmg.whatsapp.net/v/t62.7118-24/test?ccb=11-4&oh=01_TEST&oe=5E0BE100";

    private Path dir;
    private Path db;
    private Path wal;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        dir = Files.createTempDirectory("link-extractor-test");
        Path source = Files.createDirectory(dir.resolve("source")).resolve("msgstore.db");
        Files.copy(getFile("test-files/test_whatsAppMsgStore.db").toPath(), source);
        // files in a subfolder of the temp folder are handled as original files
        Path evidence = Files.createDirectory(dir.resolve("evidence"));
        db = evidence.resolve("msgstore.db");
        wal = evidence.resolve("msgstore.db-wal");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + source)) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA journal_mode=WAL");
            }
            insertMediaMessage(conn);
            // copied before closing the connection, as it deletes the WAL
            Files.copy(source, db);
            Files.copy(Path.of(source + "-wal"), wal);
        }
        System.setProperty(WhatsAppParser.DOWNLOAD_MEDIA_FILES_PROP, "true");
    }

    @Override
    protected void tearDown() throws Exception {
        System.clearProperty(WhatsAppParser.DOWNLOAD_MEDIA_FILES_PROP);
        FileUtils.deleteDirectory(dir.toFile());
        super.tearDown();
    }

    private static void insertMediaMessage(Connection conn) throws Exception {
        String hash = Base64.getEncoder().encodeToString(new byte[32]);
        try (PreparedStatement stmt = conn.prepareStatement(
                "INSERT INTO messages (key_remote_jid, key_from_me, key_id, status, timestamp, media_url, media_mime_type, media_wa_type, media_size, media_hash) "
                        + "SELECT key_remote_jid, 0, 'LINKTEST', 0, timestamp, ?, 'image/jpeg', '1', 1000, ? FROM messages "
                        + "WHERE data IS NOT NULL AND key_remote_jid LIKE '%s.whatsapp.net' LIMIT 1")) {
            stmt.setString(1, LINK);
            stmt.setString(2, hash);
            assertEquals(1, stmt.executeUpdate());
        }
        try (PreparedStatement stmt = conn.prepareStatement(
                "INSERT INTO message_media (message_row_id, message_url, file_hash, mime_type, media_key) "
                        + "SELECT _id, media_url, media_hash, media_mime_type, ? FROM messages WHERE key_id = 'LINKTEST'")) {
            stmt.setBytes(1, new byte[32]);
            assertEquals(1, stmt.executeUpdate());
        }
    }

    /**
     * Parses the database and returns the links found.
     * 
     * @param itemFile
     *            file returned by the item: the original one or a temporary copy
     */
    private List<String> getLinks(int id, File itemFile) throws Exception {
        IItemReader walItem = mock(IItemReader.class);
        when(walItem.getName()).thenReturn(wal.getFileName().toString());
        when(walItem.getBufferedInputStream()).thenAnswer(inv -> new BufferedInputStream(Files.newInputStream(wal)));

        IItemReader item = mock(IItemReader.class);
        when(item.getId()).thenReturn(id);
        when(item.getName()).thenReturn(db.getFileName().toString());
        when(item.getPath()).thenReturn("evidence/msgstore.db");
        when(item.getMediaType()).thenReturn(WhatsAppParser.MSG_STORE);
        when(item.getLength()).thenReturn(itemFile.length());
        when(item.getTempFile()).thenReturn(itemFile);
        when(item.getSeekableInputStream()).thenAnswer(inv -> new SeekableFileInputStream(itemFile));
        when(item.getBufferedInputStream())
                .thenAnswer(inv -> new BufferedInputStream(Files.newInputStream(itemFile.toPath())));

        IItemSearcher searcher = mock(IItemSearcher.class);
        when(searcher.escapeQuery(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(searcher.searchIterable(anyString())).thenReturn(Collections.emptyList());
        when(searcher.search(anyString()))
                .thenAnswer(inv -> inv.<String>getArgument(0).contains("msgstore.db-wal") ? Arrays.asList(walItem)
                        : Collections.emptyList());

        ParseContext context = getContext("test-files/test_whatsAppMsgStore.db");
        context.set(IItemReader.class, item);
        context.set(IItemSearcher.class, searcher);

        Metadata metadata = new Metadata();
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, WhatsAppParser.MSG_STORE.toString());
        WhatsAppParser parser = new WhatsAppParser();
        parser.setMergeBackups(false);
        parser.getSupportedTypes(context);

        List<String> links = Collections.synchronizedList(new ArrayList<>());
        try (MockedConstruction<LinkDownloader> downloaders = mockConstruction(LinkDownloader.class,
                (downloader, construction) -> links.add((String) construction.arguments().get(0)));
                TikaInputStream stream = TikaInputStream.get(Files.newInputStream(itemFile.toPath()))) {
            parser.parse(stream, new BodyContentHandler(-1), metadata, context);
        }
        return links;
    }

    @Test
    public void testOriginalFilesAreNotChanged() throws Exception {
        byte[] dbContent = Files.readAllBytes(db);
        byte[] walContent = Files.readAllBytes(wal);

        assertEquals(Arrays.asList(LINK), getLinks(3313001, db.toFile()));

        try (Stream<Path> files = Files.list(db.getParent())) {
            assertEquals(Arrays.asList("msgstore.db", "msgstore.db-wal"),
                    files.map(f -> f.getFileName().toString()).sorted().collect(Collectors.toList()));
        }
        assertTrue(Arrays.equals(dbContent, Files.readAllBytes(db)));
        assertTrue(Arrays.equals(walContent, Files.readAllBytes(wal)));
    }

    @Test
    public void testLinkFromWalOfDatabaseInsideContainer() throws Exception {
        // the file extracted from a container does not have the WAL next to it
        Path extracted = Files.createDirectory(dir.resolve("extracted")).resolve("iped.tmp");
        Files.copy(db, extracted);

        assertEquals(Arrays.asList(LINK), getLinks(3313002, extracted.toFile()));
    }
}
