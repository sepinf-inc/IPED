package iped.app.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;

import javax.swing.JList;
import javax.swing.SwingUtilities;

import org.junit.Test;

import iped.utils.LocalizedFormat;
import iped.utils.Messages;

public class ValueCountTest {

    private ValueCount group(boolean booleanField, String value) {
        LookupOrd lookup = new LookupOrd() {
            @Override
            public String lookupOrd(int ord) {
                return value;
            }
        };
        lookup.isBooleanField = booleanField;
        return new ValueCount(lookup, 2, 17);
    }

    @Test
    public void booleanLabelsKeepOriginalValuesAndCounts() {
        for (String raw : new String[] { "false", "true" }) {
            String label = Messages.getString(raw.equals("true") ? "Boolean.True" : "Boolean.False");
            ValueCount group = group(true, raw);
            assertEquals(label + " (" + LocalizedFormat.getNumberInstance().format(17) + ")", group.toString());
            assertTrue(group.matchesFilter(label));
            assertTrue(group.matchesFilter(raw));
            assertEquals(raw, group.getVal());
            assertEquals(2, group.getOrd());
            assertEquals(17, group.getCount());
        }
    }

    @Test
    public void rtlCountsAppearToTheLeftOfEveryValueType() {
        assertCountOnLeft(group(false, "PDF"));
        assertCountOnLeft(group(false, "محضر-03.txt"));
        assertCountOnLeft(group(false, "report-03.txt"));
        assertCountOnLeft(group(false, "مستند"));
        assertCountOnLeft(group(false, "report 12 (نهائي)"));
        assertCountOnLeft(group(true, "false"));
        assertCountOnLeft(new SingleValueCount(123.5));
        assertCountOnLeft(new RangeCount(1, 100, 0, 17));
    }

    private void assertCountOnLeft(ValueCount group) {
        assertEquals(group.toString(), group.getDisplayText(true));
        String text = group.getDisplayText(false);
        String count = "(" + LocalizedFormat.format(group.getCount()) + ")";
        int start = text.lastIndexOf(count);
        assertTrue(start > 0);
        TextLayout layout = new TextLayout(text, new Font(Font.DIALOG, Font.PLAIN, 14),
                new FontRenderContext(null, true, true));
        double countRight = layout.getLogicalHighlightShape(start, start + count.length()).getBounds2D().getMaxX();
        double valueLeft = layout.getLogicalHighlightShape(text.indexOf('\u2068') + 1, text.indexOf('\u2069')).getBounds2D().getMinX();
        assertTrue(text, countRight < valueLeft);
    }

    @Test
    public void swingPaintsCountOnLeftEvenForAsciiRows() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (String value : new String[] { "PDF", "123.5", "مستند" }) {
                ValueCount group = group(false, value);
                BufferedImage before = paintRow(group);
                group.incrementCount();
                BufferedImage after = paintRow(group);
                int lastChange = -1;
                for (int y = 0; y < before.getHeight(); y++) {
                    for (int x = 0; x < before.getWidth(); x++) {
                        if (before.getRGB(x, y) != after.getRGB(x, y)) {
                            lastChange = Math.max(lastChange, x);
                        }
                    }
                }
                assertTrue(value, lastChange >= 0 && lastChange < before.getWidth() - 25);
            }
        });
    }

    private BufferedImage paintRow(ValueCount group) {
        JList<String> list = new JList<>(new String[] { group.getDisplayText(false) });
        list.setComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
        list.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 16));
        list.setSize(300, 32);
        BufferedImage image = new BufferedImage(list.getWidth(), list.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            list.paint(g);
        } finally {
            g.dispose();
        }
        return image;
    }

    @Test
    public void onlyFileNameFiltersReorderMixedExtensions() {
        String name = "Report ملف 03.txt";
        ValueCount group = group(false, name);
        assertTrue(group.getDisplayText(false).contains(name));
        group.lo.isFileName = true;
        assertTrue(group.getDisplayText(false).contains(iped.utils.UiUtil.formatFileName(name, false)));
        assertEquals(name, group.getVal());
        assertCountOnLeft(group);
    }

    @Test
    public void leavesTextAndUnknownValuesUnchanged() {
        assertTrue(group(false, "true").toString().startsWith("true ("));
        assertTrue(group(true, "unknown").toString().startsWith("unknown ("));
    }
}
