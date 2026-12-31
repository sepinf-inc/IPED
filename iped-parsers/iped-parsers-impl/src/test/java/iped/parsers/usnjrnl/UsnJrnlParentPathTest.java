package iped.parsers.usnjrnl;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.xml.sax.helpers.DefaultHandler;

import iped.data.IItemReader;
import iped.datasource.IDataSource;
import iped.properties.BasicProps;
import iped.search.IItemSearcher;
import iped.utils.SeekableFileInputStream;

/**
 * Checks the path given to a journal record when other items have the same MFT record and sequence of the parent
 * folder of its file, like the alternate data streams of that folder.
 */
public class UsnJrnlParentPathTest {

    private static final String FOLDER = "image.dd/vol_vol2/data/folder";
    private static final long RECORD = 1234;
    private static final int SEQUENCE = 5;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final IItemReader folder = item(FOLDER, true, false);

    @Test
    public void testOnlyTheFolderIsFound() throws Exception {
        assertEquals(FOLDER + "/file.txt", parsedPath(folder));
    }

    @Test
    public void testStreamOfTheFolder() throws Exception {
        checkFolderIsUsed(item(FOLDER + ":stream", false, false));
    }

    /** The Sleuth Kit gives the type of the folder to its streams. */
    @Test
    public void testStreamMarkedAsFolder() throws Exception {
        checkFolderIsUsed(item(FOLDER + ":stream", true, false));
    }

    @Test
    public void testSlackOfAStreamOfTheFolder() throws Exception {
        checkFolderIsUsed(item(FOLDER + ":stream-slack", false, true));
    }

    @Test
    public void testDeletedFolderWithActiveStream() throws Exception {
        IItemReader deleted = item(FOLDER, true, true);
        IItemReader stream = item(FOLDER + ":stream", false, false);
        assertEquals(FOLDER + "/file.txt", parsedPath(deleted, stream));
        assertEquals(FOLDER + "/file.txt", parsedPath(stream, deleted));
    }

    /** A deleted entry left in another folder may still refer to a folder that was moved. */
    @Test
    public void testActiveFolderIsPreferredToDeletedEntry() throws Exception {
        checkFolderIsUsed(item("image.dd/vol_vol2/old", true, true));
    }

    @Test
    public void testDeletedFolder() throws Exception {
        assertEquals(FOLDER + "/file.txt", parsedPath(item(FOLDER, true, true)));
    }

    /** The type of a deleted folder may be unknown, if its MFT record was reused. */
    @Test
    public void testDeletedFolderWithUnknownType() throws Exception {
        assertEquals(FOLDER + "/file.txt", parsedPath(item(FOLDER, false, true)));
    }

    @Test
    public void testNoParentIsFound() throws Exception {
        assertEquals("-", parsedPath());
    }

    /** The result can't depend on the order of the items in the index. */
    private void checkFolderIsUsed(IItemReader other) throws Exception {
        assertEquals("folder first", FOLDER + "/file.txt", parsedPath(folder, other));
        assertEquals("folder last", FOLDER + "/file.txt", parsedPath(other, folder));
    }

    private static IItemReader item(String path, boolean isDir, boolean deleted) {
        IItemReader item = mock(IItemReader.class);
        when(item.getPath()).thenReturn(path);
        when(item.isDir()).thenReturn(isDir);
        when(item.isDeleted()).thenReturn(deleted);
        when(item.getExtraAttribute(BasicProps.META_ADDRESS)).thenReturn(Long.toString(RECORD));
        when(item.getExtraAttribute(BasicProps.MFT_SEQUENCE)).thenReturn(Integer.toString(SEQUENCE));
        return item;
    }

    /** The path of the only record of a journal, when the search for its parent returns the given items. */
    private String parsedPath(IItemReader... found) throws Exception {
        File journal = tmp.newFile();
        Files.write(journal.toPath(), record("file.txt"));

        IDataSource dataSource = mock(IDataSource.class);
        when(dataSource.getUUID()).thenReturn("uuid");
        IItemReader item = mock(IItemReader.class);
        when(item.getDataSource()).thenReturn(dataSource);
        when(item.getExtraAttribute(BasicProps.FILESYSTEM_ID)).thenReturn("1");
        when(item.getSeekableInputStream()).thenAnswer(i -> new SeekableFileInputStream(journal));
        IItemSearcher searcher = mock(IItemSearcher.class);
        when(searcher.search(anyString())).thenReturn(Arrays.asList(found));

        AbstractPkgTest.EmbeddedUsnParser tracker = new AbstractPkgTest.EmbeddedUsnParser();
        ParseContext context = new ParseContext();
        context.set(IItemReader.class, item);
        context.set(IItemSearcher.class, searcher);
        context.set(Parser.class, tracker);

        UsnJrnlParser parser = new UsnJrnlParser();
        parser.setExtractEntries(true);
        try (TikaInputStream stream = TikaInputStream.get(journal.toPath())) {
            parser.parse(stream, new DefaultHandler(), new Metadata(), context);
        }
        List<Metadata> entries = tracker.metadata;
        assertEquals("report and record", 2, entries.size());
        return entries.get(1).get("FilePath");
    }

    /** A USN_RECORD_V2. */
    private static byte[] record(String name) {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_16LE);
        int length = (60 + nameBytes.length + 7) / 8 * 8;
        ByteBuffer b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(length).putShort((short) 2).putShort((short) 0);
        b.putLong(1L << 48 | 5000); // file reference
        b.putLong((long) SEQUENCE << 48 | RECORD); // parent reference
        b.putLong(4096); // USN
        b.putLong(132_000_000_000_000_000L); // time
        b.putInt(0x100).putInt(0).putInt(0).putInt(0x20); // FILE_CREATE, source, security id, attributes
        b.putShort((short) nameBytes.length).putShort((short) 60).put(nameBytes);
        return b.array();
    }
}
