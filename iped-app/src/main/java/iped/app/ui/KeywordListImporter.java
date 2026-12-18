package iped.app.ui;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import iped.data.IItemId;
import iped.engine.data.ItemIdSet;
import iped.engine.search.IPEDSearcher;
import iped.engine.search.MultiSearchResult;
import iped.engine.util.Util;
import iped.viewers.api.CancelableWorker;
import iped.viewers.util.ProgressDialog;

public class KeywordListImporter extends CancelableWorker {

    private static String PREFIX = Messages.getString("KeywordListImporter.BookmarkPrefix");

    ProgressDialog progress;
    ArrayList<String> keywords, result = new ArrayList<String>(), errors = new ArrayList<String>();
    ArrayList<String> highlightedTermsChanged = new ArrayList<>();
    boolean addBookMarkList = false;
    boolean addBookMarkWords = false;
    String fileName = "";

    public KeywordListImporter(File file, boolean addBookMarkList, boolean addBookMarkWords) {
        this.addBookMarkList = addBookMarkList;
        this.addBookMarkWords = addBookMarkWords;
        try {
            // the list may be UTF-8 or in the platform charset
            keywords = Util.loadKeywordsDetectingCharset(file);
            fileName = file.getName().trim();
            progress = new ProgressDialog(App.get(), this, false);
            progress.setMaximum(keywords.size());

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    @Override
    protected Object doInBackground() {

        String singleBookmarkName = PREFIX + " " + fileName;

        int i = 0;
        for (String keyword : keywords) {
            if (this.isCancelled()) {
                break;
            }

            try {
                IPEDSearcher task = new IPEDSearcher(App.get().appCase, keyword);
                MultiSearchResult searchResults = task.multiSearch();
                if (searchResults.getLength() > 0) {
                    result.add(keyword);

                    if (addBookMarkList || addBookMarkWords) {

                        ItemIdSet uniqueSelectedIds = new ItemIdSet();

                        for (IItemId item : searchResults.getIterator()) {
                            uniqueSelectedIds.add(item);
                        }

                        if (addBookMarkList) {
                            App.get().appCase.getMultiBookmarks().addBookmark(uniqueSelectedIds, singleBookmarkName);
                        }
                        if (addBookMarkWords) {
                            String bookmarkName = PREFIX + " " + keyword;
                            App.get().appCase.getMultiBookmarks().addBookmark(uniqueSelectedIds, bookmarkName);
                            App.get().appCase.getMultiBookmarks().setBookmarkComment(bookmarkName, bookmarkName);
                            App.get().appCase.getMultiBookmarks().setBookmarkHighlightedTerms(bookmarkName, keyword);
                            highlightedTermsChanged.add(bookmarkName);
                        }
                        uniqueSelectedIds.clear();
                        uniqueSelectedIds = null;
                    }

                }
                searchResults = null;
                task = null;

                final int j = ++i;
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        progress.setProgress(j);
                    }
                });

            } catch (Exception e) {
                e.printStackTrace();
                errors.add(keyword);
            }

        }

        if (addBookMarkList && !result.isEmpty()) {
            App.get().appCase.getMultiBookmarks().setBookmarkComment(singleBookmarkName, PREFIX + " " + result.toString());
            App.get().appCase.getMultiBookmarks().setBookmarkHighlightedTerms(singleBookmarkName,
                    String.join("\n", result));
            highlightedTermsChanged.add(singleBookmarkName);
        }

        return null;
    }

    @Override
    public void done() {

        progress.close();

        for (String word : result)
            App.get().appCase.getMultiBookmarks().addToTypedWords(word);

        App.get().appCase.getMultiBookmarks().saveState();

        BookmarksController.get().updateUIandHistory();
        BookmarksManager.get().updateList();

        // same terms set in all cases, so there is no mismatch
        for (String bookmark : highlightedTermsChanged) {
            BookmarksMismatchChecker.get().setMismatch(bookmark, false);
        }
        App.get().bookmarksListener.updateActiveHighlightedTerms();
        App.get().updateBookmarkHighlight();

        if (errors.size() > 0) {
            StringBuilder errorTerms = new StringBuilder();
            for (String s : errors) {
                errorTerms.append("\n" + s); //$NON-NLS-1$
            }
            JOptionPane.showMessageDialog(null, Messages.getString("KeywordListImporter.SyntaxError") + errorTerms); //$NON-NLS-1$
        }

        JOptionPane.showMessageDialog(null, Messages.getString("KeywordListImporter.Msg.1") + " " + result.size() + " "
                + Messages.getString("KeywordListImporter.Msg.2") + " " + keywords.size());
    }

}
