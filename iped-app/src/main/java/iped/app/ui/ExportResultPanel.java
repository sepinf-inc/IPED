package iped.app.ui;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.text.NumberFormat;

import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.text.DefaultCaret;

import iped.localization.LocaleResolver;

/**
 * Content of the window shown when an export ends: a header and rows with a
 * title and a value.
 */
class ExportResultPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    // a longer folder is truncated, with the whole path in its tooltip
    private static final int MAX_FOLDER_WIDTH = 560;

    private int rows;

    ExportResultPanel(String header) {
        super(new GridBagLayout());
        JLabel label = new JLabel(header);
        label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() + 2f));
        GridBagConstraints c = new GridBagConstraints();
        c.gridwidth = 3;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, 0, 10, 0);
        add(label, c);
    }

    /**
     * Creates the content for an exported file, with its name, its size and its
     * folder. Other rows can be added to it.
     */
    static ExportResultPanel forFile(File file) {
        ExportResultPanel panel = new ExportResultPanel(file.getName());
        String bytes = NumberFormat.getIntegerInstance(LocaleResolver.getLocale()).format(file.length());
        panel.addRow(Messages.getString("ExportFiles.FileSize"), CopyProgressDialog.formatSize(file.length()) + " (" + bytes + " bytes)");
        panel.addFolderRow(Messages.getString("CopyProgressDialog.DestinationFolder"), file.getAbsoluteFile().getParentFile(), file);
        return panel;
    }

    private GridBagConstraints addTitle(String title) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = ++rows;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 0, 3, 12);
        add(new JLabel(title + ":"), c);
        c.gridx = 1;
        c.insets = new Insets(3, 0, 3, 0);
        return c;
    }

    void addRow(String title, String value) {
        GridBagConstraints c = addTitle(title);
        c.gridwidth = 2;
        add(new JLabel(value), c);
    }

    /**
     * Adds a row with a folder and a small button that opens it with the file
     * manager of the operating system.
     *
     * @param selected
     *            file of the folder to be selected in the file manager, may be null
     */
    void addFolderRow(String title, File folder, File selected) {
        GridBagConstraints c = addTitle(title);
        JLabel path = new JLabel(folder.getAbsolutePath());
        path.setToolTipText(folder.getAbsolutePath());
        Dimension size = path.getPreferredSize();
        path.setMinimumSize(new Dimension(0, size.height));
        path.setPreferredSize(new Dimension(Math.min(size.width, MAX_FOLDER_WIDTH), size.height));
        add(path, c);

        Icon icon = UIManager.getIcon("FileView.directoryIcon");
        JButton open = icon != null ? new JButton(icon) : new JButton("...");
        open.setToolTipText(Messages.getString("ExportFiles.OpenFolder"));
        open.setMargin(new Insets(0, 2, 0, 2));
        open.putClientProperty("JComponent.sizeVariant", "small");
        open.setFocusable(false);
        open.addActionListener(e -> new Thread(() -> {
            try {
                if (selected != null) {
                    ExternalFileOpen.showInFolder(selected);
                } else {
                    ExternalFileOpen.open(folder);
                }
            } catch (RuntimeException e1) {
                e1.printStackTrace();
            }
        }).start());
        c.gridx = 2;
        c.weightx = 1;
        c.insets = new Insets(0, 8, 0, 0);
        add(open, c);
    }

    /**
     * Adds a row with a hash, which can be selected and copied.
     */
    void addHashRow(String title, String hash) {
        GridBagConstraints c = addTitle(title);
        JTextField text = new JTextField(hash);
        text.setEditable(false);
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, text.getFont().getSize()));
        // the size of the field as it lays out the hash, and some room after the last character
        Dimension size = text.getPreferredSize();
        size.width += 3 * text.getFontMetrics(text.getFont()).charWidth('0');
        text.setPreferredSize(size);
        // the text can be selected, but the caret is not shown
        text.setCaret(new DefaultCaret() {
            private static final long serialVersionUID = 1L;

            @Override
            public void paint(Graphics g) {
            }
        });
        c.gridwidth = 2;
        // the hashes have fields of the same width
        c.fill = GridBagConstraints.HORIZONTAL;
        add(text, c);
    }

    /**
     * @param messageType
     *            a type of message of {@link JOptionPane}
     */
    void show(String title, int messageType) {
        JOptionPane.showMessageDialog(App.get(), this, title, messageType);
    }

}
