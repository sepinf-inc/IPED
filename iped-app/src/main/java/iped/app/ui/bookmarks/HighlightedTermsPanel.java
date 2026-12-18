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
 * bookmark. It is the bottom component of a split pane and is hidden, with the
 * divider, when there are no terms to show.
 */
public class HighlightedTermsPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final int DIVIDER_SIZE = 2;

    private final JTextArea termsArea = new JTextArea(3, 0);

    public HighlightedTermsPanel() {
        super(new BorderLayout());
        JLabel title = new JLabel(Messages.getString("BookmarksManager.HighlightedTerms"));
        title.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        termsArea.setEditable(false);
        termsArea.setLineWrap(true);
        termsArea.setWrapStyleWord(true);
        add(title, BorderLayout.NORTH);
        add(new JScrollPane(termsArea), BorderLayout.CENTER);

        // Can be made taller with the divider, not shorter than 3 lines
        Dimension size = getPreferredSize();
        setMinimumSize(new Dimension(0, size.height));
        setPreferredSize(size);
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
        termsArea.setText(show ? terms : "");
        termsArea.setCaretPosition(0);

        boolean wasVisible = isVisible();
        setVisible(show);
        if (!(getParent() instanceof JSplitPane)) {
            return;
        }
        JSplitPane splitPane = (JSplitPane) getParent();
        splitPane.setDividerSize(show ? DIVIDER_SIZE : 0);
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
