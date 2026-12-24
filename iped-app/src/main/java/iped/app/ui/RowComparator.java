/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.app.ui;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Comparator;
import java.util.HashSet;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.util.NumericUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemId;
import iped.data.IMultiBookmarks;
import iped.engine.search.DocValuesSortKeys;
import iped.engine.search.DocValuesSortKeys.DocRanks;
import iped.engine.search.TimelineResults.TimeItemId;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.properties.BasicProps;
import iped.search.IMultiSearchResult;

public class RowComparator implements Comparator<Integer> {

    private static Logger LOGGER = LoggerFactory.getLogger(RowComparator.class);

    /**
     * Results with up to this fraction of the case items are sorted by the doc
     * values of their own items, when the field ranks of all items are not
     * loaded yet.
     */
    private static final int SMALL_RESULTS_FRACTION = 16;

    private int col;
    private boolean bookmarkCol = false;
    private boolean scoreCol = false;

    private volatile static LeafReader atomicReader;

    private App app = App.get();

    private String field;
    private HashSet<String> fieldsToLoad = new HashSet<String>();
    private boolean isIntegerNumber = false;
    private boolean isRealNumber = false;
    private boolean isTimeStamp = false;
    private boolean isTimeEvent = false;

    private DocValuesSortKeys.Type docValuesType = DocValuesSortKeys.Type.NONE;

    // ranks of all items by the field, loaded on first use
    private volatile DocRanks docRanks;
    private volatile boolean docRanksFailed;

    // keys of all the rows of small results, read from the values of their
    // items: sorting them again by this column, or by another one with this as
    // the second key, doesn't read the values again until a search replaces
    // the results
    private volatile RowKeys rowKeys;

    private static final class RowKeys {

        private final WeakReference<IMultiSearchResult> results;
        private final int[] keys;

        private RowKeys(IMultiSearchResult results, int[] keys) {
            this.results = new WeakReference<>(results);
            this.keys = keys;
        }
    }

    public RowComparator(int col) {
        this.col = col;

        if (col >= ResultTableModel.fixedCols.length) {
            col -= ResultTableModel.fixedCols.length;
            String[] fields = ResultTableModel.fields;

            if (fields[col].equals(ResultTableModel.BOOKMARK_COL))
                bookmarkCol = true;

            else if (fields[col].equals(ResultTableModel.SCORE_COL))
                scoreCol = true;

            else
                init(fields[col]);
        }
    }

    private void init(String indexedField) {
        field = indexedField;
        fieldsToLoad.add(field);

        isIntegerNumber = IndexItem.isIntegerNumber(field);
        isRealNumber = IndexItem.isRealNumber(field);

        isTimeStamp = BasicProps.TIMESTAMP.equals(field);
        isTimeEvent = BasicProps.TIME_EVENT.equals(field);

        atomicReader = app.appCase.getLeafReader();
        docValuesType = DocValuesSortKeys.getType(app.appCase.getReader(), field);
    }

    /**
     * Returns the ranks of all items by the field, loading them on first use,
     * or null if they couldn't be loaded.
     */
    private DocRanks getDocRanks() {
        DocRanks ranks = docRanks;
        if (ranks == null && !docRanksFailed) {
            synchronized (this) {
                ranks = docRanks;
                if (ranks == null && !docRanksFailed) {
                    try {
                        LOGGER.info("Loading sort data for Column {}...", field);
                        long t = System.currentTimeMillis();
                        ranks = DocValuesSortKeys.loadDocRanks(app.appCase.getReader(), field);
                        LOGGER.info("Loading sort data for Column {} took {}ms", field,
                                System.currentTimeMillis() - t);
                    } catch (CancellationException e) {
                        throw e;
                    } catch (IOException | RuntimeException e) {
                        LOGGER.error("Error loading sort data for Column " + field, e);
                    }
                    if (ranks == null) {
                        docRanksFailed = true;
                    }
                    docRanks = ranks;
                }
            }
        }
        return ranks;
    }

    /**
     * Returns the most memory this comparator can keep, in bytes: the ranks of all
     * items and the keys of the rows of small results.
     */
    static long getMaxMemoryUsage() {
        long maxDoc = App.get().appCase.getReader().maxDoc();
        return 4 * maxDoc + 4 * (maxDoc / SMALL_RESULTS_FRACTION);
    }

    /**
     * Returns int keys that sort the given rows of the results like this
     * comparator, or null if the rows must be sorted by compare(). The keys must
     * not be modified: they can be kept for the next sorts.
     */
    public int[] getSortKeys(IMultiSearchResult results, int[] rows) throws IOException {
        int n = rows.length;
        if (col == 1) {
            int[] keys = new int[n];
            // checked items first
            IntStream.range(0, n).parallel().forEach(i -> keys[i] = app.appCase.getMultiBookmarks()
                    .isChecked(results.getItem(rows[i])) ? 0 : 1);
            return keys;
        }
        if (scoreCol) {
            // same order as Float.compare()
            int[] keys = new int[n];
            IntStream.range(0, n).parallel()
                    .forEach(i -> keys[i] = NumericUtils.floatToSortableInt(results.getScore(rows[i])));
            return keys;
        }
        if (bookmarkCol) {
            IMultiBookmarks bookmarks = app.appCase.getMultiBookmarks();
            String[] values = new String[n];
            IntStream.range(0, n).parallel().forEach(i -> {
                IItemId item = results.getItem(rows[i]);
                // most items have no bookmark: don't build their empty lists
                values[i] = bookmarks.hasBookmark(item) ? Util.concatStrings(bookmarks.getBookmarkList(item)) : "";
            });
            return DocValuesSortKeys.denseRanks(values, Comparator.nullsFirst(Comparator.naturalOrder()));
        }
        if (field == null) {
            return null;
        }
        if ((isTimeStamp || isTimeEvent)
                && IntStream.of(rows).allMatch(row -> results.getItem(row) instanceof TimeItemId)) {
            // timeline rows carry the ord of their own event
            int[] keys = new int[n];
            IntStream.range(0, n).parallel().forEach(i -> {
                TimeItemId item = (TimeItemId) results.getItem(rows[i]);
                keys[i] = isTimeStamp ? item.getTimeStampOrd() : item.getTimeEventOrd();
            });
            return keys;
        }
        if (docValuesType == DocValuesSortKeys.Type.NONE) {
            return null;
        }
        // all the rows of results are their model indexes, in order
        boolean allRows = n == results.getLength();
        RowKeys kept = rowKeys;
        if (kept != null) {
            if (allRows && kept.results.get() == results) {
                return kept.keys;
            }
            rowKeys = null;
        }
        int[] luceneIds = new int[n];
        IntStream.range(0, n).parallel().forEach(i -> luceneIds[i] = app.appCase.getLuceneId(results.getItem(rows[i])));
        IndexReader reader = app.appCase.getReader();
        if (docRanks == null && n <= reader.maxDoc() / SMALL_RESULTS_FRACTION) {
            long t = System.currentTimeMillis();
            int[] ranks = DocValuesSortKeys.getRanks(reader, field, luceneIds);
            if (ranks != null) {
                LOGGER.info("Loading sort data of {} items for Column {} took {}ms", n, field,
                        System.currentTimeMillis() - t);
                if (allRows) {
                    rowKeys = new RowKeys(results, ranks);
                }
                return ranks;
            }
        }
        DocRanks ranks = getDocRanks();
        return ranks == null ? null : ranks.get(luceneIds);
    }

    public static int[] getLocalizedCategoryOrd(SortedSetDocValues ssdv) throws IOException {
        return DocValuesSortKeys.getLocalizedCategoryOrd(ssdv);
    }

    public static boolean isNewIndexReader() {
        return atomicReader != App.get().appCase.getLeafReader();
    }

    public boolean isStringComparator() {
        return docValuesType == DocValuesSortKeys.Type.SORTED || docValuesType == DocValuesSortKeys.Type.SORTED_SET
                || bookmarkCol;
    }

    @Override
    public final int compare(Integer a, Integer b) {

        if (Thread.currentThread().isInterrupted())
            throw new RuntimeException(Messages.getString("RowComparator.SortCanceled")); //$NON-NLS-1$

        if (scoreCol)
            return Float.compare(app.ipedResult.getScore(a), app.ipedResult.getScore(b));

        IItemId itemA = app.ipedResult.getItem(a);
        IItemId itemB = app.ipedResult.getItem(b);

        if (col == 1) {
            if (app.appCase.getMultiBookmarks().isChecked(itemA) == app.appCase.getMultiBookmarks().isChecked(itemB))
                return 0;
            else if (app.appCase.getMultiBookmarks().isChecked(itemA) == true)
                return -1;
            else
                return 1;

        } else if (bookmarkCol) {
            return Util.concatStrings(app.appCase.getMultiBookmarks().getBookmarkList(itemA)).compareTo(Util.concatStrings(app.appCase.getMultiBookmarks().getBookmarkList(itemB)));

        } else if (isTimeStamp && itemA instanceof TimeItemId) {
            int ordA = ((TimeItemId) itemA).getTimeStampOrd();
            int ordB = ((TimeItemId) itemB).getTimeStampOrd();
            return Integer.compare(ordA, ordB);

        } else if (isTimeEvent && itemA instanceof TimeItemId) {
            int ordA = ((TimeItemId) itemA).getTimeEventOrd();
            int ordB = ((TimeItemId) itemB).getTimeEventOrd();
            return Integer.compare(ordA, ordB);
        }

        a = app.appCase.getLuceneId(itemA);
        b = app.appCase.getLuceneId(itemB);

        DocRanks ranks = null;
        if (docValuesType != DocValuesSortKeys.Type.NONE) {
            try {
                ranks = getDocRanks();
            } catch (CancellationException e) {
                throw new RuntimeException(Messages.getString("RowComparator.SortCanceled"));
            }
        }
        if (ranks != null) {
            return Integer.compare(ranks.get(a), ranks.get(b));
        }

        // On demand sorting if DocValues does not exist for this field (much slower)
        try {
            Document doc1 = app.appCase.storedFields().document(a, fieldsToLoad);
            Document doc2 = app.appCase.storedFields().document(b, fieldsToLoad);

            String v1 = doc1.get(field);
            String v2 = doc2.get(field);

            if (v1 == null || v1.isEmpty()) {
                if (v2 == null || v2.isEmpty())
                    return 0;
                else
                    return -1;
            } else if (v2 == null || v2.isEmpty())
                return 1;

            if (isIntegerNumber) {
                long l1 = Long.parseLong(v1);
                long l2 = Long.parseLong(v2);
                return Long.compare(l1, l2);
            }
            if (isRealNumber) {
                double d1 = Double.parseDouble(v1);
                double d2 = Double.parseDouble(v2);
                return Double.compare(d1, d2);
            }

            return v1.compareTo(v2);

        } catch (IOException e) {
            e.printStackTrace();
            return 0;
        }

    }

}
