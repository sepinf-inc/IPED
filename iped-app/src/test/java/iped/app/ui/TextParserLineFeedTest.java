package iped.app.ui;

import static org.junit.Assert.assertEquals;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import iped.parsers.standard.StandardParser;
import iped.viewers.ATextViewer;

public class TextParserLineFeedTest {

    /**
     * Offsets (in chars) where new rows start, found the way TextParser scans its
     * UTF-32BE fragments: the position after each line feed.
     */
    private static List<Integer> lineBreaks(String text) {
        byte[] data = text.getBytes(Charset.forName(ATextViewer.TEXT_ENCODING));
        List<Integer> result = new ArrayList<>();
        for (int i = ATextViewer.CHAR_BYTE_COUNT - 1; i < data.length - 1; i += ATextViewer.CHAR_BYTE_COUNT) {
            if (TextParser.isLineFeed(data, i)) {
                result.add((i + 1) / ATextViewer.CHAR_BYTE_COUNT);
            }
        }
        return result;
    }

    @Test
    public void recognizesEachMetadataBlockWithoutChangingBodyLines() {
        TextParser.MetadataRows rows = new TextParser.MetadataRows();
        String header = StandardParser.METADATA_HEADER + "\n";
        String footer = StandardParser.METADATA_FOOTER + "\n";
        rows.accept("Message: before\n" + header + "image:Height: 220\n" + footer
                + "Time: 12:34\n" + header + "image:Width: 320\n" + footer
                + "URL: https://example.org\n" + header + "dc:title: Report\n" + footer, 0);
        for (int row = 0; row <= 12; row++) {
            assertEquals("row " + row, row == 2 || row == 6 || row == 10, rows.contains(row));
        }
    }

    @Test
    public void embeddedBlocksMayUseTheParserProcessLocaleAndIndentation() {
        TextParser.MetadataRows rows = new TextParser.MetadataRows();
        String footer = StandardParser.METADATA_FOOTER;
        rows.accept("Subject: body\n  META", 0);
        rows.accept("DATA:\r\n  image:Height: 220\n  " + footer + "\r\nTime: 12:34\n"
                + "METADADOS:\nContent-Encoding: UTF-8\n" + footer + "\n"
                + "البيانات الوصفية:\nimage:Width: 320\n" + footer + "\n", 1);
        for (int row = 0; row <= 10; row++) {
            assertEquals("row " + row, row == 2 || row == 6 || row == 9, rows.contains(row));
        }
    }

    @Test
    public void handlesSplitHighlightedDelimitersAndIncompleteBlocks() {
        TextParser.MetadataRows rows = new TextParser.MetadataRows();
        String header = StandardParser.METADATA_HEADER;
        String footer = StandardParser.METADATA_FOOTER;
        rows.accept(ATextViewer.HIGHLIGHT_START_TAG + header.substring(0, 2) + ATextViewer.HIGHLIGHT_END_TAG, 0);
        rows.accept(header.substring(2) + "\nimage:Height: 220\n" + footer.substring(0, 5), 1);
        rows.accept(footer.substring(5) + "\nSubject: text\n" + header + "\nNote: body\n", 3);
        for (int row = 0; row <= 6; row++) {
            assertEquals("row " + row, row == 2, rows.contains(row));
        }
    }

    @Test
    public void testOnlyRealLineFeedsBreakLines() {
        // 上 (U+4E0A), ช (U+0E0A) and Њ (U+040A) have a 0x0A byte in UTF-32BE
        assertEquals(Arrays.asList(5), lineBreaks("上海ชЊ\nabc"));
        // the whole Gujarati block (U+0A80-U+0AFF) has a 0x0A byte at a misaligned position
        assertEquals(Arrays.asList(), lineBreaks("ઊંટ રણમાં ચાલે છે"));
        assertEquals(Arrays.asList(2, 4), lineBreaks("a\nb\nc"));
    }
}
