package iped.parsers.fork;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.spi.IIORegistry;
import javax.imageio.spi.ImageReaderSpi;

import org.junit.Test;

import iped.content.TikaManager;

public class ExternalParsingParserFactoryTest {

    private static final String BMP = "image/bmp";

    private static List<ImageReaderSpi> getReaders(String mime) {
        List<ImageReaderSpi> readers = new ArrayList<>();
        Iterator<ImageReader> it = ImageIO.getImageReadersByMIMEType(mime);
        while (it.hasNext()) {
            readers.add(it.next().getOriginatingProvider());
        }
        return readers;
    }

    private static boolean isFromJdk(ImageReaderSpi reader) {
        return reader.getClass().getName().startsWith("com.sun.");
    }

    @Test
    public void testImageReadersHaveThePriorityOfTheMainProcess() throws Exception {
        List<ImageReaderSpi> readers = getReaders(BMP);
        assertTrue("More than one reader of BMP is needed by this test", readers.size() > 1);

        // the order of the readers changes from one process to another: here the
        // reader of the JDK is put after all the others
        IIORegistry registry = IIORegistry.getDefaultInstance();
        for (ImageReaderSpi jdk : readers) {
            for (ImageReaderSpi other : readers) {
                if (isFromJdk(jdk) && !isFromJdk(other)) {
                    registry.setOrdering(ImageReaderSpi.class, other, jdk);
                }
            }
        }
        assertEquals(false, isFromJdk(getReaders(BMP).get(0)));

        TikaManager.initializeTikaConfig(false, false);
        new ExternalParsingParserFactory(Collections.emptyMap()).build();

        // the metadata of an image are read with the first reader of its format
        assertEquals(true, isFromJdk(getReaders(BMP).get(0)));
    }

}
