package iped.viewers.components;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BidiLineRendererTest {
    @Test
    public void firstStrongCharacterDeterminesDirectionIgnoringMarkup() {
        assertTrue(BidiLineRenderer.isRtl("<html><pre>03 <font bgcolor=\"yellow\">عقد</font> IPED</pre></html>"));
        assertFalse(BidiLineRenderer.isRtl("<html><pre>Invoice 03 عقد</pre></html>"));
        assertFalse(BidiLineRenderer.isRtl("<html><pre>2026-05-07 03:42</pre></html>"));
    }
}
