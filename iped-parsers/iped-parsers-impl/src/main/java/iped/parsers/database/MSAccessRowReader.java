package iped.parsers.database;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.healthmarketscience.jackcess.Column;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.impl.ByteUtil;
import com.healthmarketscience.jackcess.impl.ColumnImpl;
import com.healthmarketscience.jackcess.impl.IndexData;
import com.healthmarketscience.jackcess.impl.IndexImpl;
import com.healthmarketscience.jackcess.impl.JetFormat;
import com.healthmarketscience.jackcess.impl.NullMask;
import com.healthmarketscience.jackcess.impl.PageTypes;
import com.healthmarketscience.jackcess.impl.RowIdImpl;
import com.healthmarketscience.jackcess.impl.TableImpl;
import com.healthmarketscience.jackcess.impl.UsageMap;

/**
 * Reads the rows of a table of a MS Access database, also those after a damaged
 * row or page. The cursors of Jackcess 5.0.4 can't go on there: they return
 * rows of another page, or never return. They also take overwritten data for
 * rows without a hint.
 * <p>
 * It also decodes the values of the type Date/Time Extended, because Jackcess
 * only knows one of their three forms.
 */
class MSAccessRowReader {

    private static final int NO_PAGE = -1;

    // the limit of Access
    private static final int MAX_COLUMNS = 255;

    // the letters LVAL, instead of the page of a table, in a page with long texts or files
    private static final int LONG_VALUES = 0x4c41564c;

    // days, time of the day and number of its decimals, as Access reads them
    private static final Pattern EXTENDED_DATE = Pattern.compile("\\s*\\+?([0-9]+):\\s*\\+?([0-9]+):\\s*\\+?([0-9])");
    private static final LocalDateTime EXTENDED_DATE_BASE = LocalDateTime.of(1, 1, 1, 0, 0);

    // a calculated value has a header, which ends with the length of the value
    private static final int CALCULATED_VALUE_OFFSET = 20;

    private final TableImpl table;
    private final UsageMap.PageCursor pages;
    private final TableImpl.RowState rowState;
    private final int maxColumnCount;
    private int page = NO_PAGE;
    private int rowNumber;
    private RowIdImpl rowId;
    private boolean hasRows;

    MSAccessRowReader(Table table) {
        this.table = (TableImpl) table;
        pages = this.table.getOwnedPagesCursor();
        rowState = this.table.createRowState();
        int highestNumber = 0;
        for (Column column : table.getColumns()) {
            highestNumber = Math.max(highestNumber, ((ColumnImpl) column).getColumnNumber());
        }
        // includes deleted columns. If it is damaged, it must not hide the rows
        int storedCount = this.table.getMaxColumnCount();
        maxColumnCount = storedCount > highestNumber ? storedCount : MAX_COLUMNS;
    }

    /**
     * Moves to the next row, and returns false after the last one. If a row or page
     * is damaged, it throws an exception. The next call goes on with the next one.
     */
    boolean next() throws IOException {
        while (page != NO_PAGE || nextPage()) {
            rowId = new RowIdImpl(page, rowNumber++);
            boolean isPageUsable = false;
            try {
                ByteBuffer buffer = TableImpl.positionAtRowHeader(rowState, rowId);
                if (buffer == null) {
                    // the page has no more rows
                    checkPage();
                    page = NO_PAGE;
                    continue;
                }
                if (rowId.getRowNumber() == 0 && isPageOfAnotherTable(getTable(buffer))) {
                    throw new IOException("Damaged page " + page + " in the table " + table.getName());
                }
                isPageUsable = true;
                if (!rowState.isDeleted()) {
                    checkColumnCount();
                    hasRows = true;
                    return true;
                }
            } catch (IOException | RuntimeException e) {
                if (!isPageUsable) {
                    page = NO_PAGE;
                }
                throw e;
            }
        }
        boolean canBeLost = !hasRows && table.getRowCount() > 0;
        // reported only once
        hasRows = true;
        // the stored number of rows alone can be wrong in an undamaged database
        if (canBeLost && hasIndexEntries()) {
            throw new IOException("The rows of the table " + table.getName() + " can't be found");
        }
        return false;
    }

    private boolean hasIndexEntries() throws IOException {
        for (IndexImpl index : table.getIndexes()) {
            IndexData.EntryCursor entries = index.getIndexData().cursor();
            if (!entries.getNextEntry().equals(entries.getLastEntry())) {
                return true;
            }
        }
        return false;
    }

    private boolean nextPage() {
        // negative after the last one
        page = Math.max(pages.getNextPage(), NO_PAGE);
        rowNumber = 0;
        return page != NO_PAGE;
    }

    /**
     * Jackcess takes an overwritten page for one without rows, and doesn't notice a
     * wrong number of rows. The header of the page also has the size of the free
     * space between the places of the rows and the last row.
     */
    private void checkPage() throws IOException {
        JetFormat format = table.getFormat();
        ByteBuffer buffer = readPage(page);
        if (buffer.get(0) == MSAccessPageChecker.UNUSED_PAGE_TYPE && table.getRowCount() == 0) {
            return;
        }
        int rows = buffer.getShort(format.OFFSET_NUM_ROWS_ON_DATA_PAGE);
        int freeSpace = TableImpl.findRowEnd(buffer, rows, format) - TableImpl.getRowStartOffset(rows, format);
        if (buffer.get(0) != PageTypes.DATA || getTable(buffer) != table.getTableDefPageNumber()
                || buffer.getShort(format.OFFSET_FREE_SPACE) != freeSpace) {
            throw new IOException("Damaged page " + page + " in the table " + table.getName());
        }
    }

    /**
     * Returns the page with the definition of the table, which the header names.
     */
    private static int getTable(ByteBuffer page) {
        return page.getInt(MSAccessPageChecker.TABLE_OFFSET);
    }

    /**
     * If the number in the header of a page doesn't belong to anything else, only the
     * number is damaged, and the rows can still be read.
     */
    private boolean isPageOfAnotherTable(int definitionPage) throws IOException {
        if (definitionPage == table.getTableDefPageNumber()) {
            return false;
        }
        try {
            return definitionPage == LONG_VALUES || readPage(definitionPage).get(0) == PageTypes.TABLE_DEF;
        } catch (ClosedChannelException e) {
            // the parsing was interrupted
            throw e;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * A row begins with the number of its columns. Jackcess takes an area of zeros
     * for a row without values.
     */
    private void checkColumnCount() throws IOException {
        int count = ByteUtil.getUnsignedVarInt(TableImpl.positionAtRowData(rowState, rowId),
                table.getFormat().SIZE_ROW_COLUMN_COUNT);
        if (count == 0 || count > maxColumnCount) {
            throw new IOException("Damaged row in the table " + table.getName());
        }
    }

    private ByteBuffer readPage(int page) throws IOException {
        ByteBuffer buffer = table.getPageChannel().createPageBuffer();
        table.getPageChannel().readPage(buffer, page);
        return buffer;
    }

    /**
     * Returns the value of a column in the current row.
     */
    Object getValue(Column column) throws IOException {
        return column.getType() == DataType.EXT_DATE_TIME ? readExtendedDate((ColumnImpl) column)
                : table.getRowValue(rowState, rowId, (ColumnImpl) column);
    }

    /**
     * Date/Time Extended is stored as text: the days since 0001-01-01, the time of
     * the day and the number of its decimals. How many digits they have depends on
     * how the value was written, for example with SQL or in a form of Access.
     */
    private LocalDateTime readExtendedDate(ColumnImpl column) throws IOException {
        NullMask nullMask = rowState.getNullMask(TableImpl.positionAtRowData(rowState, rowId));
        if (nullMask.isNull(column)) {
            return null;
        }
        ByteBuffer data = TableImpl.positionAtRowData(rowState, rowId);
        int position = data.position();
        if (column.isVariableLength()) {
            // the places of these values stand at the end of the row
            int place = data.limit() - nullMask.byteSize() - 4 - 2 * column.getVarLenTableIndex();
            position += data.getShort(place);
            if (data.position() + data.getShort(place - 2) <= position) {
                return null;
            }
        } else {
            position += table.getFormat().OFFSET_COLUMN_FIXED_DATA_ROW_OFFSET + column.getFixedDataOffset();
        }
        if (column.isCalculated()) {
            position += CALCULATED_VALUE_OFFSET;
            if (data.getInt(position - 4) == 0) {
                return null;
            }
        }
        data.position(position);
        byte[] text = new byte[Math.min(data.remaining(), DataType.EXT_DATE_TIME.getFixedSize())];
        data.get(text);
        // Access ignores the bytes after the last number
        Matcher numbers = EXTENDED_DATE.matcher(new String(text, StandardCharsets.US_ASCII));
        if (!numbers.lookingAt()) {
            throw new IOException("Damaged Date/Time Extended value in the table " + table.getName());
        }
        BigDecimal seconds = new BigDecimal(new BigInteger(numbers.group(2)), Integer.parseInt(numbers.group(3)));
        return EXTENDED_DATE_BASE.plusDays(Long.parseLong(numbers.group(1))).plusSeconds(seconds.longValue())
                .plusNanos(seconds.remainder(BigDecimal.ONE).movePointRight(9).longValue());
    }

}
