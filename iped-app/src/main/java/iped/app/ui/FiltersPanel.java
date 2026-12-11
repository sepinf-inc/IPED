package iped.app.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionListener;
import java.net.URL;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.function.Predicate;

import javax.swing.BoxLayout;
import javax.swing.DropMode;
import javax.swing.GrayFilter;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JCheckBox;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTree;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import javax.swing.filechooser.FileNameExtensionFilter;

import org.apache.lucene.search.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.controls.CheckBoxTreeCellRenderer;
import iped.app.ui.controls.HoverButton;
import iped.app.ui.filterdecisiontree.CombinedFilterer;
import iped.app.ui.filterdecisiontree.DecisionNode;
import iped.app.ui.filterdecisiontree.FilterNode;
import iped.app.ui.filterdecisiontree.OperandNode;
import iped.app.ui.filterdecisiontree.OperandNode.Operand;
import iped.app.ui.filterdecisiontree.OperandPopupMenu;
import iped.app.ui.filters.FilterTransferHandler;
import iped.app.ui.io.FilterStateIO;
import iped.viewers.api.ClearFilterListener;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IMiniaturizable;
import iped.viewers.api.IQueryFilterer;

public class FiltersPanel extends JPanel implements ClearFilterListener, IQueryFilterer// internal combinedfilterer
                                                                                       // wrapper to reflect on panel
                                                                                       // color
{
    private static final Logger LOGGER = LoggerFactory.getLogger(FiltersPanel.class);
    private static final String FILTER_FILE_EXTENSION = ".ipedfilter";
    private static final String HISTORY_NORMAL_ICON = "historyNormalIcon";
    private static final String HISTORY_GRAY_ICON = "historyGrayIcon";
    private static final String HISTORY_AVAILABLE = "historyAvailable";
    private JTree filtersTree;
    private JScrollPane filtersTreePane;
    private JTree combinedFiltererTree;
    private JScrollPane combinedFiltererTreePane;
    private JSplitPane splitPane;

    private CombinedFilterer combinedFilterer;
    private OperandPopupMenu operandMenu;
    FilterManager filterManager;
    private URL invertUrl;
    private ImageIcon invertIcon;
    private ImageIcon intersectionIcon;
    private ImageIcon combinationIcon;
    private JCheckBox ckStructuredFilterer;
    private FiltererMenu filtererMenu;
    private FilterStateHistory stateHistory;
    private JButton historyBack;
    private JButton historyForward;

    private volatile TreePath lastClickedPath;

    public FiltersPanel() {
        invertUrl = this.getClass().getResource("negative.png");
        invertIcon = new ImageIcon(invertUrl);
        intersectionIcon = new ImageIcon(this.getClass().getResource("intersection.png"));
        combinationIcon = new ImageIcon(this.getClass().getResource("combination.png"));
    }

    public TreePath getLastClickedPath() {
        return lastClickedPath;
    }

    public void install(FilterManager filterManager) {
        this.filterManager = filterManager;
        filtersTree = new JTree();
        CheckBoxTreeCellRenderer treeCellRenderer = new CheckBoxTreeCellRenderer(filtersTree, new Predicate<Object>() {
            @Override
            public boolean test(Object t) {
                if (t instanceof IFilterer) {
                    return filterManager.isFiltererEnabled((IFilterer) t);
                }
                return false;
            }
        }, new Predicate<Object>() {
            @Override
            public boolean test(Object t) {
                if (t instanceof IFilterer) {
                    return ((IFilterer) t).hasFilters();
                }
                return false;
            }
        });

        filtersTree.setCellRenderer(treeCellRenderer);
        filtersTree.setCellEditor(treeCellRenderer);
        filtersTree.setEditable(true);
        filtersTree.setSelectionModel(null);
        filtersTree.setRootVisible(false);
        filtersTree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                lastClickedPath = filtersTree.getPathForLocation(e.getX(), e.getY());
            }
        });
        filtersTree.addMouseMotionListener(new MouseMotionListener() {
            @Override
            public void mouseDragged(MouseEvent e) {
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                TreePath tp = filtersTree.getPathForLocation(e.getX(), e.getY());
                if (tp != null && tp.getLastPathComponent() instanceof IFilter) {
                    filtersTree.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                } else {
                    filtersTree.setCursor(Cursor.getDefaultCursor());
                }
            }
        });

        refreshFiltersTree();

        combinedFilterer = new CombinedFilterer();

        filterManager.addResultSetFilterer(combinedFilterer);
        filterManager.setFiltererEnabled(combinedFilterer, false);

        combinedFiltererTree = new JTree(new CombinedFilterTreeModel(combinedFilterer)) {
            private static final long serialVersionUID = 1L;
            private final String dragHereMsg = Messages
                    .get("iped.app.ui.filterdecisiontree.CombinedFilterer.dragAndDropTooltip");
            private final JLabel label = new JLabel();

            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                if (((CombinedFilterTreeModel) getModel()).getFiltersToNodeMap().size() == 0) {
                    paintHintText(g);
                }
            }

            private void paintHintText(Graphics g) {
                Graphics2D g2d = (Graphics2D) g.create();
                g2d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int margin = 20;
                int availableWidth = Math.max(50, getWidth() - margin);
                String html = String.format("<html><center>%s</center></html>", dragHereMsg);
                label.setHorizontalAlignment(SwingConstants.CENTER);
                label.setEnabled(false);
                label.setText(html);
                int textHeight = label.getPreferredSize().height;
                label.setSize(availableWidth, textHeight);

                int x = (getWidth() - availableWidth) / 2;
                int y = (getHeight() - textHeight) / 2;
                g2d.translate(x, y);
                label.paint(g2d);
                g2d.dispose();
            }
        };
        combinedFiltererTree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        combinedFiltererTree.setCellRenderer(new DefaultTreeCellRenderer() {

            JLabel nlabel = new JLabel(invertIcon);
            JPanel p = new JPanel(new BorderLayout());

            @Override
            public Component getTreeCellRendererComponent(JTree tree, Object value, boolean sel, boolean expanded,
                    boolean leaf, int row, boolean hasFocus) {
                p.removeAll();
                JLabel label = (JLabel) super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row,
                        hasFocus);
                p.setOpaque(false);
                p.add(label, BorderLayout.CENTER);
                if ((value instanceof CombinedFilterer)) {
                    value = ((CombinedFilterer) value).getRootNode();
                }
                if ((value instanceof DecisionNode) && (((DecisionNode) value).isInverted())) {
                    p.add(nlabel, BorderLayout.WEST);
                }
                if ((value instanceof OperandNode)) {
                    OperandNode op = ((OperandNode) value);
                    if (op.getOperand() == Operand.OR) {
                        label.setIcon(combinationIcon);
                    } else {
                        label.setIcon(intersectionIcon);
                    }
                }
                if (value instanceof FilterNode) {
                    IFilter filter = ((FilterNode) value).getFilter();
                    if (filter instanceof IMiniaturizable) {
                        Image newimg = ((IMiniaturizable) filter).getThumb().getScaledInstance(16, 16,
                                java.awt.Image.SCALE_SMOOTH);
                        label.setIcon(new ImageIcon(newimg));
                    }
                }
                return p;
            }

        });

        splitPane = new JSplitPane();

        splitPane.setDividerSize(2);
        splitPane.setOneTouchExpandable(true);
        splitPane.setResizeWeight(.4);
        splitPane.setOrientation(JSplitPane.VERTICAL_SPLIT);
        filtersTreePane = new JScrollPane(filtersTree);
        splitPane.setTopComponent(filtersTreePane);

        JPanel structuredFiltererTreePanel = new JPanel(new BorderLayout());
        ckStructuredFilterer = new JCheckBox(combinedFilterer.getFilterName());
        ckStructuredFilterer
                .setToolTipText(Messages.get(combinedFilterer.getClass().getName() + Messages.TOOLTIP_NAME_SUFFIX));
        ckStructuredFilterer.addItemListener(new ItemListener() {
            @Override
            public void itemStateChanged(ItemEvent e) {
                if (ckStructuredFilterer.isSelected()) {
                    ckStructuredFilterer.setBackground(CheckBoxTreeCellRenderer.ENABLED_BK_COLOR);
                    ckStructuredFilterer.setOpaque(true);
                    filterManager.setFiltererEnabled(combinedFilterer, true);
                    ckStructuredFilterer.updateUI();
                } else {
                    ckStructuredFilterer.setBackground(ckStructuredFilterer.getParent().getBackground());
                    ckStructuredFilterer.setOpaque(false);
                    filterManager.setFiltererEnabled(combinedFilterer, false);
                    ckStructuredFilterer.updateUI();
                }
                App.get().setDockablesColors();
                App.get().getAppListener().updateFileListing();
            }
        });
        JPanel combinedHeader = new JPanel(new BorderLayout());
        combinedHeader.add(ckStructuredFilterer, BorderLayout.CENTER);
        structuredFiltererTreePanel.add(combinedHeader, BorderLayout.NORTH);
        combinedFiltererTreePane = new JScrollPane(combinedFiltererTree);
        structuredFiltererTreePanel.add(combinedFiltererTreePane, BorderLayout.CENTER);
        splitPane.setBottomComponent(structuredFiltererTreePanel);
        this.setLayout(new BorderLayout());
        this.add(splitPane, BorderLayout.CENTER);

        JPanel stateButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 2));
        JButton saveManager = createStateButton("FiltersPanel.SaveState", false, true);
        JButton loadManager = createStateButton("FiltersPanel.LoadState", false, false);
        JButton saveCombined = createStateButton("FiltersPanel.SaveCombined", true, true);
        JButton loadCombined = createStateButton("FiltersPanel.LoadCombined", true, false);
        historyBack = createHistoryButton("FiltersPanel.HistoryBack", "prev.png");
        historyForward = createHistoryButton("FiltersPanel.HistoryForward", "next.png");
        updateHistoryButton(historyBack, false, "FiltersPanel.HistoryBack");
        updateHistoryButton(historyForward, false, "FiltersPanel.HistoryForward");
        saveManager.addActionListener(e -> chooseStateFile(true, false));
        loadManager.addActionListener(e -> openStateFile(loadManager, false));
        saveCombined.addActionListener(e -> chooseStateFile(true, true));
        loadCombined.addActionListener(e -> openStateFile(loadCombined, true));
        historyBack.addActionListener(e -> {
            if (stateHistory != null && Boolean.TRUE.equals(historyBack.getClientProperty(HISTORY_AVAILABLE))) {
                stateHistory.back();
            }
        });
        historyForward.addActionListener(e -> {
            if (stateHistory != null && Boolean.TRUE.equals(historyForward.getClientProperty(HISTORY_AVAILABLE))) {
                stateHistory.forward();
            }
        });
        stateButtons.add(historyBack);
        stateButtons.add(historyForward);
        stateButtons.add(saveManager);
        stateButtons.add(loadManager);
        JPanel combinedButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 2));
        combinedButtons.add(saveCombined);
        combinedButtons.add(loadCombined);
        combinedHeader.add(combinedButtons, BorderLayout.EAST);
        this.add(stateButtons, BorderLayout.SOUTH);

        operandMenu = new OperandPopupMenu(combinedFiltererTree, combinedFilterer);

        filtererMenu = new FiltererMenu();

        filtersTree.setDragEnabled(true);

        filtersTree.addMouseListener(new MouseAdapter() {
            public void showPopupMenu(MouseEvent e) {
                TreePath tp = filtersTree.getPathForLocation(e.getX(), e.getY());
                if (tp != null) {
                    Object o = tp.getLastPathComponent();
                    filtererMenu.setContext(o);
                    filtererMenu.show((JComponent) e.getSource(), e.getX(), e.getY());
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                super.mousePressed(e);
                if (e.isPopupTrigger()) {
                    showPopupMenu(e);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                super.mouseReleased(e);
                if (e.isPopupTrigger()) {
                    showPopupMenu(e);
                }
            }
        });

        combinedFiltererTree.setDragEnabled(true);
        combinedFiltererTree.setRootVisible(true);

        FiltersPanel self = this;

        FilterTransferHandler fth = new FilterTransferHandler(this, combinedFilterer);
        combinedFiltererTree.setTransferHandler(fth);
        combinedFiltererTree.setDropMode(DropMode.ON);
        filtersTree.setTransferHandler(fth);

        combinedFiltererTree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                lastClickedPath = combinedFiltererTree.getPathForLocation(e.getX(), e.getY());
            }
        });

        combinedFiltererTree.addMouseListener(new MouseAdapter() {
            public void showPopupMenu(MouseEvent e) {
                Object o = combinedFiltererTree.getPathForLocation(e.getX(), e.getY()).getLastPathComponent();
                if (o instanceof CombinedFilterer || o instanceof DecisionNode) {
                    if (o instanceof CombinedFilterer) {
                        operandMenu.setDecisionNode(((CombinedFilterer) o).getRootNode());
                        operandMenu.disableRemove();
                    } else {
                        operandMenu.setDecisionNode((DecisionNode) o);
                        operandMenu.enableRemove();
                    }
                    operandMenu.show((JComponent) e.getSource(), e.getX(), e.getY());
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                super.mousePressed(e);
                if (e.isPopupTrigger()) {
                    showPopupMenu(e);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                super.mouseReleased(e);
                if (e.isPopupTrigger()) {
                    showPopupMenu(e);
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                super.mouseDragged(e);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                super.mouseMoved(e);
            }
        });
    }

    void initializeHistory() {
        if (stateHistory != null)
            stateHistory.close();
        stateHistory = null;
        updateHistoryButton(historyBack, false, "FiltersPanel.HistoryBack");
        updateHistoryButton(historyForward, false, "FiltersPanel.HistoryForward");
        if (App.get().appCase == null || App.get().appCase.getAtomicSources().isEmpty())
            return;
        stateHistory = new FilterStateHistory(App.get().appCase.getAtomicSources().get(0),
                filterManager, this, historyBack, historyForward);
        SwingUtilities.invokeLater(this::recordHistory);
    }

    public void recordHistory() {
        if (stateHistory != null)
            stateHistory.recordIfChanged();
    }

    void recordHistoryAfter(Runnable action) {
        if (stateHistory == null)
            action.run();
        else
            stateHistory.recordAfterBatch(action);
    }

    void closeHistory() {
        if (stateHistory != null)
            stateHistory.close();
    }

    private JButton createHistoryButton(String messageKey, String iconName) {
        HoverButton button = new HoverButton();
        Image image = new ImageIcon(getClass().getResource(iconName)).getImage();
        ImageIcon normalIcon = new ImageIcon(image.getScaledInstance(18, 18, Image.SCALE_SMOOTH));
        button.putClientProperty(HISTORY_NORMAL_ICON, normalIcon);
        button.putClientProperty(HISTORY_GRAY_ICON,
                new ImageIcon(GrayFilter.createDisabledImage(normalIcon.getImage())));
        updateHistoryButton(button, false, messageKey);
        button.setPreferredSize(new Dimension(28, 24));
        return button;
    }

    static void updateHistoryButton(JButton button, boolean available, String messageKey) {
        button.putClientProperty(HISTORY_AVAILABLE, available);
        Icon icon = (Icon) button.getClientProperty(available ? HISTORY_NORMAL_ICON : HISTORY_GRAY_ICON);
        button.setIcon(icon);
        // Keep the button enabled so its explanatory tooltip remains available.
        String description = Messages.get(messageKey + (available ? "" : "Unavailable"));
        button.setToolTipText(description);
        button.getAccessibleContext().setAccessibleName(description);
    }

    private JButton createStateButton(String messageKey, boolean combined, boolean save) {
        HoverButton button = new HoverButton();
        String description = Messages.get(messageKey);
        String icon = "filter-state-" + (combined ? "combined" : "manager")
                + "-" + (save ? "save" : "load") + ".png";
        button.setIcon(new ImageIcon(getClass().getResource(icon)));
        button.setToolTipText(description);
        button.getAccessibleContext().setAccessibleName(description);
        button.setPreferredSize(new Dimension(28, 24));
        return button;
    }

    @Override
    public void updateUI() {
        super.updateUI();
        if (filtersTree != null) {
            filtersTree.updateUI();
        }

    }

    @Override
    public void clearFilter() {
        ckStructuredFilterer.setSelected(false);
        ckStructuredFilterer.setBackground(ckStructuredFilterer.getParent().getBackground());
        ckStructuredFilterer.setOpaque(false);
        filterManager.setFiltererEnabled(combinedFilterer, false);
        ckStructuredFilterer.updateUI();
    }

    public CombinedFilterer getCombinedFilterer() {
        return combinedFilterer;
    }

    private void openStateFile(JButton button, boolean combinedOnly) {
        List<File> recentFiles = getRecentFilterFiles(combinedOnly);
        if (recentFiles.isEmpty()) {
            chooseStateFile(false, combinedOnly);
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        JMenuItem browse = new JMenuItem(Messages.get("FiltersPanel.OpenFile"));
        browse.addActionListener(e -> chooseStateFile(false, combinedOnly));
        menu.add(browse);
        menu.addSeparator();
        for (File recentFile : recentFiles) {
            String label = recentFile.getName();
            try {
                String name = FilterStateIO.readName(recentFile, combinedOnly);
                if (name != null && !name.isEmpty()) {
                    label = name + " (" + recentFile.getName() + ")";
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Could not read recent filter name from {}", recentFile, e);
            }
            JMenuItem item = new JMenuItem(label);
            item.setToolTipText(recentFile.getAbsolutePath());
            item.addActionListener(e -> loadStateFile(recentFile, combinedOnly));
            menu.add(item);
        }
        menu.show(button, 0, button.getHeight());
    }

    private List<File> getRecentFilterFiles(boolean combinedOnly) {
        try {
            return recentFilterFiles().get(combinedOnly);
        } catch (IOException e) {
            LOGGER.warn("Could not read recent filter files", e);
            return java.util.Collections.emptyList();
        }
    }

    private void rememberRecentFilterFile(File file, boolean combinedOnly) {
        try {
            recentFilterFiles().remember(file, combinedOnly);
        } catch (IOException e) {
            LOGGER.warn("Could not save recent filter files", e);
        }
    }

    private RecentFilterFiles recentFilterFiles() {
        return new RecentFilterFiles(App.get().appCase.getAtomicSources().get(0));
    }

    private void chooseStateFile(boolean save, boolean combinedOnly) {
        JTextField stateName = save ? new JTextField(20) : null;
        JFileChooser chooser = new JFileChooser() {
            @Override
            public void approveSelection() {
                if (stateName != null && stateName.getText().trim().isEmpty()) {
                    JOptionPane.showMessageDialog(this, Messages.get("FiltersPanel.StateNameRequired"),
                            Messages.get("FiltersPanel.StateError"), JOptionPane.WARNING_MESSAGE);
                    stateName.requestFocusInWindow();
                    return;
                }
                super.approveSelection();
            }
        };
        if (save) {
            chooser.setDialogType(JFileChooser.SAVE_DIALOG);
        }
        chooser.setFileFilter(save
                ? new FileNameExtensionFilter(Messages.get("FiltersPanel.FilterFilesSave"), "ipedfilter")
                : new FileNameExtensionFilter(Messages.get("FiltersPanel.FilterFilesLoad"), "ipedfilter", "json"));
        if (stateName != null) {
            if (!placeNameAboveFileName(chooser, stateName)) {
                String name;
                do {
                    name = JOptionPane.showInputDialog(this, Messages.get("FiltersPanel.StateName"));
                    if (name == null) {
                        return;
                    }
                } while (name.trim().isEmpty());
                stateName.setText(name);
            }
        }
        int result = save ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        if (result != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (save && !file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(FILTER_FILE_EXTENSION)) {
            String baseName = file.getName();
            if (baseName.toLowerCase(java.util.Locale.ROOT).endsWith(".json")) {
                baseName = baseName.substring(0, baseName.length() - ".json".length());
            }
            file = new File(file.getParentFile(), baseName + FILTER_FILE_EXTENSION);
        }
        if (save && file.exists() && JOptionPane.showConfirmDialog(this,
                Messages.get("FiltersPanel.Overwrite"), Messages.get("FiltersPanel.SaveState"),
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            if (save) {
                if (combinedOnly) {
                    FilterStateIO.saveCombined(file, combinedFilterer, ckStructuredFilterer.isSelected(),
                            stateName.getText(), filterManager.getFilterStateRegistry());
                } else {
                    FilterStateIO.saveManager(file, filterManager, this, stateName.getText());
                }
                rememberRecentFilterFile(file, combinedOnly);
            } else {
                loadStateFile(file, combinedOnly);
            }
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), Messages.get("FiltersPanel.StateError"),
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void loadStateFile(File file, boolean combinedOnly) {
        try {
            if (combinedOnly) {
                ckStructuredFilterer
                        .setSelected(FilterStateIO.loadCombined(file, combinedFilterer, combinedFiltererTree,
                                filterManager.getFilterStateRegistry()));
                App.get().getAppListener().updateFileListing();
            } else {
                FilterStateIO.loadManager(file, filterManager, this);
            }
            rememberRecentFilterFile(file, combinedOnly);
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), Messages.get("FiltersPanel.StateError"),
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private boolean placeNameAboveFileName(Container container, JTextField stateName) {
        for (Component component : container.getComponents()) {
            if (component instanceof JLabel) {
                JLabel fileNameLabel = (JLabel) component;
                if (fileNameLabel.getLabelFor() instanceof JTextField
                        && fileNameLabel.getParent() instanceof JPanel
                        && fileNameLabel.getParent().getParent() instanceof JPanel) {
                    JPanel fileNameRow = (JPanel) fileNameLabel.getParent();
                    JPanel rows = (JPanel) fileNameRow.getParent();
                    if (!(rows.getLayout() instanceof BoxLayout)) {
                        continue;
                    }
                    JTextField fileNameField = (JTextField) fileNameLabel.getLabelFor();
                    JLabel nameLabel = new JLabel(Messages.get("FiltersPanel.StateName"));
                    nameLabel.setLabelFor(stateName);
                    nameLabel.setHorizontalAlignment(fileNameLabel.getHorizontalAlignment());
                    Dimension labelSize = fileNameLabel.getPreferredSize();
                    nameLabel.setMinimumSize(labelSize);
                    nameLabel.setPreferredSize(labelSize);
                    nameLabel.setMaximumSize(labelSize);
                    stateName.setColumns(fileNameField.getColumns());

                    JPanel nameRow = new JPanel();
                    nameRow.setLayout(new BoxLayout(nameRow, BoxLayout.X_AXIS));
                    nameRow.setAlignmentX(fileNameRow.getAlignmentX());
                    nameRow.add(nameLabel);
                    nameRow.add(stateName);
                    rows.add(nameRow, rows.getComponentZOrder(fileNameRow));
                    rows.revalidate();
                    return true;
                }
            }
            if (component instanceof Container && placeNameAboveFileName((Container) component, stateName)) {
                return true;
            }
        }
        return false;
    }

    public void installCombinedTree(CombinedFilterTreeModel model, OperandNode root, boolean enabled,
            java.util.Collection<IFilter> filters) {
        combinedFilterer.replaceTree(root, filters);
        combinedFiltererTree.setModel(model);
        ckStructuredFilterer.setSelected(enabled);
    }

    public void refreshFiltersTree() {
        refreshFiltersTree(null);
    }

    public void refreshFiltersTree(IFilterer changedFilterer) {
        if (filtersTree != null) {
            List<IFilterer> expandedFilterers = new ArrayList<>();
            Enumeration<TreePath> expanded = filtersTree.getExpandedDescendants(
                    new TreePath(filtersTree.getModel().getRoot()));
            while (expanded != null && expanded.hasMoreElements()) {
                TreePath path = expanded.nextElement();
                if (path.getPathCount() == 2 && path.getLastPathComponent() instanceof IFilterer) {
                    expandedFilterers.add((IFilterer) path.getLastPathComponent());
                }
            }
            filtersTree.setModel(new FiltersTreeModel(filterManager.getFilterers()));
            filtersTree.updateUI();
            Object root = filtersTree.getModel().getRoot();
            for (IFilterer filterer : expandedFilterers) {
                filtersTree.expandPath(new TreePath(new Object[] { root, filterer }));
            }
            if (changedFilterer != null) {
                filtersTree.expandPath(new TreePath(new Object[] { root, changedFilterer }));
            }
        }
    }

    @Override
    public List<IFilter> getDefinedFilters() {
        // does not expose filters as it is not actually registered as result set
        // filterer
        return null;
    }

    @Override
    public boolean hasFilters() {
        // does not expose filters as it is not actually registered as result set
        // filterer
        return false;
    }

    @Override
    public boolean hasFiltersApplied() {
        // Wraps combofilterer
        return ckStructuredFilterer != null && ckStructuredFilterer.isSelected();
    }

    @Override
    public Query getQuery() {
        // does not expose filters as it is not actually registered as result set
        // filterer
        return null;
    }
}
