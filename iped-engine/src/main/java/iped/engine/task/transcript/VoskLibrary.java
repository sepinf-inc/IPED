package iped.engine.task.transcript;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.vosk.LibVosk;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;

/**
 * Binding of the functions of the native Vosk library used by
 * {@link VoskTranscriptTask}, instead of the Model, Recognizer and LibVosk
 * classes of the Java library of Vosk.
 * <p>
 * Those classes load the library with the default open flags of JNA, which on
 * Linux include RTLD_GLOBAL. The library has a copy of OpenBLAS linked into it
 * and exports its symbols, so libraries loaded later and linked to another
 * OpenBLAS, like dlib used by face recognition, had their references resolved to
 * this copy and the JVM crashed (#3136). Here it is loaded with RTLD_LAZY only,
 * so its symbols are not seen by other libraries.
 */
final class VoskLibrary {

    /** dlopen() flag of Linux and macOS */
    private static final int RTLD_LAZY = 0x1;

    static {
        NativeLibrary library;
        if (Platform.isWindows()) {
            // LibVosk extracts the DLLs the library depends on before loading it, so its
            // instance of the library is used. Windows has no global namespace of symbols.
            try {
                Class.forName(LibVosk.class.getName(), true, LibVosk.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            library = NativeLibrary.getInstance("libvosk",
                    Collections.singletonMap(Library.OPTION_CLASSLOADER, LibVosk.class.getClassLoader()));
        } else {
            Map<String, Object> options = new HashMap<>();
            // the library is a resource of the jar of Vosk
            options.put(Library.OPTION_CLASSLOADER, LibVosk.class.getClassLoader());
            options.put(Library.OPTION_OPEN_FLAGS, RTLD_LAZY);
            library = NativeLibrary.getInstance("vosk", options);
        }
        Native.register(VoskLibrary.class, library);
    }

    private VoskLibrary() {
    }

    static native void vosk_set_log_level(int level);

    static native Pointer vosk_model_new(String modelPath);

    static native void vosk_model_free(Pointer model);

    static native Pointer vosk_recognizer_new(Pointer model, float sampleRate);

    static native void vosk_recognizer_set_words(Pointer recognizer, boolean words);

    static native boolean vosk_recognizer_accept_waveform(Pointer recognizer, byte[] data, int length);

    /** The returned JSON is in UTF-8 and belongs to the recognizer. */
    static native Pointer vosk_recognizer_result(Pointer recognizer);

    /** The returned JSON is in UTF-8 and belongs to the recognizer. */
    static native Pointer vosk_recognizer_final_result(Pointer recognizer);

    static native void vosk_recognizer_reset(Pointer recognizer);

    static native void vosk_recognizer_free(Pointer recognizer);

}
