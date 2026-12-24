package iped.engine.tika;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;

import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.asm.ClassParser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;

/**
 * The ASM library is used both by the class file parser of Tika and by the
 * JavaScript engine of the script tasks, which brings an older version: the
 * classpath of the engine must have the one that Tika needs.
 */
public class AsmDependencyTest {

    @Test
    public void testClassFileParser() throws Exception {
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (InputStream is = getClass().getResourceAsStream(getClass().getSimpleName() + ".class");
                TikaInputStream stream = TikaInputStream.get(is)) {
            new ClassParser().parse(stream, handler, new Metadata(), new ParseContext());
        }
        assertTrue(handler.toString(), handler.toString().contains("testClassFileParser"));
    }

    @Test
    public void testJavaScriptEngine() throws Exception {
        ScriptEngine engine = new ScriptEngineManager().getEngineByExtension("js");
        assertEquals(42, ((Number) engine.eval("function answer() { return 6 * 7; } answer();")).intValue());
    }

}
