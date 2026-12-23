package iped.app.ui;

import java.text.Bidi;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.event.DocumentEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.PlainDocument;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;

/** Keep numeric and ISO date ranges in Lucene order without adding bidi controls to the query. */
final class RtlQueryDocument extends PlainDocument {
    private static final long serialVersionUID = 1L;
    private static final String DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}(?:T[0-9]{2}(?:\\\\?:[0-9]{2}){2}(?:\\.[0-9]+)?Z)?";
    private static final String BOUND = "(?:\\*|" + DATE + "|[+-]?\\p{Nd}++(?:[,\\u066c]\\p{Nd}++)*+(?:[.\\u066b]\\p{Nd}++)?)";
    private static final Pattern RANGE = Pattern.compile(
            "\\\\.|\"(?:[^\"\\\\]++|\\\\.)*+\"?|[\\[{]\\s*(" + BOUND + ")\\s+(TO)\\s+(" + BOUND + ")\\s*[]}]");

    private transient Element rangeBidi;

    @Override
    public Element getBidiRootElement() {
        return rangeBidi == null ? super.getBidiRootElement() : rangeBidi;
    }

    @Override
    protected void fireInsertUpdate(DocumentEvent event) {
        updateRanges();
        super.fireInsertUpdate(event);
    }

    @Override
    protected void fireRemoveUpdate(DocumentEvent event) {
        updateRanges();
        super.fireRemoveUpdate(event);
    }

    private void updateRanges() {
        rangeBidi = null;
        String text;
        try {
            text = getText(0, getLength());
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
        Matcher matcher = RANGE.matcher(text);
        byte[] levels = null;
        while (matcher.find()) {
            if (matcher.start(1) < 0) {
                continue;
            }
            if (levels == null) {
                levels = new byte[text.length()];
            }
            // Negative embedding levels override the direction. Keep signs, date separators and
            // spaces in separate runs so Swing cannot attach them to a digit.
            int start = matcher.start();
            boolean latin = start >= 2 && text.charAt(start - 1) == ':'
                    && Character.getDirectionality(text.charAt(start - 2)) == Character.DIRECTIONALITY_LEFT_TO_RIGHT;
            if (latin) {
                // Separate a Latin field name from the LTR range in the RTL editor.
                levels[start - 1] = -1;
            }
            Arrays.fill(levels, start, matcher.end(), latin ? (byte) -2 : (byte) -1);
            Arrays.fill(levels, matcher.start(1), matcher.end(3), (byte) -4);
            Arrays.fill(levels, matcher.end(1), matcher.start(2), (byte) -6);
            Arrays.fill(levels, matcher.end(2), matcher.start(3), (byte) -6);
            for (int group : new int[] { 1, 3 }) {
                for (int pos = matcher.start(group); pos < matcher.end(group); pos++) {
                    char ch = text.charAt(pos);
                    if (ch == '-' || ch == '+' || ch == ':' || ch == '\\') {
                        levels[pos] = -8;
                    }
                }
            }
        }
        if (levels != null) {
            Bidi bidi = new Bidi(text.toCharArray(), 0, levels, 0, text.length(), Bidi.DIRECTION_RIGHT_TO_LEFT);
            BranchElement root = new BranchElement(null, null);
            Element[] runs = new Element[bidi.getRunCount()];
            for (int i = 0; i < runs.length; i++) {
                SimpleAttributeSet attributes = new SimpleAttributeSet();
                StyleConstants.setBidiLevel(attributes, bidi.getRunLevel(i));
                int end = i == runs.length - 1 ? getLength() + 1 : bidi.getRunLimit(i);
                runs[i] = createLeafElement(root, attributes, bidi.getRunStart(i), end);
            }
            root.replace(0, 0, runs);
            rangeBidi = root;
        }
    }
}
