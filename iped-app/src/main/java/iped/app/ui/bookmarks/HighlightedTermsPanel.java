package iped.app.ui.bookmarks;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;

import iped.app.ui.Messages;

/**
 * Shows, below the bookmarks tree, the highlighted terms of the only selected
 * bookmark, like the bookmarks manager does. It is the bottom component of a
 * split pane and is hidden, with the divider, when there are no terms to show.
 */
public class HighlightedTermsPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private final JTextArea termsArea = new JTextArea();

    public HighlightedTermsPanel() {
        super(new BorderLayout());
        // with less emphasis than the terms, as the labels of the bookmarks manager
        JLabel title = new JLabel(Messages.getString("BookmarksManager.HighlightedTerms")) {
            private static final long serialVersionUID = 1L;

            @Override
            public void updateUI() {
                super.updateUI();
                setForeground(BookmarkUIUtil.getTextColor(false));
            }
        };
        title.setBorder(BorderFactory.createEmptyBorder(0, 3, 1, 3));
        termsArea.setEditable(false);
        termsArea.setLineWrap(true);
        termsArea.setWrapStyleWord(true);
        BookmarkUIUtil.reduceVerticalInsets(termsArea);
        JScrollPane termsScroll = new JScrollPane(termsArea);
        add(title, BorderLayout.NORTH);
        add(termsScroll, BorderLayout.CENTER);

        // Shows 2 lines of terms, can be made taller with the divider, but not
        // shorter than 1 line
        termsArea.setRows(1);
        int minHeight = getPreferredSize().height;
        termsArea.setRows(2);
        int height = getPreferredSize().height;
        termsArea.setRows(0);
        setMinimumSize(new Dimension(0, minHeight));
        setPreferredSize(new Dimension(0, height));
        setVisible(false);

        // Keep the height set by the user, restored when shown again
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (isVisible() && getHeight() > 0) {
                    setPreferredSize(new Dimension(getWidth(), getHeight()));
                }
            }
        });
    }

    /**
     * Shows the terms, or hides the panel if they are null or blank.
     */
    public void setTerms(String terms) {
        boolean show = terms != null && !terms.isBlank();
        termsArea.setText(show ? terms.strip() : "");
        termsArea.setCaretPosition(0);

        boolean wasVisible = isVisible();
        setVisible(show);
        if (!(getParent() instanceof JSplitPane)) {
            return;
        }
        JSplitPane splitPane = (JSplitPane) getParent();
        splitPane.setDividerSize(show ? DividerSplitPane.DIVIDER_SIZE : 0);
        if (show && !wasVisible) {
            int height = splitPane.getHeight();
            if (height > 0) {
                int location = height - splitPane.getInsets().bottom - splitPane.getDividerSize()
                        - getPreferredSize().height;
                splitPane.setDividerLocation(Math.max(0, location));
            } else {
                // not laid out yet
                splitPane.resetToPreferredSizes();
            }
        }
    }
}
