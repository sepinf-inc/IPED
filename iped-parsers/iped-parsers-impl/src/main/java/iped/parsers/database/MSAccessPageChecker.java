package iped.parsers.database;

import java.io.IOException;
import java.nio.ByteBuffer;

import com.healthmarketscience.jackcess.impl.ByteUtil;
import com.healthmarketscience.jackcess.impl.CodecHandler;
import com.healthmarketscience.jackcess.impl.DefaultCodecProvider;
import com.healthmarketscience.jackcess.impl.JetFormat;
import com.healthmarketscience.jackcess.impl.PageChannel;
import com.healthmarketscience.jackcess.impl.PageTypes;
import com.healthmarketscience.jackcess.impl.TableImpl;

/**
 * Checks the pages of a MS Access database when they are read, after their
 * decryption. Jackcess 5.0.4 doesn't notice an overwritten page everywhere, for
 * example in the middle of a long text or a file. It can also stay at a damaged
 * row, or follow a damaged pointer forever.
 */
class MSAccessPageChecker extends DefaultCodecProvider.DummyHandler {

    // was seen in the list of the pages of an empty table
    static final int UNUSED_PAGE_TYPE = 9;

    // the header of a page names the page with the definition of its table
    static final int TABLE_OFFSET = 4;

    private static final short DELETED_ROW = (short) 0x8000;
    private static final int POINTER_SIZE = 4;

    private final CodecHandler decoder;
    private final PageChannel channel;
    private final JetFormat format;
    private final long pageCount;
    private final MSAccessExtractor extractor;
    // rows are often moved to the same page as the one before, so it is kept
    private final ByteBuffer newPage;
    private int newPageNumber;
    private boolean isFollowingPointer;

    MSAccessPageChecker(CodecHandler decoder, PageChannel channel, long fileLength, MSAccessExtractor extractor) {
        this.decoder = decoder;
        this.channel = channel;
        this.format = channel.getFormat();
        this.pageCount = fileLength / format.PAGE_SIZE;
        this.extractor = extractor;
        this.newPage = channel.createPageBuffer();
    }

    @Override
    public boolean canDecodeInline() {
        return decoder.canDecodeInline();
    }

    @Override
    public void decodePage(ByteBuffer encodedPage, ByteBuffer page, int pageNumber) throws IOException {
        decoder.decodePage(encodedPage, page, pageNumber);
        if (isFollowingPointer) {
            return;
        }
        // the first byte is the type of the page
        byte type = page.get(0);
        boolean isKnown = type >= PageTypes.DATA && type <= PageTypes.USAGE_MAP || type == UNUSED_PAGE_TYPE;
        if (!isKnown || type == PageTypes.DATA && removeDamagedRows(page)) {
            extractor.addError(new IOException("Damaged page " + pageNumber));
        }
    }

    /**
     * Marks the rows that can't be read as deleted, so Jackcess leaves them out.
     */
    private boolean removeDamagedRows(ByteBuffer page) throws IOException {
        boolean isDamaged = false;
        int rows = page.getShort(format.OFFSET_NUM_ROWS_ON_DATA_PAGE);
        int lowestStart = format.PAGE_SIZE;
        int end = format.PAGE_SIZE;
        for (int i = 0; i < rows; i++) {
            int place = TableImpl.getRowStartOffset(i, format);
            if (place >= lowestStart) {
                // the page begins with the places of its rows, which are filled in from its
                // end. If both meet, the number of rows is too high
                page.putShort(format.OFFSET_NUM_ROWS_ON_DATA_PAGE, (short) i);
                return true;
            }
            short flags = page.getShort(place);
            int start = TableImpl.cleanRowStart(flags);
            boolean isReadable = start > place && start <= end && end <= format.PAGE_SIZE;
            if (isReadable) {
                lowestStart = start;
                if (TableImpl.isOverflowRow(flags) && !TableImpl.isDeletedRow(flags)) {
                    isReadable = end - start >= POINTER_SIZE && isPointerRight(page, start);
                }
            }
            if (!isReadable && !TableImpl.isDeletedRow(flags)) {
                page.putShort(place, (short) (flags | DELETED_ROW));
                isDamaged = true;
            }
            // the next row ends where this one begins
            end = start;
        }
        return isDamaged;
    }

    /**
     * A moved row leaves one pointer behind. It leads to another page of the table,
     * where the row is marked as deleted.
     */
    private boolean isPointerRight(ByteBuffer page, int pointer) throws IOException {
        int row = ByteUtil.getUnsignedByte(page, pointer);
        int pageNumber = ByteUtil.get3ByteInt(page, pointer + 1);
        if (pageNumber == 0 || pageNumber >= pageCount) {
            return false;
        }
        if (pageNumber != newPageNumber) {
            // unknown if it can't be read
            newPageNumber = 0;
            isFollowingPointer = true;
            try {
                channel.readPage(newPage, pageNumber);
            } finally {
                isFollowingPointer = false;
            }
            newPageNumber = pageNumber;
        }
        if (newPage.get(0) != PageTypes.DATA || newPage.getInt(TABLE_OFFSET) != page.getInt(TABLE_OFFSET)
                || row >= newPage.getShort(format.OFFSET_NUM_ROWS_ON_DATA_PAGE)) {
            return false;
        }
        short flags = newPage.getShort(TableImpl.getRowStartOffset(row, format));
        int end = TableImpl.findRowEnd(newPage, row, format);
        return TableImpl.isDeletedRow(flags) && !TableImpl.isOverflowRow(flags)
                && TableImpl.cleanRowStart(flags) < end && end <= format.PAGE_SIZE;
    }

}
