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

import java.awt.Dialog;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

import javax.swing.RowSorter;
import javax.swing.SortOrder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.parallelsorter.ParallelTableRowSorter;
import iped.engine.search.DocValuesSortKeys;
import iped.search.IMultiSearchResult;
import iped.viewers.api.CancelableWorker;
import iped.viewers.api.events.RowSorterTableDataChange;
import iped.viewers.util.ProgressDialog;

public class ResultTableRowSorter extends ParallelTableRowSorter<ResultTableSortModel> {

    /**
     * Comparators kept at least. More are kept while their most memory, the ranks
     * of all items by their columns, fits in a fraction of the heap, so that
     * sorting by more columns doesn't load the ranks again (#1079).
     */
    private static final int MIN_COMPARATOR_CACHE = 3;

    private static final int COMPARATOR_CACHE_HEAP_FRACTION = 16;

    private static Logger logger = LoggerFactory.getLogger(ResultTableRowSorter.class);

    private static volatile Map<Integer, RowComparator> comparatorCache = new LinkedHashMap<Integer, RowComparator>(16, 0.75f, true) {
        /**
         * 
         */
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, RowComparator> eldest) {
            return this.size() > getMaxComparatorCache();
        }
    };

    private static int getMaxComparatorCache() {
        long budget = Runtime.getRuntime().maxMemory() / COMPARATOR_CACHE_HEAP_FRACTION;
        long max = budget / Math.max(1, RowComparator.getMaxMemoryUsage());
        return (int) Math.min(Math.max(MIN_COMPARATOR_CACHE, max), Integer.MAX_VALUE);
    }

    public ResultTableRowSorter() {
        super(new ResultTableSortModel());
        this.setSortable(0, false);
        this.setMaxSortKeys(2);
    }

    @Override
    public Comparator<?> getComparator(int column) {
        if (RowComparator.isNewIndexReader())
            comparatorCache.clear();
        RowComparator comp = comparatorCache.get(column);
        if (comp == null) {
            comp = new RowComparator(column);
            comparatorCache.put(column, comp);
        }
        return comp;
    }

    @Override
    protected boolean useToString(int column) {
        return false;
    }

    /**
     * Sorts by int keys of the rows instead of comparing them (#1079).
     */
    @Override
    protected int[] sortModelIndexes(int[] modelIndexes, SortKey[] sortKeys) {
        try {
            IMultiSearchResult results = App.get().ipedResult;
            if (modelIndexes.length > 0 && modelIndexes[modelIndexes.length - 1] >= results.getLength()) {
                // a search replaced the results while their rows were sorted in
                // background: leave the rows as they are, the table sorts the new
                // results instead
                return modelIndexes;
            }
            List<int[]> keys = new ArrayList<>();
            List<Boolean> desc = new ArrayList<>();
            for (SortKey sortKey : sortKeys) {
                if (sortKey.getSortOrder() == SortOrder.UNSORTED) {
                    // model order breaks the ties
                    break;
                }
                RowComparator comparator = (RowComparator) getComparator(sortKey.getColumn());
                int[] columnKeys = comparator.getSortKeys(results, modelIndexes);
                if (columnKeys == null) {
                    return null;
                }
                keys.add(columnKeys);
                desc.add(sortKey.getSortOrder() == SortOrder.DESCENDING);
            }
            if (keys.isEmpty()) {
                return modelIndexes;
            }
            boolean[] reverse = new boolean[desc.size()];
            for (int i = 0; i < reverse.length; i++) {
                reverse[i] = desc.get(i);
            }
            int[] order = DocValuesSortKeys.sortRows(keys.toArray(new int[0][]), reverse);
            int[] sorted = new int[order.length];
            for (int i = 0; i < order.length; i++) {
                sorted[i] = modelIndexes[order[i]];
            }
            return sorted;

        } catch (CancellationException e) {
            throw new RuntimeException(Messages.getString("RowComparator.SortCanceled"));

        } catch (Exception e) {
            logger.error("Error sorting by row keys, comparing rows instead", e);
            return null;
        }
    }

    /**
     * Set while the table is told that the rows were sorted in background: it
     * calls allRowsChanged(), which would sort them again in the event thread.
     * Not set if the results changed while they were sorted.
     */
    private boolean rowsJustSorted;

    /**
     * Set while the rows were sorted and the selection, which the table empties, was
     * not restored yet: the item selected is still the same. Only used by the event
     * thread.
     */
    static boolean restoringSelection;

    @Override
    public void allRowsChanged() {
        if (rowsJustSorted) {
            return;
        }
        super.allRowsChanged();
    }

    @Override
    public void setSortKeys(final List<? extends SortKey> sortKeys) {
        List<? extends SortKey> oldSortKeys = super.getSortKeys();
        if ((oldSortKeys == sortKeys) || (oldSortKeys.size() == 0 && sortKeys == null)) {
            return;
        }
        if (sortKeys == null) {
            super.setSortKeys(null);
            App.get().resultsModel.fireTableChanged(new RowSorterTableDataChange(App.get().resultsModel));
        } else {
            BackgroundSort backgroundSort = new BackgroundSort(sortKeys);
            backgroundSort.execute();
        }
    }

    public void setSortKeysSuper(final List<? extends SortKey> sortKeys) {
        super.setSortKeys(sortKeys);
    }

    static class BackgroundSort extends CancelableWorker {

        ProgressDialog progressMonitor;
        List<? extends SortKey> sortKeys;
        ResultTableRowSorter sorter = new ResultTableRowSorter();

        // the results when the sort was requested
        private IMultiSearchResult results = App.get().ipedResult;

        public BackgroundSort(List<? extends SortKey> sortKeys) {
            this.sortKeys = sortKeys;
            progressMonitor = new ProgressDialog(App.get(), this, true, 200, Dialog.ModalityType.APPLICATION_MODAL);
            progressMonitor.setNote(Messages.getString("ResultTableRowSorter.Sorting")); //$NON-NLS-1$
        }

        @Override
        protected Object doInBackground() {
            List<String> sortKeysString = getSortKeysString(sortKeys);
            logger.info("Sorting by {}...", sortKeysString);
            long t = System.currentTimeMillis();
            sorter.setSortKeysSuper(sortKeys);
            t = System.currentTimeMillis() - t;
            logger.info("Sorting by {} took {}ms", sortKeysString, t);
            return null;
        }

        private List<String> getSortKeysString(List<? extends SortKey> list) {
            return list.stream().map(s -> "Col " + s.getColumn() + " order " + s.getSortOrder()).collect(Collectors.toList());
        }

        @Override
        public void done() {
            progressMonitor.close();
            try {
                showSorted();
            } finally {
                restoringSelection = false;
            }
        }

        private void showSorted() {
            int idx = App.get().resultsTable.getSelectionModel().getLeadSelectionIndex();
            if (idx != -1) {
                idx = App.get().resultsTable.convertRowIndexToModel(idx);
            }

            restoringSelection = idx != -1;
            RowSorter oldSorter = App.get().resultsTable.getRowSorter();
            App.get().resultsTable.setRowSorter(null);

            if (!this.isCancelled()) {
                App.get().resultsTable.setRowSorter(sorter);
                // if a search replaced the results meanwhile, the table sorts them
                // again
                sorter.rowsJustSorted = results == App.get().ipedResult;
                try {
                    App.get().resultsModel.fireTableChanged(new RowSorterTableDataChange(App.get().resultsModel, sortKeys));
                } finally {
                    sorter.rowsJustSorted = false;
                }
            } else {
                App.get().resultsTable.setRowSorter(oldSorter);
            }

            App.get().resultsTable.getTableHeader().repaint();
            App.get().galleryModel.fireTableStructureChanged();

            if (idx != -1) {
                idx = App.get().resultsTable.convertRowIndexToView(idx);
                App.get().resultsTable.setRowSelectionInterval(idx, idx);
            }

            // the closed progress dialog can keep this task reachable for some
            // seconds: don't keep the sorter and the results with it
            sorter = null;
            results = null;
        }

        @Override
        public boolean doCancel(boolean mayInterruptIfRunning) {
            cancel(true);
            return true;
        }

    }

}
