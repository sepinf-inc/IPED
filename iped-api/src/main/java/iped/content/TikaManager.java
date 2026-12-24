package iped.content;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;

import org.apache.tika.Tika;
import org.apache.tika.config.loader.TikaJsonConfig;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.Detector;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;

/**
 * Holds the components of Tika shared by all the application: parsers, detector
 * and media types. They are created only once, by
 * {@link #initializeTikaConfig()}.
 */
public class TikaManager {

    /**
     * System property with the path of the parsers configuration, a file in the
     * JSON format of Tika, like ParserConfig.json. Without it, the default parsers
     * of Tika are used.
     */
    public static final String CONFIG_SYS_PROP = "tika.config";

    private static class Components {
        private Parser parser;
        private EncodingDetector encodingDetector;
        private Detector detector;
        private MimeTypes mimeTypes;
        private Tika tika;
    }

    private static volatile Components components;

    public static void initializeTikaConfig() {
        initializeTikaConfig(true, true);
    }

    /**
     * Creates the global components of Tika. It must be called after the system
     * properties used by Tika (custom signatures and parsers configuration) were
     * set. It does nothing if they were already created, e.g. when the analysis UI
     * is opened in the same process that is running the processing.
     */
    public static synchronized void initializeTikaConfig(boolean checkCustomSignatures, boolean checkIpedParsers) {
        if (components != null) {
            return;
        }

        Components c = new Components();
        try {
            String configPath = System.getProperty(CONFIG_SYS_PROP);
            TikaLoader loader = configPath != null ? TikaLoader.load(Paths.get(configPath)) : TikaLoader.loadDefault();
            c.mimeTypes = TikaLoader.getMimeTypes();
            c.detector = loader.loadDetectors();
            c.encodingDetector = loader.loadEncodingDetectors();
            c.parser = loader.loadParsers();
        } catch (TikaConfigException | IOException e) {
            throw new IllegalStateException("Error loading Tika configuration", e);
        }
        c.tika = new Tika(c.detector, c.parser);

        // check if CustomSignatures.xml was loaded correctly
        if (checkCustomSignatures) {
            checkCustomSignatures(c.mimeTypes.getMediaTypeRegistry());
        }

        // check if any IPED parser was loaded
        if (checkIpedParsers) {
            checkIpedParsers(c.parser);
        }

        // only publish the components after they were validated
        components = c;
    }

    /**
     * Creates the parsers of a configuration in the format of ParserConfig.json,
     * without changing the global ones.
     * 
     * @return the composite of the parsers of the configuration
     */
    public static Parser loadParsers(InputStream parsersConfig) throws IOException, TikaConfigException {
        TikaJsonConfig config = TikaJsonConfig.load(parsersConfig);
        return TikaLoader.load(config, TikaManager.class.getClassLoader()).loadParsers();
    }

    private static Components get() {
        Components c = components;
        if (c == null) {
            throw new IllegalStateException("TikaConfig not initialized. Call TikaManager.initializeTikaConfig() before.");
        }
        return c;
    }

    /**
     * @return the composite of all configured parsers
     */
    public static Parser getParser() {
        return get().parser;
    }

    /**
     * @return the configured encoding detector, the one given to the configured
     *         parsers
     */
    public static EncodingDetector getEncodingDetector() {
        return get().encodingDetector;
    }

    public static Detector getDetector() {
        return get().detector;
    }

    public static MimeTypes getMimeTypes() {
        return get().mimeTypes;
    }

    public static MediaTypeRegistry getMediaTypeRegistry() {
        return get().mimeTypes.getMediaTypeRegistry();
    }

    /**
     * Returns a shared Tika facade built on the global components, to detect types
     * without creating them again, as "new Tika()" does.
     */
    public static Tika getTika() {
        return get().tika;
    }

    private static void checkCustomSignatures(MediaTypeRegistry registry) {
        if (registry.getSupertype(MediaType.parse("message/x-chat-message")).equals(MediaType.OCTET_STREAM)) {
            throw new IllegalStateException("Custom signature file was not loaded!");
        }
    }

    private static void checkIpedParsers(Parser composite) {
        boolean hasIpedParser = false;
        if (composite instanceof CompositeParser) {
            for (Parser parser : ((CompositeParser) composite).getAllComponentParsers()) {
                while (parser instanceof ParserDecorator) {
                    parser = ((ParserDecorator) parser).getWrappedParser();
                }
                if (parser.getClass().getName().startsWith("iped.parsers.")) {
                    hasIpedParser = true;
                    break;
                }
            }
        }
        if (!hasIpedParser) {
            throw new IllegalStateException("No IPED Parser was loaded!");
        }
    }

}
