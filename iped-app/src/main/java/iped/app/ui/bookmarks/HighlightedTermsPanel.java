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
import javax.swing.SwingConstants;

import iped.app.ui.Messages;
import iped.utils.SimpleHTMLEncoder;

/**
 * Shows, below the bookmarks tree, the highlighted terms of the only selected
 * bookmark. It is the bottom component of a split pane and is hidden, with the
 * divider, when there are no terms to show.
 */
public class HighlightedTermsPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final int DIVIDER_SIZE = 2;

    // a label, not a text area, so it is clearly not editable
    private final JLabel termsLabel = new JLabel();

    public HighlightedTermsPanel() {
        super(new BorderLayout());
        JLabel title = new JLabel(Messages.getString("BookmarksManager.HighlightedTerms"));
        title.setBorder(BorderFactory.createEmptyBorder(1, 3, 1, 3));
        termsLabel.setVerticalAlignment(SwingConstants.TOP);
        termsLabel.setBorder(BorderFactory.createEmptyBorder(0, 3, 1, 3));
        JScrollPane termsScroll = new JScrollPane(termsLabel);
        termsScroll.setBorder(BorderFactory.createEmptyBorder());
        termsScroll.setOpaque(false);
        termsScroll.getViewport().setOpaque(false);
        add(title, BorderLayout.NORTH);
        add(termsScroll, BorderLayout.CENTER);

        // Shows 2 lines of terms, can be made taller with the divider, but not
        // shorter than 1 line
        int lineHeight = termsLabel.getFontMetrics(termsLabel.getFont()).getHeight();
        int height = title.getPreferredSize().height + 1;
        setMinimumSize(new Dimension(0, height + lineHeight));
        setPreferredSize(new Dimension(0, height + 2 * lineHeight));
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
        termsLabel.setText(show ? toHtml(terms) : "");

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

    private static String toHtml(String terms) {
        StringBuilder sb = new StringBuilder("<html>");
        for (String line : terms.strip().split("\\R")) {
            sb.append(SimpleHTMLEncoder.htmlEncode(line)).append("<br>");
        }
        return sb.append("</html>").toString();
    }
}
