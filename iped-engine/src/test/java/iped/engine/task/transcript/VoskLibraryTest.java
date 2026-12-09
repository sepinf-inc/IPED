package iped.engine.task.transcript;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeFalse;

import org.junit.Test;

import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;

public class VoskLibraryTest {

    @Test
    public void testSymbolsAreNotGlobal() {
        assumeFalse("Windows has no global namespace of symbols", Platform.isWindows());

        // loads the library
        VoskLibrary.vosk_set_log_level(-2);
        assertNull("no model in this folder", VoskLibrary.vosk_model_new("missing-vosk-model"));

        // neither its functions nor the symbols of the OpenBLAS it contains can be found
        // by other libraries
        for (String symbol : new String[] { "vosk_model_new", "gotoblas" }) {
            try {
                NativeLibrary.getProcess().getGlobalVariableAddress(symbol);
                fail(symbol + " is visible to other libraries");
            } catch (UnsatisfiedLinkError e) {
                // expected
            }
        }
    }

}
