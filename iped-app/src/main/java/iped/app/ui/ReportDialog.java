package iped.app.ui;

import iped.utils.CharsetUtil;
import iped.utils.JavaExecutable;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Dimension;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.event.TableModelEvent;
import javax.swing.event.TableModelListener;
import javax.swing.filechooser.FileFilter;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.bootstrap.Bootstrap;
import iped.app.processing.CmdLineArgsImpl;
import iped.app.ui.bookmarks.BookmarkIcon;
import iped.app.ui.columns.ColumnsSelectReportUI;
import iped.app.ui.utils.GearIcon;
import iped.data.IMultiBookmarks;
import iped.engine.data.MultiBitmapBookmarks;
import iped.engine.util.Util;
import iped.io.URLUtil;
import iped.utils.UiUtil;

public class ReportDialog implements ActionListener, TableModelListener {

    private static Logger logger = LoggerFactory.getLogger(ReportDialog.class);

    // for the buttons that open another dialog
    private static final String ELLIPSIS = "...";
    private static final int MIN_VISIBLE_ROWS = 3;

    JDialog dialog = new JDialog(App.get());
    ReportInfoDialog caseInfo = new ReportInfoDialog(dialog);
    JLabel top = new JLabel(Messages.getString("ReportDialog.ChooseLabel")); //$NON-NLS-1$
    Object[] header = { Boolean.FALSE, Messages.getString("ReportDialog.TableHeader1"), //$NON-NLS-1$ //$NON-NLS-2$
            Messages.getString("ReportDialog.TableHeader2") }; //$NON-NLS-1$
    List<JCheckBox> checkboxes = new ArrayList<>();
    JPanel panel = new JPanel(new BorderLayout());
    JTable table;
    JScrollPane scrollPane;
    Box footer = new Box(BoxLayout.PAGE_AXIS);
    JTextField output = new JTextField();
    JTextField keywords = new JTextField();
    JButton outButton = new JButton("..."); //$NON-NLS-1$
    JButton infoButton = new JButton(Messages.getString("ReportDialog.FillInfo") + ELLIPSIS);
    JButton propertiesButton = new JButton(Messages.getString("ReportDialog.PropertiesButton") + ELLIPSIS);
    JButton keywordsButton = new JButton("..."); //$NON-NLS-1$
    JButton generate = new JButton(Messages.getString("ReportDialog.Create"), new GearIcon());
    JCheckBox noAttachs = new JCheckBox(Messages.getString("ReportDialog.NoAttachments")); //$NON-NLS-1$
    JCheckBox noLinkedItems = new JCheckBox(Messages.getString("ReportDialog.noLinkedItems")); //$NON-NLS-1$
    JCheckBox filteredItemsOnly = new JCheckBox(Messages.getString("ReportDialog.FilteredItemsOnly")); //$NON-NLS-1$
    JCheckBox append = new JCheckBox(Messages.getString("ReportDialog.AddToReport")); //$NON-NLS-1$
    JRadioButton bothReports = new JRadioButton(Messages.getString("ReportDialog.BothReports"), true);
    JRadioButton htmlReportOnly = new JRadioButton(Messages.getString("ReportDialog.HtmlReportOnly"));
    JRadioButton portableCaseOnly = new JRadioButton(Messages.getString("ReportDialog.PortableCaseOnly"));
    JCheckBox selectAll = new JCheckBox();

    HashSet<String> noContent = new HashSet<>();

    public ReportDialog() {

        dialog.setTitle(Messages.getString("ReportDialog.Title")); //$NON-NLS-1$
        dialog.setBounds(0, 0, 600, 580);
        dialog.setLocationRelativeTo(null);

        Box reportTypePanel = new Box(BoxLayout.PAGE_AXIS);
        reportTypePanel.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
        reportTypePanel.add(new JLabel(Messages.getString("ReportDialog.ReportType")));
        ButtonGroup reportTypeGroup = new ButtonGroup();
        for (JRadioButton reportType : Arrays.asList(bothReports, htmlReportOnly, portableCaseOnly)) {
            reportTypeGroup.add(reportType);
            reportTypePanel.add(reportType);
        }
        htmlReportOnly.addItemListener(e -> {
            append.setEnabled(!htmlReportOnly.isSelected());
            if (htmlReportOnly.isSelected())
                append.setSelected(false);
        });
        portableCaseOnly.addItemListener(e -> {
            // these options are used just by the HTML report
            propertiesButton.setEnabled(!portableCaseOnly.isSelected());
            infoButton.setEnabled(!portableCaseOnly.isSelected());
        });

        JPanel footer1 = new JPanel(new BorderLayout());
        footer1.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
        footer1.add(new JLabel(Messages.getString("ReportDialog.Output")), BorderLayout.NORTH); //$NON-NLS-1$
        footer1.add(output, BorderLayout.CENTER);
        footer1.add(outButton, BorderLayout.LINE_END);

        JPanel footer3 = new JPanel(new BorderLayout());
        footer3.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
        footer3.add(new JLabel(Messages.getString("ReportDialog.KeywordsFile")), BorderLayout.NORTH); //$NON-NLS-1$
        footer3.add(keywords, BorderLayout.CENTER);
        footer3.add(keywordsButton, BorderLayout.LINE_END);

        propertiesButton.setToolTipText(Messages.getString("ReportDialog.PropertiesLabel"));
        infoButton.setToolTipText(Messages.getString("ReportDialog.CaseInfoToolTip"));
        setSameSize(propertiesButton, infoButton, generate);

        Box buttonsPanel = new Box(BoxLayout.LINE_AXIS);
        buttonsPanel.setBorder(BorderFactory.createEmptyBorder(15, 0, 0, 0));
        buttonsPanel.add(propertiesButton);
        buttonsPanel.add(Box.createHorizontalStrut(5));
        buttonsPanel.add(infoButton);
        buttonsPanel.add(Box.createHorizontalStrut(5));
        buttonsPanel.add(Box.createHorizontalGlue());
        buttonsPanel.add(generate);

        append.setToolTipText(Messages.getString("ReportDialog.AppendWarning"));

        footer.add(noAttachs);
        footer.add(noLinkedItems);
        footer.add(filteredItemsOnly);
        footer.add(reportTypePanel);
        footer.add(footer1);
        footer.add(append);
        footer.add(footer3);
        footer.add(buttonsPanel);

        for (Component c : footer.getComponents())
            ((JComponent) c).setAlignmentX(0);

        updateList();

        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        panel.add(top, BorderLayout.NORTH);
        panel.add(scrollPane, BorderLayout.CENTER);
        panel.add(footer, BorderLayout.SOUTH);

        outButton.addActionListener(this);
        propertiesButton.addActionListener(this);
        infoButton.addActionListener(this);
        keywordsButton.addActionListener(this);
        generate.addActionListener(this);

        dialog.getContentPane().add(panel);
    }

    private static void setSameSize(JButton... buttons) {
        Dimension size = new Dimension();
        for (JButton button : buttons) {
            Dimension d = button.getPreferredSize();
            size.setSize(Math.max(size.width, d.width), Math.max(size.height, d.height));
        }
        // the text may need some more pixels in scaled screens
        size.width += 10;
        for (JButton button : buttons) {
            button.setPreferredSize(size);
            button.setMinimumSize(size);
            button.setMaximumSize(size);
        }
    }

    public void setVisible() {
        UiUtil.applyOrientation(dialog);
        if (UiUtil.isRightToLeft()) {
            output.setComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
            keywords.setComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
        }
        updateMinimumSize();
        dialog.setVisible(true);
    }

    /**
     * Does not allow the dialog to be so small that components overlap or are cut.
     */
    void updateMinimumSize() {
        // the size of the window frame is known only after the native window is created
        dialog.addNotify();
        Insets frame = dialog.getInsets();
        Insets border = panel.getInsets();
        Insets scroll = scrollPane.getInsets();
        int width = Math.max(footer.getPreferredSize().width, top.getPreferredSize().width);
        int height = footer.getPreferredSize().height + top.getPreferredSize().height
                + table.getTableHeader().getPreferredSize().height + table.getRowHeight() * MIN_VISIBLE_ROWS + scroll.top + scroll.bottom;
        dialog.setMinimumSize(new Dimension(width + border.left + border.right + frame.left + frame.right,
                height + border.top + border.bottom + frame.top + frame.bottom));
    }

    public void updateList() {

        IMultiBookmarks multiBookmarks = App.get().appCase.getMultiBookmarks();
        String[] labels = multiBookmarks.getBookmarkSet().toArray(new String[0]);
        Arrays.sort(labels, Collator.getInstance());

        Object[][] data = new Object[labels.length][];
        int i = 0;
        for (String label : labels) {
            Object[] row = { multiBookmarks.isInReport(label), label, false };
            data[i++] = row;
        }
        TableModel tableModel = new TableModel(data, header);
        table = new JTable(tableModel);
        table.getColumnModel().getColumn(0).setMaxWidth(20);
        // the last column always fits its localized title
        int thumbsOnlyWidth = table.getTableHeader().getDefaultRenderer()
                .getTableCellRendererComponent(table, header[2], false, false, -1, 2).getPreferredSize().width + 20;
        table.getColumnModel().getColumn(2).setMinWidth(thumbsOnlyWidth);
        table.getColumnModel().getColumn(2).setMaxWidth(thumbsOnlyWidth);
        // the default renderer is shared, so the alignment must be set for both columns
        table.getColumnModel().getColumn(1).setHeaderRenderer(getHeaderRenderer(SwingConstants.LEADING));
        table.getColumnModel().getColumn(2).setHeaderRenderer(getHeaderRenderer(SwingConstants.CENTER));
        table.setRowHeight(IconManager.getIconSize());

        tableModel.addTableModelListener(this);
        scrollPane = new JScrollPane(table);

        ((JComponent) table.getDefaultRenderer(Boolean.class)).setOpaque(true);

        table.getColumnModel().getColumn(0).setHeaderRenderer(new DefaultTableCellRenderer() {

            private static final long serialVersionUID = 1L;
            private boolean listenerAdded = false;

            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int col) {
                JTableHeader header = table.getTableHeader();
                if (!listenerAdded) {
                    header.addMouseListener(new MouseAdapter() {
                        @Override
                        public void mouseClicked(MouseEvent e) {
                            if (header.columnAtPoint(e.getPoint()) == 0) {
                                selectAll.doClick();
                            }
                        }
                    });
                    listenerAdded = true;
                }
                return selectAll;
            }
        });

        table.getColumnModel().getColumn(1).setCellRenderer(new DefaultTableCellRenderer() {

            private static final long serialVersionUID = 1L;

            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                setComponentOrientation(table.getComponentOrientation());
                setIcon(value == null ? null : BookmarkIcon.getIcon(multiBookmarks, value.toString()));
                return this;
            }
        });

        selectAll.addActionListener(this);

    }

    private static TableCellRenderer getHeaderRenderer(int alignment) {
        return (table, value, isSelected, hasFocus, row, col) -> {
            Component c = table.getTableHeader().getDefaultRenderer().getTableCellRendererComponent(table, value, isSelected, hasFocus, row, col);
            c.setComponentOrientation(table.getComponentOrientation());
            if (c instanceof JLabel)
                ((JLabel) c).setHorizontalAlignment(alignment);
            return c;
        };
    }

    private class TableModel extends DefaultTableModel {

        private static final long serialVersionUID = 1L;

        TableModel(Object[][] data, Object[] columnNames) {
            super(data, columnNames);
        }

        @Override
        public Class<?> getColumnClass(int col) {
            if (col != 1)
                return Boolean.class;
            return String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int col) {
            if (col == 1)
                return false;
            return true;
        }
    }

    @Override
    public void actionPerformed(ActionEvent e) {

        if (e.getSource() == outButton) {
            JFileChooser fileChooser = new AppFileChooser();
            fileChooser.setCurrentDirectory(App.get().appCase.getCaseDir());
            fileChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (fileChooser.showOpenDialog(App.get()) == JFileChooser.APPROVE_OPTION)
                output.setText(fileChooser.getSelectedFile().getAbsolutePath());
        }

        if (e.getSource() == infoButton) {
            caseInfo.setVisible(true);
        }
        
        if (e.getSource() == propertiesButton) {
            ColumnsSelectReportUI.getInstance().setVisible();
        }

        if (e.getSource() == keywordsButton) {
            JFileChooser fileChooser = new AppFileChooser();
            fileChooser.setCurrentDirectory(App.get().appCase.getCaseDir());
            fileChooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
            if (fileChooser.showOpenDialog(App.get()) == JFileChooser.APPROVE_OPTION)
                keywords.setText(fileChooser.getSelectedFile().getAbsolutePath());
        }

        if (e.getSource() == generate) {
            if (isInputOK())
                generateReport();
        }

        if (e.getSource() == selectAll) {
            for (int i = 0; i < table.getRowCount(); i++) {
                table.setValueAt(selectAll.isSelected(), i, 0);
            }
        }

    }

    private boolean isInputOK() {
        if (this.output.getText().trim().isEmpty()) {
            JOptionPane.showMessageDialog(null, Messages.getString("ReportDialog.OutputRequired")); //$NON-NLS-1$
            return false;
        }

        return true;
    }

    private void generateReport() {

        String caseInfo;
        try {
            caseInfo = this.caseInfo.getReportInfo().writeReportInfoFile().getAbsolutePath();
        } catch (IOException e1) {
            e1.printStackTrace();
            JOptionPane.showMessageDialog(null, Messages.getString("ReportDialog.ReportError"), //$NON-NLS-1$
                    Messages.getString("ReportDialog.ErrorTitle"), JOptionPane.ERROR_MESSAGE); //$NON-NLS-1$
            return;
        }
        String keywords = this.keywords.getText().trim();
        String output = this.output.getText().trim();
        logger.info("Generating report to " + output); //$NON-NLS-1$

        URL url = URLUtil.getURL(this.getClass());
        try {
            String classpath = new File(url.toURI()).getAbsolutePath();
            if (!classpath.endsWith(".jar")) //$NON-NLS-1$
                classpath = App.get().appCase.getAtomicSources().get(0).getModuleDir().getAbsolutePath() + File.separator + "lib" + File.separator + "iped-search-app.jar"; //$NON-NLS-1$ //$NON-NLS-2$

            File input = File.createTempFile("report", ".iped"); //$NON-NLS-1$ //$NON-NLS-2$
            App.get().appCase.getMultiBookmarks().saveState(input);

            if (filteredItemsOnly.isSelected()) {
                // filter a copy, the user bookmarks must not be changed
                MultiBitmapBookmarks copy = (MultiBitmapBookmarks) Util.readObject(input.getAbsolutePath());
                copy.retainOnly(App.get().getResults());
                if (!copy.hasItemsToReport()) {
                    input.delete();
                    JOptionPane.showMessageDialog(null, Messages.getString("ReportDialog.NoFilteredItems")); //$NON-NLS-1$
                    return;
                }
                Util.writeObject(copy, input.getAbsolutePath());
            }

            List<String> cmd = new ArrayList<>();
            cmd.addAll(Arrays.asList(JavaExecutable.getPath(), "-cp", classpath, "-D" + Bootstrap.UI_REPORT_SYS_PROP,
                    Bootstrap.class.getCanonicalName(), "-d", input.getAbsolutePath(),
                    "-o", output));

            if (!caseInfo.isEmpty())
                cmd.addAll(Arrays.asList("-asap", caseInfo)); //$NON-NLS-1$

            if (!keywords.isEmpty())
                cmd.addAll(Arrays.asList("-l", keywords)); //$NON-NLS-1$

            if (noAttachs.isSelected())
                cmd.add("--nopstattachs"); //$NON-NLS-1$

            if (noLinkedItems.isSelected())
                cmd.add(CmdLineArgsImpl.noLinkedItemsOption); // $NON-NLS-1$

            if (append.isSelected())
                cmd.add("--append"); //$NON-NLS-1$

            if (htmlReportOnly.isSelected())
                cmd.add(CmdLineArgsImpl.noPortableCaseOption);

            if (portableCaseOnly.isSelected())
                cmd.add(CmdLineArgsImpl.noHtmlReportOption);

            for (String label : noContent) {
                cmd.add("-nocontent"); //$NON-NLS-1$
                cmd.add(label);
            }

            logger.info("Report command: " + cmd.toString()); //$NON-NLS-1$

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            monitorReport(process);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void monitorReport(final Process process) {
        new Thread() {
            public void run() {
                byte[] b = new byte[1024 * 1024];
                try {
                    int r = 0;
                    while ((r = process.getInputStream().read(b)) != -1) {
                        String msg = new String(b, 0, r, CharsetUtil.NATIVE).trim();
                        if (!msg.isEmpty())
                            logger.info(msg);
                    }

                    int result = process.waitFor();
                    if (result == 0)
                        JOptionPane.showMessageDialog(null, Messages.getString("ReportDialog.ReportFinished")); //$NON-NLS-1$
                    else
                        JOptionPane.showMessageDialog(null, Messages.getString("ReportDialog.ReportError"), //$NON-NLS-1$
                                Messages.getString("ReportDialog.ErrorTitle"), JOptionPane.ERROR_MESSAGE); //$NON-NLS-1$

                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }.start();
    }

    private class AsapFileFilter extends FileFilter {
        @Override
        public boolean accept(File f) {
            return f.isDirectory() || f.getName().toLowerCase().endsWith(".asap"); //$NON-NLS-1$
        }

        @Override
        public String getDescription() {
            return "*.asap"; //$NON-NLS-1$
        }
    }

    @Override
    public void tableChanged(TableModelEvent e) {

        if (e.getColumn() == 0) {
            Boolean checked = (Boolean) table.getValueAt(e.getFirstRow(), 0);
            String label = (String) table.getValueAt(e.getFirstRow(), 1);
            App.get().appCase.getMultiBookmarks().setInReport(label, checked);
            App.get().appCase.getMultiBookmarks().saveState();
        }
        if (e.getColumn() == 2) {
            Boolean checked = (Boolean) table.getValueAt(e.getFirstRow(), 2);
            String label = (String) table.getValueAt(e.getFirstRow(), 1);
            if (checked)
                noContent.add(label);
            else
                noContent.remove(label);
        }

    }

}
