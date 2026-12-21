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

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListModel;
import javax.swing.DefaultListSelectionModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.ListSelectionListener;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import javax.swing.text.JTextComponent;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.util.BytesRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.bookmarks.BookmarkAndKey;
import iped.app.ui.bookmarks.BookmarkColorPopup;
import iped.app.ui.bookmarks.BookmarkColorsUtil;
import iped.app.ui.bookmarks.BookmarkIcon;
import iped.app.ui.bookmarks.BookmarkListRenderer;
import iped.app.ui.bookmarks.BookmarkManagerIcon;
import iped.app.ui.bookmarks.BookmarkStandardColors;
import iped.app.ui.bookmarks.BookmarksMismatchDialog;
import iped.app.ui.bookmarks.BookmarksUserSettings;
import iped.app.ui.utils.JTextFieldLimited;
import iped.app.ui.utils.TranslucentIcon;
import iped.data.IBookmarks;
import iped.data.IIPEDSource;
import iped.data.IItem;
import iped.data.IItemId;
import iped.data.IMultiBookmarks;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.data.ItemId;
import iped.engine.lucene.DocValuesUtil;
import iped.engine.search.IPEDSearcher;
import iped.engine.search.MultiSearchResult;
import iped.engine.task.index.IndexItem;
import iped.properties.BasicProps;
import iped.utils.LocalizedFormat;
import iped.viewers.util.ProgressDialog;

public class BookmarksManager implements ActionListener, ListSelectionListener, KeyListener {

    private static final Logger logger = LoggerFactory.getLogger(BookmarksManager.class);

    private static BookmarksManager instance = new BookmarksManager();

    public static final int maxBookmarkNameLength = 256;

    // space between the controls
    private static final int gap = 4;

    private static final Color errorColor = new Color(220, 50, 50);

    /**
     * What the fields of the bookmark show.
     */
    private enum Mode {
        // no bookmark selected: the fields are used to create a new one
        CREATE,
        // one bookmark selected: the fields show it and can change it
        EDIT,
        // several bookmarks selected: the fields are empty and disabled
        MULTIPLE
    }

    JDialog dialog = new JDialog(App.get());
    HintLabel datasetLabel = new HintLabel(Messages.getString("BookmarksManager.Dataset"));
    JRadioButton highlighted = new JRadioButton();
    JRadioButton checked = new JRadioButton();
    ButtonGroup group = new ButtonGroup();
    JCheckBox duplicates = new JCheckBox(Messages.getString("BookmarksManager.AddDuplicates"));
    JCheckBox addSearchToTermsCheckbox = new JCheckBox(
            Messages.getString("BookmarksManager.AddSearchToHighlightedTerms"));
    JCheckBox showHighlightedTermsCheckbox = new JCheckBox(
            Messages.getString("BookmarksManager.ShowHighlightedTermsPanel"));
    JButton butAdd = createButton("BookmarksManager.Add", BookmarkManagerIcon.Type.ADD);
    JButton butRemove = createButton("BookmarksManager.Remove", BookmarkManagerIcon.Type.REMOVE);
    JButton butDelete = createButton("BookmarksManager.Delete", BookmarkManagerIcon.Type.DELETE);
    JButton butNew = createButton("BookmarksManager.New", BookmarkManagerIcon.Type.NEW);
    JButton butSave = createButton("BookmarksManager.Save", BookmarkManagerIcon.Type.SAVE);
    JButton butAddSearch = createButton("BookmarksManager.AddSearch", BookmarkManagerIcon.Type.ADD_SEARCH);
    JButton butMismatch = new JButton(Messages.getString("BookmarksManager.Mismatch"));
    JButton butColor = new JButton();
    HintLabel keyStrokesLabel = new HintLabel(Messages.getString("BookmarksManager.KeyStrokes"));
    HintLabel shortcutBookmark = new HintLabel(Messages.getString("BookmarksManager.KeyStrokeBookmark"));
    JTextFieldLimited nameField = new JTextFieldLimited() {
        private static final long serialVersionUID = 1L;

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            paintHint(this, g, "[" + Messages.getString("BookmarksManager.NewBookmark.Tip") + "]");
        }
    };
    JTextArea commentsTextArea = new HintTextArea(Messages.getString("BookmarksManager.CommentsTooltip"));
    JTextArea highlightedTermsTextArea = new HintTextArea(Messages.getString("BookmarksManager.HighlightedTerms.Hint"));
    DefaultListModel<BookmarkAndKey> listModel = new DefaultListModel<>();
    JList<BookmarkAndKey> list = new JList<>(listModel);
    JScrollPane scrollList = new JScrollPane(list);

    private HashMap<KeyStroke, String> keystrokeToBookmark = new HashMap<>();

    private Mode mode = Mode.CREATE;
    // the bookmark shown in the fields, in EDIT mode
    private String editedBookmark;
    // values shown when the fields were loaded, to know if they were changed
    private String origName, origComments, origTerms;
    private Color origColor;
    // the color shown in the button
    private Color color;
    // in CREATE mode, the color follows the name, until the user opens the colors
    private boolean colorFixed;
    // the fields are being filled by the code, not by the user
    private boolean loadingFields;
    // the selection of the list is being changed by the code, not by the user
    private boolean programmaticSelection;

    public static BookmarksManager get() {
        return instance;
    }

    public static boolean isVisible() {
        return instance.dialog.isVisible();
    }

    public static void setVisible() {
        if (!instance.dialog.isVisible() || !instance.isDirty()) {
            instance.selectBookmarks(Collections.emptyList());
            instance.loadFields();
        }
        instance.dialog.setVisible(true);
    }

    public static void updateCounters() {
        instance.highlighted.setText(Messages.getString("BookmarksManager.Highlighted") + " ("
                + LocalizedFormat.format(App.get().resultsTable.getSelectedRowCount()) + ")");
        instance.checked.setText(Messages.getString("BookmarksManager.Checked") + " ("
                + LocalizedFormat.format(App.get().appCase.getMultiBookmarks().getTotalChecked()) + ")");
        instance.updateState();
    }

    private BookmarksManager() {

        dialog.setTitle(Messages.getString("BookmarksManager.Title"));
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);

        group.add(highlighted);
        group.add(checked);
        highlighted.setSelected(true);
        duplicates.setSelected(false);
        addSearchToTermsCheckbox.setSelected(BookmarksUserSettings.isAddSearchToHighlightedTerms());
        showHighlightedTermsCheckbox.setSelected(BookmarksUserSettings.isShowHighlightedTermsPanel());

        list.setSelectionModel(new ConfirmingSelectionModel());
        updateList();

        nameField.setLimit(maxBookmarkNameLength);
        nameField.setToolTipText(Messages.getString("BookmarksManager.NewBookmark.Tip"));
        if (App.get().isMultiCase()) {
            commentsTextArea.setToolTipText(Messages.getString("BookmarksManager.CommentsTooltip.Multicase"));
            highlightedTermsTextArea.setToolTipText(Messages.getString("BookmarksManager.HighlightedTerms.Multicase"));
        } else {
            commentsTextArea.setToolTipText(Messages.getString("BookmarksManager.CommentsTooltip"));
            highlightedTermsTextArea.setToolTipText(Messages.getString("BookmarksManager.HighlightedTerms"));
        }
        butNew.setToolTipText(Messages.getString("BookmarksManager.New.Tip"));
        butAdd.setToolTipText(Messages.getString("BookmarksManager.Add.Tip"));
        butRemove.setToolTipText(Messages.getString("BookmarksManager.Remove.Tip"));
        butDelete.setToolTipText(Messages.getString("BookmarksManager.Delete.Tip"));
        butAddSearch.setToolTipText(Messages.getString("BookmarksManager.AddSearch.Tip"));
        butColor.setToolTipText(Messages.getString("BookmarksManager.Color.Tip"));
        butMismatch.setToolTipText(Messages.getString("BookmarksManager.MismatchButtonTooltip"));

        butMismatch.setForeground(Color.RED);
        butMismatch.setVisible(false);

        createLayout();

        addSearchToTermsCheckbox.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                BookmarksUserSettings.setAddSearchToHighlightedTerms(addSearchToTermsCheckbox.isSelected());
            }
        });
        showHighlightedTermsCheckbox.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                BookmarksUserSettings.setShowHighlightedTermsPanel(showHighlightedTermsCheckbox.isSelected());
                App.get().updateHighlightedTermsPanel();
            }
        });
        highlighted.addActionListener(e -> updateState());
        checked.addActionListener(e -> updateState());

        butAdd.addActionListener(this);
        butRemove.addActionListener(this);
        butNew.addActionListener(this);
        butSave.addActionListener(this);
        butDelete.addActionListener(this);
        butAddSearch.addActionListener(this);
        butColor.addActionListener(this);
        butMismatch.addActionListener(this);
        // Enter in the name creates or saves the bookmark
        nameField.addActionListener(e -> {
            if (butSave.isEnabled()) {
                butSave.doClick();
            }
        });

        DocumentListener fieldsListener = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                fieldEdited();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                fieldEdited();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                fieldEdited();
            }
        };
        nameField.getDocument().addDocumentListener(fieldsListener);
        commentsTextArea.getDocument().addDocumentListener(fieldsListener);
        highlightedTermsTextArea.getDocument().addDocumentListener(fieldsListener);

        list.addListSelectionListener(this);
        // disable selection by typing
        for (KeyListener kl : list.getKeyListeners()) {
            list.removeKeyListener(kl);
        }
        list.addKeyListener(this);
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                // Double click in the list moves to the name of the bookmark
                if (e.getClickCount() == 2 && e.getButton() == MouseEvent.BUTTON1 && mode == Mode.EDIT) {
                    nameField.requestFocusInWindow();
                    nameField.selectAll();
                }
            }
        });
        list.setCellRenderer(new BookmarkListRenderer());
        list.setFixedCellHeight(19);

        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (confirmPendingChanges()) {
                    dialog.setVisible(false);
                }
            }

            @Override
            public void windowActivated(WindowEvent e) {
                // the search may have changed
                updateState();
            }
        });

        loadFields();

        dialog.pack();
        Insets frame = dialog.getInsets();
        Dimension min = dialog.getContentPane().getMinimumSize();
        dialog.setMinimumSize(
                new Dimension(min.width + frame.left + frame.right, min.height + frame.top + frame.bottom));
        dialog.setSize(Math.max(dialog.getWidth(), 540), dialog.getHeight());
        dialog.setLocationRelativeTo(App.get());
    }

    /**
     * Two columns: a narrow one, with the buttons and the labels, and a wide one,
     * with the options, the list and the fields of the bookmark. A divider
     * separates the list, which grows with the window, from the fields.
     */
    private void createLayout() {
        int leftWidth = 0;
        for (JButton b : Arrays.asList(butAdd, butRemove, butDelete, butNew, butMismatch)) {
            leftWidth = Math.max(leftWidth, b.getPreferredSize().width);
        }
        for (String key : Arrays.asList("BookmarksManager.Save", "BookmarksManager.Create")) {
            butSave.setText(Messages.getString(key));
            leftWidth = Math.max(leftWidth, butSave.getPreferredSize().width);
        }
        fitText(butAddSearch, leftWidth);
        leftWidth = Math.max(leftWidth, butAddSearch.getPreferredSize().width);
        datasetLabel.fitText(leftWidth);
        keyStrokesLabel.fitText(leftWidth);
        // the lines of the explanation of the shortcuts are not broken, as its height
        // does not grow
        shortcutBookmark.setMinimumSize(shortcutBookmark.getPreferredSize());

        // labels are aligned with the text of the controls on their right
        int labelTop = Math.max(0, (highlighted.getPreferredSize().height
                - datasetLabel.getFontMetrics(datasetLabel.getFont()).getHeight()) / 2);
        Insets labelInsets = new Insets(labelTop, 0, gap, gap * 2);
        Insets leftInsets = new Insets(0, 0, gap, gap * 2);
        Insets rightInsets = new Insets(0, 0, gap, 0);

        JPanel options = new JPanel(new GridLayout(2, 2, gap, gap / 2));
        options.add(highlighted);
        options.add(checked);
        options.add(duplicates);

        JPanel addRemove = new JPanel(new GridLayout(0, 1, 0, gap));
        addRemove.add(butAdd);
        addRemove.add(butRemove);
        // Delete is aligned with the bottom of the list
        JPanel listButtons = new JPanel(new BorderLayout(0, gap));
        listButtons.add(addRemove, BorderLayout.NORTH);
        listButtons.add(butDelete, BorderLayout.SOUTH);

        JPanel top = new JPanel(new GridBagLayout());
        top.add(datasetLabel, constraints(0, 0, 0, 0, labelInsets));
        top.add(options, constraints(1, 0, 1, 0, rightInsets));
        top.add(listButtons, constraints(0, 1, 0, 1, leftInsets));
        top.add(scrollList, constraints(1, 1, 1, 1, rightInsets));
        top.add(keyStrokesLabel, constraints(0, 2, 0, 0, new Insets(0, 0, gap, gap * 2)));
        top.add(shortcutBookmark, constraints(1, 2, 0, 0, rightInsets));
        top.add(Box.createHorizontalStrut(leftWidth), constraints(0, 3, 0, 0, new Insets(0, 0, 0, gap * 2)));

        int fieldHeight = nameField.getPreferredSize().height;
        butColor.setPreferredSize(new Dimension(fieldHeight, fieldHeight));
        JPanel namePanel = new JPanel(new BorderLayout(gap, 0));
        namePanel.add(nameField, BorderLayout.CENTER);
        namePanel.add(butColor, BorderLayout.EAST);

        commentsTextArea.setLineWrap(true);
        commentsTextArea.setWrapStyleWord(true);
        JScrollPane commentScroll = createTextScroll(commentsTextArea, 2, 2);

        highlightedTermsTextArea.setLineWrap(true);
        highlightedTermsTextArea.setWrapStyleWord(true);
        JScrollPane highlightedTermsScroll = createTextScroll(highlightedTermsTextArea, 2, 3);

        JPanel termsButtons = new JPanel(new BorderLayout(0, gap));
        termsButtons.add(butAddSearch, BorderLayout.NORTH);
        termsButtons.add(butMismatch, BorderLayout.CENTER);

        JPanel termsOptions = new JPanel(new GridLayout(0, 1));
        termsOptions.add(addSearchToTermsCheckbox);
        termsOptions.add(showHighlightedTermsCheckbox);

        // the fields of the bookmark are closer
        Insets fieldLeftInsets = new Insets(0, 0, gap / 2, gap * 2);
        Insets fieldInsets = new Insets(0, 0, gap / 2, 0);
        JPanel bottom = new JPanel(new GridBagLayout());
        bottom.add(butNew, constraints(0, 0, 0, 0, fieldLeftInsets));
        bottom.add(namePanel, constraints(1, 0, 1, 0, fieldInsets));
        bottom.add(butSave, constraints(0, 1, 0, 0, fieldLeftInsets));
        bottom.add(commentScroll, constraints(1, 1, 1, 0, fieldInsets));
        bottom.add(termsButtons, constraints(0, 2, 0, 0, fieldLeftInsets));
        bottom.add(highlightedTermsScroll, constraints(1, 2, 1, 1, new Insets(0, 0, 0, 0)));
        bottom.add(termsOptions, constraints(1, 3, 1, 0, new Insets(0, 0, 0, 0)));
        bottom.add(Box.createHorizontalStrut(leftWidth), constraints(0, 4, 0, 0, new Insets(0, 0, 0, gap * 2)));
        bottom.setBorder(BorderFactory.createEmptyBorder(gap, 0, 0, 0));

        JSplitPane split = new DividerSplitPane(top, bottom);

        JPanel pane = new JPanel(new BorderLayout());
        pane.setBorder(BorderFactory.createEmptyBorder(gap * 2, gap * 2, gap * 2, gap * 2));
        pane.add(split, BorderLayout.CENTER);
        dialog.setContentPane(pane);
    }

    private static GridBagConstraints constraints(int x, int y, double weightx, double weighty, Insets insets) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = x;
        c.gridy = y;
        c.weightx = weightx;
        c.weighty = weighty;
        c.insets = insets;
        c.anchor = GridBagConstraints.FIRST_LINE_START;
        c.fill = weighty > 0 ? GridBagConstraints.BOTH : GridBagConstraints.HORIZONTAL;
        return c;
    }

    /**
     * A scroll of a text area that shows at least minRows lines.
     */
    private static JScrollPane createTextScroll(JTextArea textArea, int minRows, int rows) {
        // less space above and below the text
        Insets insets = textArea.getInsets();
        textArea.setBorder(BorderFactory.createEmptyBorder(insets.top / 2, insets.left, insets.bottom / 2, insets.right));
        JScrollPane scroll = new JScrollPane(textArea);
        textArea.setRows(minRows);
        int minHeight = scroll.getPreferredSize().height;
        textArea.setRows(rows);
        int height = scroll.getPreferredSize().height;
        textArea.setRows(0);
        scroll.setMinimumSize(new Dimension(50, minHeight));
        scroll.setPreferredSize(new Dimension(50, height));
        return scroll;
    }

    private static JButton createButton(String key, BookmarkManagerIcon.Type type) {
        Icon icon = new BookmarkManagerIcon(type);
        JButton button = new JButton(Messages.getString(key), icon);
        button.setDisabledIcon(new TranslucentIcon(icon, 0.35f));
        return button;
    }

    /**
     * Breaks the text of the button in two lines, if it does not fit the width.
     */
    private static void fitText(AbstractButton button, int width) {
        String text = button.getText();
        if (button.getPreferredSize().width <= width) {
            return;
        }
        String best = text;
        int bestWidth = Integer.MAX_VALUE;
        for (int i = text.indexOf(' '); i > 0; i = text.indexOf(' ', i + 1)) {
            // the second line is a little closer to the first one
            button.setText("<html><div align=center><nobr>" + escapeHtml(text.substring(0, i))
                    + "</nobr></div><div align=center style='margin-top:-2'><nobr>" + escapeHtml(text.substring(i + 1))
                    + "</nobr></div></html>");
            int w = button.getPreferredSize().width;
            if (w < bestWidth) {
                bestWidth = w;
                best = button.getText();
            }
        }
        button.setText(best);
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * @return the color of the text of a label, between the colors of the text and
     *         of the background if not enabled, so it is lighter in light themes
     *         and darker in dark ones. It is not a UIResource, which Nimbus would
     *         replace by its own color.
     */
    private static Color getTextColor(boolean enabled) {
        Color fg = UIManager.getColor("Label.foreground");
        if (fg == null) {
            fg = Color.black;
        }
        if (enabled) {
            return new Color(fg.getRGB());
        }
        Color bg = UIManager.getColor("Panel.background");
        if (bg == null) {
            bg = Color.lightGray;
        }
        float w = 0.6f;
        return new Color(Math.round(fg.getRed() * (1 - w) + bg.getRed() * w),
                Math.round(fg.getGreen() * (1 - w) + bg.getGreen() * w),
                Math.round(fg.getBlue() * (1 - w) + bg.getBlue() * w));
    }

    /**
     * @return the color of the hints in the empty text fields
     */
    private static Color getHintColor() {
        Color c = UIManager.getColor("Label.disabledText");
        return c != null ? c : Color.gray;
    }

    /**
     * Shows a hint in an empty text field.
     */
    private static void paintHint(JTextComponent c, Graphics g, String hint) {
        if (hint == null || c.getDocument().getLength() > 0) {
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Object hints = Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
            if (hints instanceof Map) {
                g2.addRenderingHints((Map<?, ?>) hints);
            } else {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            }
            g2.setColor(getHintColor());
            g2.setFont(c.getFont());
            FontMetrics fm = g2.getFontMetrics();
            Insets insets = c.getInsets();
            int y;
            if (c instanceof JTextArea) {
                y = insets.top + fm.getAscent();
            } else {
                y = (c.getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            }
            g2.drawString(hint, insets.left, y);
        } finally {
            g2.dispose();
        }
    }

    /**
     * A text area that shows a hint when empty, in brackets.
     */
    private static class HintTextArea extends JTextArea {
        private static final long serialVersionUID = 1L;
        private final String hint;

        HintTextArea(String hint) {
            this.hint = "[" + hint + "]";
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            paintHint(this, g, hint);
        }
    }

    /**
     * A label that explains the controls on its right, with less emphasis than
     * them, as a disabled text. It is shown as a normal text when active.
     */
    private static class HintLabel extends JLabel {
        private static final long serialVersionUID = 1L;
        private boolean active;

        HintLabel(String text) {
            super(text);
            setVerticalAlignment(TOP);
        }

        void setActive(boolean active) {
            this.active = active;
            setForeground(getTextColor(active));
        }

        @Override
        public void updateUI() {
            super.updateUI();
            setForeground(getTextColor(active));
        }

        /**
         * Breaks the text in lines that fit the width, aligned to the right.
         */
        void fitText(int width) {
            String text = getText();
            FontMetrics fm = getFontMetrics(getFont());
            if (fm.stringWidth(text) <= width) {
                setHorizontalAlignment(RIGHT);
                return;
            }
            StringBuilder lines = new StringBuilder();
            String line = "";
            for (String word : text.split(" ")) {
                String next = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && fm.stringWidth(next) > width) {
                    lines.append(escapeHtml(line)).append("<br>");
                    next = word;
                }
                line = next;
            }
            lines.append(escapeHtml(line));
            setHorizontalAlignment(RIGHT);
            setText("<html><div style='text-align:right'>" + lines + "</div></html>");
        }
    }

    /**
     * A split pane whose divider is a thin line with a small grip.
     */
    private static class DividerSplitPane extends JSplitPane {
        private static final long serialVersionUID = 1L;

        DividerSplitPane(Component top, Component bottom) {
            super(VERTICAL_SPLIT, true, top, bottom);
            setResizeWeight(1);
            setBorder(null);
        }

        @Override
        public void updateUI() {
            setUI(new BasicSplitPaneUI() {
                @Override
                public BasicSplitPaneDivider createDefaultDivider() {
                    return new BasicSplitPaneDivider(this) {
                        private static final long serialVersionUID = 1L;

                        @Override
                        public void setBorder(javax.swing.border.Border border) {
                        }

                        @Override
                        public void paint(Graphics g) {
                            Graphics2D g2 = (Graphics2D) g.create();
                            try {
                                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                                int w = getWidth(), h = getHeight(), y = h / 2;
                                g2.setColor(getTextColor(false));
                                g2.drawLine(0, y, w, y);
                                int gw = 20, gh = Math.min(4, h - 2);
                                int gx = (w - gw) / 2, gy = (h - gh) / 2;
                                g2.setColor(getBackground());
                                g2.fillRoundRect(gx, gy, gw, gh, 3, 3);
                                g2.setColor(getTextColor(false));
                                g2.drawRoundRect(gx, gy, gw, gh, 3, 3);
                            } finally {
                                g2.dispose();
                            }
                        }
                    };
                }
            });
            setDividerSize(9);
            setBorder(null);
        }
    }

    /**
     * A selection model that asks to save the changes of the fields before the
     * selection of the user changes, and keeps it unchanged on cancel.
     */
    private class ConfirmingSelectionModel extends DefaultListSelectionModel {
        private static final long serialVersionUID = 1L;

        @Override
        public void setSelectionInterval(int index0, int index1) {
            if (isSelectionOnly(index0, index1)) {
                super.setSelectionInterval(index0, index1);
                return;
            }
            Set<String> target = getNames(index0, index1);
            if (confirm(target)) {
                super.setSelectionInterval(index0, index1);
            }
        }

        @Override
        public void addSelectionInterval(int index0, int index1) {
            Set<String> target = getSelectedNames();
            target.addAll(getNames(index0, index1));
            if (confirm(target)) {
                super.addSelectionInterval(index0, index1);
            }
        }

        @Override
        public void removeSelectionInterval(int index0, int index1) {
            Set<String> target = getSelectedNames();
            target.removeAll(getNames(index0, index1));
            if (confirm(target)) {
                super.removeSelectionInterval(index0, index1);
            }
        }

        @Override
        public void clearSelection() {
            if (isSelectionEmpty() || confirm(Collections.emptySet())) {
                super.clearSelection();
            }
        }

        /**
         * @return if the selection must change as asked
         */
        private boolean confirm(Set<String> target) {
            if (programmaticSelection) {
                return true;
            }
            List<String> before = getAllNames();
            if (!confirmPendingChanges()) {
                return false;
            }
            if (!before.equals(getAllNames())) {
                // a bookmark was created or renamed: the indexes changed
                selectBookmarks(target);
                selectionChanged();
                return false;
            }
            return true;
        }

        private boolean isSelectionOnly(int index0, int index1) {
            int min = Math.min(index0, index1), max = Math.max(index0, index1);
            if (getMinSelectionIndex() != min || getMaxSelectionIndex() != max) {
                return false;
            }
            for (int i = min; i <= max; i++) {
                if (!isSelectedIndex(i)) {
                    return false;
                }
            }
            return true;
        }

        private Set<String> getNames(int index0, int index1) {
            Set<String> names = new LinkedHashSet<>();
            for (int i = Math.min(index0, index1); i <= Math.max(index0, index1); i++) {
                if (i >= 0 && i < listModel.size()) {
                    names.add(listModel.get(i).getName());
                }
            }
            return names;
        }
    }

    private List<String> getAllNames() {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < listModel.size(); i++) {
            names.add(listModel.get(i).getName());
        }
        return names;
    }

    private Set<String> getSelectedNames() {
        Set<String> names = new LinkedHashSet<>();
        for (int index : list.getSelectedIndices()) {
            names.add(listModel.get(index).getName());
        }
        return names;
    }

    /**
     * Selects the bookmarks, without asking to save the changes.
     */
    private void selectBookmarks(Collection<String> names) {
        boolean prev = programmaticSelection;
        programmaticSelection = true;
        try {
            list.clearSelection();
            for (int i = 0; i < listModel.size(); i++) {
                if (names.contains(listModel.get(i).getName())) {
                    list.addSelectionInterval(i, i);
                }
            }
        } finally {
            programmaticSelection = prev;
        }
    }

    public void updateList() {
        updateList(null, null);
    }

    private void updateList(String oldBookmark, String newBookmark) {
        Set<String> selected = getSelectedNames();
        if (oldBookmark != null && selected.remove(oldBookmark)) {
            selected.add(newBookmark);
        }
        boolean prev = programmaticSelection;
        programmaticSelection = true;
        try {
            TreeSet<BookmarkAndKey> bookmarks = new TreeSet<>();
            KeyStroke prevStroke = null;
            if (!listModel.isEmpty()) {
                for (int i = 0; i < listModel.size(); i++) {
                    BookmarkAndKey bk = listModel.get(i);
                    if (bk.getName().equalsIgnoreCase(oldBookmark)) {
                        prevStroke = bk.getKey();
                    } else {
                        bookmarks.add(bk);
                    }
                }
            }
            Set<String> bookmarkSet = App.get().appCase.getMultiBookmarks().getBookmarkSet();
            for (String bookmark : bookmarkSet) {
                BookmarkAndKey bk = new BookmarkAndKey(bookmark);
                if (!bookmarks.contains(bk)) {
                    bookmarks.add(bk);
                }
                bk.setKey(App.get().appCase.getMultiBookmarks().getBookmarkKeyStroke(bookmark));
            }
            Iterator<BookmarkAndKey> iterator = bookmarks.iterator();
            while (iterator.hasNext()) {
                BookmarkAndKey bk = iterator.next();
                if (prevStroke != null && bk.getName().equalsIgnoreCase(newBookmark)) {
                    bk.setKey(prevStroke);
                }
                if (!bookmarkSet.contains(bk.getName())) {
                    iterator.remove();
                }
            }
            keystrokeToBookmark.clear();
            for (BookmarkAndKey bk : bookmarks) {
                if (bk.getKey() != null) {
                    keystrokeToBookmark.put(bk.getKey(), bk.getName());
                    keystrokeToBookmark.put(getRemoveKey(bk.getKey()), bk.getName());
                }
            }
            listModel.clear();
            for (BookmarkAndKey b : bookmarks) {
                listModel.addElement(b);
            }
            selectBookmarks(selected);
        } finally {
            programmaticSelection = prev;
        }
        selectionChanged();
    }

    private List<String> getEmptyDataHashes() {
        byte[] emptyData = new byte[0];
        String emptyMD5 = DigestUtils.md5Hex(emptyData).toUpperCase();
        String emptySHA1 = DigestUtils.sha1Hex(emptyData).toUpperCase();
        String emptySHA256 = DigestUtils.sha256Hex(emptyData).toUpperCase();
        return Arrays.asList(emptyMD5, emptySHA1, emptySHA256);
    }

    private int getEmptyDataHashOrd(SortedDocValues sdv) throws IOException {
        List<String> emptyDataHashes = getEmptyDataHashes();
        int ord = sdv.lookupTerm(new BytesRef(emptyDataHashes.get(0)));
        if (ord < 0) {
            ord = sdv.lookupTerm(new BytesRef(emptyDataHashes.get(1)));
        }
        if (ord < 0) {
            ord = sdv.lookupTerm(new BytesRef(emptyDataHashes.get(2)));
        }
        return ord;
    }

    private boolean includeDuplicatesUsingHash(int countSelected, int countDocs) {
        // A case with 44M items take ~2600ms using the linear approach with BitSet.
        // The same case takes ~2200ms when selected 1000 items using the hash Lucene
        // search approach. So, we decide to use the hash approach if the estimated time
        // is lower than the linear approach time.
        return 2200L * countSelected / 1000 < 2600L * countDocs / 44_000_000;
    }

    private void includeDuplicates(ArrayList<IItemId> uniqueSelectedIds) {

        ProgressDialog progress = new ProgressDialog(App.get(), null);
        progress.setNote(Messages.getString("BookmarksManager.SearchingDuplicates")); //$NON-NLS-1$
        try {
            IPEDMultiSource ipedCase = App.get().appCase;
            LeafReader reader = ipedCase.getLeafReader();

            int duplicates = 0;
            boolean searchUsed;
            long t = System.currentTimeMillis();

            if (searchUsed = includeDuplicatesUsingHash(uniqueSelectedIds.size(), reader.maxDoc())) {

                progress.setIndeterminate(true);

                HashSet<String> hashes = new HashSet<>();
                HashSet<IItemId> selectedIdsSet = new HashSet<>();
                List<String> emptyDataHashes = getEmptyDataHashes();

                for (IItemId itemId : uniqueSelectedIds) {
                    IItem item = ipedCase.getItemByItemId(itemId);
                    if (item.getHash() != null && !item.getHash().isEmpty() && !emptyDataHashes.contains(item.getHash())) {
                        hashes.add(item.getHash().toLowerCase());
                        selectedIdsSet.add(itemId);
                    }
                }

                BooleanQuery.Builder query = new BooleanQuery.Builder();
                for (String hash : hashes) {
                    query.add(new TermQuery(new Term(IndexItem.HASH, hash)), Occur.SHOULD);
                }
                MultiSearchResult result = new IPEDSearcher(ipedCase, query.build()).multiSearch();

                for (IItemId dupItem : result.getIterator()) {
                    if (!selectedIdsSet.contains(dupItem)) {
                        uniqueSelectedIds.add(dupItem);
                        duplicates++;
                    }
                }

            } else {

                int i = 0;
                int max = uniqueSelectedIds.size() + reader.maxDoc();
                progress.setMaximum(max);

                SortedDocValues sdv = reader.getSortedDocValues(BasicProps.HASH);
                int emptyDataHashOrd = getEmptyDataHashOrd(sdv);
                int emptyValueOrd = sdv.lookupTerm(new BytesRef("")); //$NON-NLS-1$
                if (emptyValueOrd < 0) {
                    emptyValueOrd = -1;
                }

                BitSet hashOrd = new BitSet(sdv.getValueCount());
                BitSet luceneIds = new BitSet(reader.maxDoc());
                for (IItemId item : uniqueSelectedIds) {
                    int luceneId = ipedCase.getLuceneId(item);
                    int ord = DocValuesUtil.getOrd(sdv, luceneId);
                    if (ord > emptyValueOrd && ord != emptyDataHashOrd) {
                        hashOrd.set(ord);
                    }
                    luceneIds.set(luceneId);
                    if (max < 100 || (++i) % (max / 100) == 0) {
                        progress.setProgress(i);
                    }
                    if (progress.isCanceled())
                        return;
                }
                // must reset docValues to call getOrd again
                sdv = reader.getSortedDocValues(BasicProps.HASH);
                Iterator<Integer> docIt = ipedCase.getLuceneIdStream().iterator();
                while (docIt.hasNext()) {
                    int doc = docIt.next();
                    int ord = DocValuesUtil.getOrd(sdv, doc);
                    if (ord != -1 && hashOrd.get(ord) && !luceneIds.get(doc)) {
                        IItemId itemId = ipedCase.getItemId(doc);
                        uniqueSelectedIds.add(itemId);
                        duplicates++;
                    }
                    if (max < 100 || (++i) % (max / 100) == 0) {
                        progress.setProgress(i);
                    }
                    if (progress.isCanceled())
                        return;
                }
            }

            t = System.currentTimeMillis() - t;

            logger.info("{} duplicated {} found in {}ms", duplicates, searchUsed ? "items" : "docs", t);

        } catch (Exception e) {
            e.printStackTrace();

        } finally {
            progress.close();
        }

    }

    @Override
    public void actionPerformed(final ActionEvent evt) {
        Object source = evt.getSource();
        IMultiBookmarks multiBookmarks = App.get().appCase.getMultiBookmarks();

        if (source == butNew) {
            if (confirmPendingChanges()) {
                selectBookmarks(Collections.emptyList());
                loadFields();
                nameField.requestFocusInWindow();
            }

        } else if (source == butSave) {
            if (mode == Mode.CREATE) {
                createBookmark();
            } else if (mode == Mode.EDIT) {
                saveBookmark();
            }

        } else if (source == butAdd || source == butRemove) {
            if (confirmPendingChanges()) {
                bookmark(getUniqueSelectedIds(), new ArrayList<>(getSelectedNames()), source == butAdd, false);
            }

        } else if (source == butDelete) {
            // the changes of a bookmark being deleted are not saved
            int result = JOptionPane.showConfirmDialog(dialog, Messages.getString("BookmarksManager.ConfirmDelete"),
                    Messages.getString("BookmarksManager.ConfirmTitle"), JOptionPane.YES_NO_OPTION);
            if (result == JOptionPane.YES_OPTION) {
                for (String bookmark : getSelectedNames()) {
                    multiBookmarks.delBookmark(bookmark);
                    BookmarksMismatchChecker.get().setMismatch(bookmark, null);
                }
                updateList();
                multiBookmarks.saveState();
                BookmarksController.get().updateUI();
            }

        } else if (source == butAddSearch) {
            String terms = appendTerm(highlightedTermsTextArea.getText(), App.get().appletListener.getSearchText());
            if (terms != null) {
                highlightedTermsTextArea.setText(terms);
            }

        } else if (source == butColor) {
            showColors();

        } else if (source == butMismatch) {
            BookmarksMismatchDialog mismatchDialog = new BookmarksMismatchDialog(dialog, editedBookmark,
                    App.get().appCase.getAtomicSources());
            mismatchDialog.setVisible(true);
        }
    }

    /**
     * Fills the fields with the selected bookmark, or empties them.
     */
    private void loadFields() {
        int[] selected = list.getSelectedIndices();
        loadingFields = true;
        try {
            boolean mismatch = false;
            highlightedTermsTextArea.setForeground(UIManager.getColor("TextArea.foreground"));
            if (selected.length == 1) {
                mode = Mode.EDIT;
                IMultiBookmarks multiBookmarks = App.get().appCase.getMultiBookmarks();
                editedBookmark = listModel.get(selected[0]).getName();
                nameField.setText(editedBookmark);
                commentsTextArea.setText(multiBookmarks.getBookmarkComment(editedBookmark));
                highlightedTermsTextArea.setText(multiBookmarks.getBookmarkHighlightedTerms(editedBookmark));
                color = multiBookmarks.getBookmarkColor(editedBookmark);
                if (color == null) {
                    color = BookmarkStandardColors.defaultColor;
                }
                colorFixed = true;
                mismatch = BookmarksMismatchChecker.get().highlightedTermsMismatch(editedBookmark);
                if (mismatch) {
                    highlightedTermsTextArea.setForeground(Color.RED);
                }
            } else {
                mode = selected.length == 0 ? Mode.CREATE : Mode.MULTIPLE;
                editedBookmark = null;
                nameField.setText("");
                commentsTextArea.setText("");
                highlightedTermsTextArea.setText("");
                colorFixed = false;
                color = mode == Mode.CREATE ? getSuggestedColor() : null;
            }
            nameField.setCaretPosition(0);
            commentsTextArea.setCaretPosition(0);
            highlightedTermsTextArea.setCaretPosition(0);
            origName = nameField.getText();
            origComments = commentsTextArea.getText();
            origTerms = highlightedTermsTextArea.getText();
            origColor = color;
            butMismatch.setVisible(mismatch);
            boolean create = mode == Mode.CREATE;
            butSave.setText(Messages.getString(create ? "BookmarksManager.Create" : "BookmarksManager.Save"));
            butSave.setToolTipText(
                    Messages.getString(create ? "BookmarksManager.Create.Tip" : "BookmarksManager.Save.Tip"));
            updateColorButton();
        } finally {
            loadingFields = false;
        }
        updateState();
    }

    private void fieldEdited() {
        if (loadingFields) {
            return;
        }
        if (mode == Mode.CREATE && !colorFixed) {
            color = getSuggestedColor();
            updateColorButton();
        }
        updateState();
    }

    private Color getSuggestedColor() {
        return BookmarkColorsUtil.getInitialColor(App.get().appCase.getMultiBookmarks().getUsedColors(),
                nameField.getText().trim());
    }

    private void updateColorButton() {
        butColor.setIcon(color != null ? BookmarkIcon.getIcon(color) : null);
    }

    /**
     * @return if the fields have changes not saved
     */
    private boolean isDirty() {
        switch (mode) {
            case EDIT:
                return !nameField.getText().trim().equals(origName) || !Objects.equals(color, origColor)
                        || !commentsTextArea.getText().equals(origComments)
                        || !highlightedTermsTextArea.getText().equals(origTerms);
            case CREATE:
                return !nameField.getText().isBlank() || !commentsTextArea.getText().isBlank()
                        || !highlightedTermsTextArea.getText().isBlank();
            default:
                return false;
        }
    }

    /**
     * Asks to save the changes of the fields, if any.
     *
     * @return false if the action that would discard the changes must not go on
     */
    private boolean confirmPendingChanges() {
        if (!isDirty()) {
            return true;
        }
        boolean create = mode == Mode.CREATE;
        int choice = JOptionPane.showConfirmDialog(dialog,
                Messages.getString(create ? "BookmarksManager.ConfirmCreate" : "BookmarksManager.ConfirmSave"),
                Messages.getString("BookmarksManager.ConfirmTitle"), JOptionPane.YES_NO_CANCEL_OPTION);
        if (choice == JOptionPane.YES_OPTION) {
            return create ? createBookmark() : saveBookmark();
        }
        if (choice == JOptionPane.NO_OPTION) {
            loadFields();
            return true;
        }
        return false;
    }

    /**
     * @return if the name is not empty and no other bookmark has it
     */
    private boolean isValidName(String name) {
        if (name.isEmpty()) {
            return false;
        }
        for (int i = 0; i < listModel.size(); i++) {
            String other = listModel.get(i).getName();
            if (other.equalsIgnoreCase(name) && !other.equals(editedBookmark)) {
                return false;
            }
        }
        return true;
    }

    private boolean checkName(String name) {
        if (isValidName(name)) {
            return true;
        }
        showMessage(Messages
                .getString(name.isEmpty() ? "BookmarksManager.NameRequired" : "BookmarksManager.AlreadyExists"));
        nameField.requestFocusInWindow();
        return false;
    }

    private boolean createBookmark() {
        String name = nameField.getText().trim();
        if (!checkName(name)) {
            return false;
        }
        IMultiBookmarks multiBookmarks = App.get().appCase.getMultiBookmarks();
        multiBookmarks.newBookmark(name);
        multiBookmarks.setBookmarkComment(name, commentsTextArea.getText().trim());
        multiBookmarks.setBookmarkHighlightedTerms(name, highlightedTermsTextArea.getText().trim());
        multiBookmarks.setBookmarkColor(name, color);
        if (colorFixed) {
            BookmarkColorsUtil.storeNameToColor(name, color);
        }
        BookmarksMismatchChecker.get().setMismatch(name, false);
        updateList();
        selectBookmarks(Collections.singleton(name));
        loadFields();

        // the items of the dataset are added to the new bookmark
        bookmark(getUniqueSelectedIds(), Collections.singletonList(name), true, true);
        return true;
    }

    private boolean saveBookmark() {
        String name = nameField.getText().trim();
        if (!checkName(name)) {
            return false;
        }
        String comments = commentsTextArea.getText().trim();
        String terms = highlightedTermsTextArea.getText().trim();
        boolean commentsChanged = !commentsTextArea.getText().equals(origComments);
        boolean termsChanged = !highlightedTermsTextArea.getText().equals(origTerms);
        // Show alert if in multicase mode
        if ((commentsChanged || termsChanged) && App.get().isMultiCase()) {
            int choice = JOptionPane.showConfirmDialog(dialog, Messages.getString("BookmarksManager.ConfirmUpdate"),
                    Messages.getString("BookmarksManager.ConfirmTitle"), JOptionPane.YES_NO_OPTION);
            if (choice != JOptionPane.YES_OPTION) {
                return false;
            }
        }

        IMultiBookmarks multiBookmarks = App.get().appCase.getMultiBookmarks();
        String oldName = editedBookmark;
        boolean renamed = !name.equals(oldName);
        if (renamed) {
            multiBookmarks.renameBookmark(oldName, name);
            BookmarksMismatchChecker.get().setMismatch(oldName, null);
            BookmarksMismatchChecker.get().setMismatch(name, null);
        }
        if (!Objects.equals(color, origColor)) {
            multiBookmarks.setBookmarkColor(name, color);
            BookmarkColorsUtil.storeNameToColor(name, color);
        }
        if (commentsChanged) {
            multiBookmarks.setBookmarkComment(name, comments);
        }
        if (termsChanged) {
            multiBookmarks.setBookmarkHighlightedTerms(name, terms);
            BookmarksMismatchChecker.get().setMismatch(name, false);
        }
        multiBookmarks.saveState();

        if (renamed) {
            updateList(oldName, name);
        }
        // the fields show the saved values
        loadFields();
        list.repaint();
        BookmarksController.get().updateUI();

        // Check if the updated bookmark is the only one selected in the bookmark tree
        // If so, update the terms panel and the highlighting
        Set<String> selectedBookmarks = App.get().bookmarksListener.getSelectedBookmarkNames();
        if (termsChanged && App.get().bookmarksTree.getSelectionCount() == 1 && selectedBookmarks.size() == 1
                && selectedBookmarks.contains(name)) {
            App.get().setActiveBookmarkHighlightedTerms(terms.isEmpty() ? null : terms);

            // Only the highlight changes, no need to search again
            App.get().updateBookmarkHighlight();
            App.get().reloadSelectedItem();
        }
        return true;
    }

    /**
     * Enables only the actions that can be done.
     */
    private void updateState() {
        int numSelected = list.getSelectedIndices().length;
        int numItems = highlighted.isSelected() ? App.get().resultsTable.getSelectedRowCount()
                : App.get().appCase.getMultiBookmarks().getTotalChecked();
        butAdd.setEnabled(numSelected > 0 && numItems > 0);
        butRemove.setEnabled(numSelected > 0 && numItems > 0);
        butDelete.setEnabled(numSelected > 0);
        shortcutBookmark.setActive(numSelected == 1);

        boolean editable = mode != Mode.MULTIPLE;
        String name = nameField.getText().trim();
        boolean nameExists = !name.isEmpty() && !isValidName(name);
        nameField.setForeground(nameExists ? errorColor : UIManager.getColor("TextField.foreground"));
        nameField.setToolTipText(
                Messages.getString(nameExists ? "BookmarksManager.AlreadyExists" : "BookmarksManager.NewBookmark.Tip"));
        butNew.setEnabled(mode != Mode.CREATE || isDirty());
        butSave.setEnabled(editable && !name.isEmpty() && !nameExists && (mode == Mode.CREATE || isDirty()));
        nameField.setEnabled(editable);
        butColor.setEnabled(editable);
        commentsTextArea.setEnabled(editable);
        highlightedTermsTextArea.setEnabled(editable);
        butAddSearch.setEnabled(editable
                && appendTerm(highlightedTermsTextArea.getText(), App.get().appletListener.getSearchText()) != null);
    }

    /**
     * Shows the colors to choose, over the dialog, below the button.
     */
    private void showColors() {
        // from now on, the color of a new bookmark does not follow its name
        colorFixed = true;
        BookmarkColorPopup.show(butColor, color, c -> {
            color = c;
            updateColorButton();
            updateState();
        });
    }

    private static boolean isValidSearch(String search) {
        return search != null && !search.isBlank() && !search.trim().equals("*") && !search.trim().equals("*:*");
    }

    /**
     * Adds a term as the last line of the terms, if not there yet.
     *
     * @return the new terms, or null if the term is not valid or already there
     */
    private static String appendTerm(String terms, String term) {
        if (!isValidSearch(term)) {
            return null;
        }
        String trimmed = term.trim();
        if (terms == null || terms.isBlank()) {
            return trimmed;
        }
        if (terms.lines().anyMatch(line -> line.trim().equals(trimmed))) {
            return null;
        }
        return terms.stripTrailing() + "\n" + trimmed;
    }

    private ArrayList<IItemId> getUniqueSelectedIds() {
        final ArrayList<IItemId> uniqueSelectedIds = new ArrayList<IItemId>();
        final App app = App.get();
        if (checked.isSelected()) {
            int sourceId = 0;
            for (IPEDSource source : app.appCase.getAtomicSources()) {
                BitSet ids = new BitSet();
                // we must add items in index order
                final int finalSourceId = sourceId;
                source.getLuceneIdStream().forEach(luceneId -> {
                    int id = source.getId(luceneId);
                    if (source.getBookmarks().isChecked(id) && !ids.get(id)) {
                        uniqueSelectedIds.add(new ItemId(finalSourceId, id));
                        ids.set(id);
                    }
                });
                sourceId++;
            }
        } else if (highlighted.isSelected()) {
            BitSet bitSet = new BitSet();
            for (int row : app.resultsTable.getSelectedRows()) {
                int rowModel = app.resultsTable.convertRowIndexToModel(row);
                bitSet.set(rowModel);
            }
            // we must add items in index order
            bitSet.stream().forEach(rowModel -> uniqueSelectedIds.add(app.ipedResult.getItem(rowModel)));
        }

        return uniqueSelectedIds;
    }

    private void bookmark(ArrayList<IItemId> uniqueSelectedIds, List<String> bookmarks, boolean insert, boolean isNew) {
        if (uniqueSelectedIds.isEmpty() && !isNew) {
            showMessage(Messages.getString(checked.isSelected() ? "BookmarksManager.AlertNoCheckedtems" : "BookmarksManager.AlertNoHighlightedItems"));
            return;
        }

        String searchText = null;
        if (insert && !uniqueSelectedIds.isEmpty() && BookmarksUserSettings.isAddSearchToHighlightedTerms()) {
            searchText = App.get().appletListener.getSearchText();
        }
        String termsToAdd = searchText;

        new Thread() {
            public void run() {
                if (duplicates.isSelected())
                    includeDuplicates(uniqueSelectedIds);

                for (String bookmark : bookmarks) {
                    if (insert) {
                        App.get().appCase.getMultiBookmarks().addBookmark(uniqueSelectedIds, bookmark);
                    } else {
                        App.get().appCase.getMultiBookmarks().removeBookmark(uniqueSelectedIds, bookmark);
                    }
                }
                boolean termsAdded = addToHighlightedTerms(bookmarks, termsToAdd);
                App.get().appCase.getMultiBookmarks().saveState();
                BookmarksController.get().updateUI();
                if (termsAdded) {
                    SwingUtilities.invokeLater(() -> highlightedTermsChanged(bookmarks));
                }
            }
        }.start();
    }

    /**
     * Adds a search to the highlighted terms of the bookmarks, as a new line, if
     * not there yet. Each case is updated separately, so different terms in
     * different cases are kept.
     *
     * @return true if the terms of any bookmark changed
     */
    private static boolean addToHighlightedTerms(List<String> bookmarks, String search) {
        if (!isValidSearch(search)) {
            return false;
        }
        boolean changed = false;
        for (IIPEDSource source : App.get().appCase.getAtomicSources()) {
            IBookmarks caseBookmarks = source.getBookmarks();
            for (String bookmark : bookmarks) {
                int id = caseBookmarks.getBookmarkId(bookmark);
                if (id == -1) {
                    continue;
                }
                String terms = appendTerm(caseBookmarks.getBookmarkHighlightedTerms(id), search);
                if (terms != null) {
                    caseBookmarks.setBookmarkHighlightedTerms(id, terms);
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * Updates the UI after the highlighted terms of the bookmarks changed: the
     * terms shown in this dialog, the terms panel and the highlight. No search is
     * run, the new highlight is used by the next items shown.
     */
    private void highlightedTermsChanged(List<String> bookmarks) {
        for (String bookmark : bookmarks) {
            BookmarksMismatchChecker.get().setMismatch(bookmark, null);
        }
        // the changes of the user in the fields are kept
        if (mode == Mode.EDIT && bookmarks.contains(editedBookmark) && !isDirty()) {
            loadFields();
        }
        App.get().bookmarksListener.updateActiveHighlightedTerms();
        App.get().updateBookmarkHighlight();
    }

    @Override
    public void valueChanged(ListSelectionEvent e) {
        // Do nothing if selection has not finished changing
        if (e.getValueIsAdjusting() || programmaticSelection)
            return;
        selectionChanged();
    }

    /**
     * Loads the fields, unless they already show the selection.
     */
    private void selectionChanged() {
        int[] selected = list.getSelectedIndices();
        boolean same = (mode == Mode.CREATE && selected.length == 0) || (mode == Mode.EDIT && selected.length == 1
                && listModel.get(selected[0]).getName().equals(editedBookmark));
        if (same) {
            updateState();
        } else {
            loadFields();
        }
    }

    @Override
    public void keyTyped(KeyEvent e) {
    }

    @Override
    public void keyReleased(KeyEvent e) {
    }

    @Override
    public void keyPressed(KeyEvent e) {
        if (e.isConsumed())
            return;

        if (e.getKeyCode() == KeyEvent.VK_SHIFT || e.getKeyCode() == KeyEvent.VK_CONTROL || e.getKeyCode() == KeyEvent.VK_ALT) {
            return;
        }

        // Avoid conflict with CTRL+A (select all), CTRL+B (Open bookmarks manager
        // window) and CTRL+C (copy selected table cell content).
        if (e.isControlDown() && (e.getKeyCode() == 'B' || e.getKeyCode() == 'C')) {
            showMessage(Messages.getString("BookmarksManager.KeyStrokeAlert4"));
            e.consume();
            return;
        }

        // Avoid conflict with keys used for selection/navigation in the bookmark list,
        // items table or items gallery.
        if ((e.isControlDown() && e.getKeyCode() == 'A') || e.getKeyCode() == KeyEvent.VK_LEFT || e.getKeyCode() == KeyEvent.VK_RIGHT || e.getKeyCode() == KeyEvent.VK_UP || e.getKeyCode() == KeyEvent.VK_DOWN
                || e.getKeyCode() == KeyEvent.VK_HOME || e.getKeyCode() == KeyEvent.VK_END || e.getKeyCode() == KeyEvent.VK_PAGE_UP || e.getKeyCode() == KeyEvent.VK_PAGE_DOWN) {
            return;
        }

        // Avoid conflict with keys that are used for item selection (space) and
        // recursive item selection (R), parents (P), references (F) and referenced by (D)
        if (e.getKeyCode() == KeyEvent.VK_SPACE || Arrays.asList('R', 'P', 'F', 'D').contains((char) e.getKeyCode())) {
            if (e.getSource() == list) {
                showMessage(Messages.getString("BookmarksManager.KeyStrokeAlert4"));
                e.consume();
            }
            return;
        }

        KeyStroke stroke = KeyStroke.getKeyStroke(e.getKeyCode(), e.getModifiersEx(), true);

        if (e.getSource() == list) {
            if (list.getSelectedIndices().length != 1) {
                showMessage(Messages.getString("BookmarksManager.KeyStrokeAlert1"));
                e.consume();
                return;
            }
            if ((e.getModifiersEx() & KeyEvent.ALT_DOWN_MASK) != 0) {
                showMessage(Messages.getString("BookmarksManager.KeyStrokeAlert2"));
                e.consume();
                return;
            }

            int index = list.getSelectedIndex();

            if (keystrokeToBookmark.containsKey(stroke)) {
                if (list.getModel().getElementAt(index).getKey() == stroke) {
                    removeKeyStroke(list.getModel().getElementAt(index).getName());
                    list.getModel().getElementAt(index).setKey(null);
                    list.repaint();
                } else {
                    showMessage(Messages.getString("BookmarksManager.KeyStrokeAlert3"));
                }
                e.consume();
                return;
            }

            list.getModel().getElementAt(index).setKey(stroke);
            list.repaint();

            String bookmarkStr = list.getModel().getElementAt(index).getName();
            removeKeyStroke(bookmarkStr);

            setKeyStroke(stroke, bookmarkStr);
            e.consume();

        } else {
            String bookmark = keystrokeToBookmark.get(stroke);
            if (bookmark == null) {
                return;
            }
            ArrayList<IItemId> uniqueSelectedIds = getUniqueSelectedIds();
            bookmark(uniqueSelectedIds, Collections.singletonList(bookmark), (e.getModifiersEx() & KeyEvent.ALT_DOWN_MASK) == 0, false);
            e.consume();
        }

    }

    private void setKeyStroke(KeyStroke stroke, String bookmarkStr) {
        keystrokeToBookmark.put(stroke, bookmarkStr);
        keystrokeToBookmark.put(getRemoveKey(stroke), bookmarkStr);

        App.get().appCase.getMultiBookmarks().setBookmarkKeyStroke(bookmarkStr, stroke);
        App.get().appCase.getMultiBookmarks().saveState();
    }

    private void removeKeyStroke(String bookmarkStr) {
        Iterator<KeyStroke> iterator = keystrokeToBookmark.keySet().iterator();
        while (iterator.hasNext()) {
            String bookmark = keystrokeToBookmark.get(iterator.next());
            if (bookmark.equalsIgnoreCase(bookmarkStr)) {
                iterator.remove();
            }
        }
        App.get().appCase.getMultiBookmarks().removeBookmarkKeyStroke(bookmarkStr);
        App.get().appCase.getMultiBookmarks().saveState();
    }

    // alt key remove from bookmark
    private KeyStroke getRemoveKey(KeyStroke k) {
        return KeyStroke.getKeyStroke(k.getKeyCode(), k.getModifiers() | KeyEvent.ALT_DOWN_MASK, true);
    }

    private void showMessage(String msg) {
        JOptionPane.showMessageDialog(dialog, msg, dialog.getTitle(), JOptionPane.INFORMATION_MESSAGE);
    }

    public boolean hasSingleKeyShortcut() {
        for (KeyStroke k : keystrokeToBookmark.keySet()) {
            if ((k.getModifiers() & (InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK)) == 0) {
                int c = k.getKeyCode();
                if ((c >= KeyEvent.VK_0 && c <= KeyEvent.VK_9) || (c >= KeyEvent.VK_A && c <= KeyEvent.VK_Z)) {
                    return true;
                }
            }
        }
        return false;
    }
}
