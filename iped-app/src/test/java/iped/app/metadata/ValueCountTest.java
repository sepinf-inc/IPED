package iped.app.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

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
    public void leavesTextAndUnknownValuesUnchanged() {
        assertTrue(group(false, "true").toString().startsWith("true ("));
        assertTrue(group(true, "unknown").toString().startsWith("unknown ("));
    }
}
