package iped.engine.core;

import static org.junit.Assert.assertEquals;

import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.content.TikaManager;
import iped.parsers.sqlite.SQLite3Parser;
import iped.parsers.whatsapp.WhatsAppParser;
import iped.properties.MediaTypes;

public class QueuesProcessingOrderTest {

    @BeforeClass
    public static void setUp() throws Exception {
        TikaManager.initializeTikaConfig(false, false);
    }

    @Test
    public void testPriorities() {
        // the second time they come from the cache
        for (int i = 0; i < 2; i++) {
            assertEquals(1, QueuesProcessingOrder.getProcessingQueue(MediaTypes.RAW_IMAGE));
            assertEquals(2, QueuesProcessingOrder.getProcessingQueue(SQLite3Parser.MEDIA_TYPE));
            assertEquals(4, QueuesProcessingOrder.getProcessingQueue(WhatsAppParser.MSG_STORE_2));
            assertEquals(0, QueuesProcessingOrder.getProcessingQueue(MediaType.TEXT_PLAIN));
            assertEquals(0, QueuesProcessingOrder.getProcessingQueue(MediaType.OCTET_STREAM));
            // the queue end
            assertEquals(0, QueuesProcessingOrder.getProcessingQueue(null));
        }
    }

    @Test
    public void testTypesWithoutPriorityUseTheOneOfTheSupertype() {
        MediaTypeRegistry registry = TikaManager.getMediaTypeRegistry();
        int inherited = 0;
        for (MediaType type : registry.getTypes()) {
            int priority = QueuesProcessingOrder.getProcessingQueue(type);
            assertEquals(type.toString(), priority, QueuesProcessingOrder.getProcessingQueue(type));
            MediaType parent = registry.getSupertype(type);
            if (priority == 0 && parent != null && !MediaType.OCTET_STREAM.equals(parent)) {
                assertEquals(type.toString(), 0, QueuesProcessingOrder.getProcessingQueue(parent));
                inherited++;
            }
        }
        assertEquals(true, inherited > 100);
    }
}
