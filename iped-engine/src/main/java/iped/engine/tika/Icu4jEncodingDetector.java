package iped.engine.tika;

import java.util.Arrays;
import org.apache.tika.annotation.TikaComponent;

/**
 * ICU4J encoding detector of Tika that ignores charsets which are frequent false
 * positives.
 */
@TikaComponent(name = "iped-icu4j-encoding-detector", spi = false)
public class Icu4jEncodingDetector extends org.apache.tika.detect.icu4j.Icu4jEncodingDetector {

    private static final long serialVersionUID = 1L;

    public Icu4jEncodingDetector() {
        super(createConfig());
    }

    private static Config createConfig() {
        Config config = new Config();
        config.setIgnoreCharsets(Arrays.asList("IBM420", "IBM424"));
        return config;
    }

}
