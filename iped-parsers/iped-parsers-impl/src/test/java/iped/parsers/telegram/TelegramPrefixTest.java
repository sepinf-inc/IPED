package iped.parsers.telegram;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.io.InputStream;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.junit.Test;

import iped.parsers.util.MetadataUtil;

public class TelegramPrefixTest {

    /**
     * A report loads the parsers and normalizes the metadata of the chats and
     * contacts of a case again, before it parses a database. The media types of
     * these items are HTML subtypes.
     */
    @Test
    public void testPrefixIsKeptBeforeADatabaseIsParsed() throws Exception {
        ClassLoader loader = new ParserClassLoader();
        ((Runnable) loader.loadClass(Report.class.getName()).getDeclaredConstructor().newInstance()).run();
    }

    public static class Report implements Runnable {
        @Override
        public void run() {
            new TelegramParser();

            Metadata metadata = new Metadata();
            metadata.set(HttpHeaders.CONTENT_TYPE, "text/html");
            metadata.add(DecodedFields.PREFIX + "bot_info_version", "2");
            MetadataUtil.normalizeMetadata(metadata);

            assertEquals("2", metadata.get(DecodedFields.PREFIX + "bot_info_version"));
        }
    }

    /**
     * Loads the classes of the parsers again, like a new process. Other tests may
     * have parsed a database before, which registers the prefix in any case.
     */
    private static class ParserClassLoader extends ClassLoader {

        ParserClassLoader() {
            super(TelegramPrefixTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("iped.parsers.")) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                try (InputStream is = getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (is == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] bytes = is.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }
}
