package iped.parsers.fork;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.Serializable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.lang3.StringUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.cache.ICache;
import iped.cache.ICacheProvider;

/**
 * Tests the cache of the parent process being used by a forked process,
 * connecting the proxy to the resource by pipes.
 */
public class CacheProviderProxyTest {

    private static final int RESOURCE_ID = 3;

    private Map<String, Object> parentValues = new ConcurrentHashMap<>();

    private ICacheProvider parentProvider = new ICacheProvider() {
        @Override
        public <V extends Serializable> ICache<V> getCache(String name, Class<V> valueType) {
            return new ICache<V>() {
                @Override
                public V get(String key) {
                    return valueType.cast(parentValues.get(name + ":" + key));
                }

                @Override
                public void put(String key, V value) {
                    parentValues.put(name + ":" + key, value);
                }
            };
        }
    };

    private CacheProviderProxy proxy;
    private DataOutputStream forkOutput;
    private Thread parentThread;

    @Before
    public void connect() throws Exception {
        PipedInputStream parentIn = new PipedInputStream(1 << 16);
        PipedInputStream forkIn = new PipedInputStream(1 << 16);
        forkOutput = new DataOutputStream(new PipedOutputStream(parentIn));
        DataOutputStream parentOutput = new DataOutputStream(new PipedOutputStream(forkIn));

        proxy = new CacheProviderProxy(RESOURCE_ID);
        proxy.init(new DataInputStream(forkIn), forkOutput);

        // does what ForkClient does while the forked process is parsing
        CacheProviderResource resource = new CacheProviderResource(parentProvider);
        DataInputStream input = new DataInputStream(parentIn);
        parentThread = new Thread(() -> {
            try {
                while (true) {
                    assertEquals(ForkServer.RESOURCE, input.readByte());
                    assertEquals(RESOURCE_ID, input.readUnsignedByte());
                    resource.process(input, parentOutput);
                }
            } catch (EOFException e) {
                // fork side closed
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        parentThread.start();
    }

    @After
    public void disconnect() throws Exception {
        forkOutput.close();
        parentThread.join(5000);
    }

    @Test
    public void testForkedProcessUsesTheCacheOfTheParent() {
        ICache<String> cache = proxy.getCache("ocr", String.class);

        assertNull(cache.get("key"));

        cache.put("key", "value");
        assertEquals("value", parentValues.get("ocr:key"));
        assertEquals("value", cache.get("key"));

        // a value stored by the parent or by another forked process
        parentValues.put("ocr:other", "from parent");
        assertEquals("from parent", cache.get("other"));
    }

    @Test
    public void testLargeValues() {
        ICache<String> cache = proxy.getCache("ocr", String.class);
        String large = StringUtils.repeat("página de texto ", 300_000);
        cache.put("large", large);
        assertEquals(large, cache.get("large"));
    }
}
