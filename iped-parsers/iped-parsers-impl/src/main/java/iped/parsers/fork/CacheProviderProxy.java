package iped.parsers.fork;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.Serializable;

import org.apache.tika.fork.ForkProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.cache.ICache;
import iped.cache.ICacheProvider;

/**
 * Cache provider used in the forked parsing process. It forwards the cache
 * operations to the cache of the parent process, see
 * {@link CacheProviderResource}. So all forked processes share the same cache
 * and it can use storages that can't be opened by many processes.
 */
class CacheProviderProxy implements ICacheProvider, ForkProxy {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(CacheProviderProxy.class);

    static final int GET = 1;
    static final int PUT = 2;

    private final int resource;

    private transient DataInputStream input;
    private transient DataOutputStream output;

    public CacheProviderProxy(int resource) {
        this.resource = resource;
    }

    @Override
    public void init(DataInputStream input, DataOutputStream output) {
        this.input = input;
        this.output = output;
    }

    @Override
    public <V extends Serializable> ICache<V> getCache(String name, Class<V> valueType) {
        return new ICache<V>() {

            @Override
            public V get(String key) {
                try {
                    synchronized (output) {
                        sendRequest(GET, name, valueType, key);
                        output.flush();
                        if (input.readBoolean()) {
                            return valueType.cast(ForkObjectInputStream.readObject(input, valueType.getClassLoader()));
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("Error reading from cache {}: {}", name, e.toString());
                }
                return null;
            }

            @Override
            public void put(String key, V value) {
                try {
                    synchronized (output) {
                        sendRequest(PUT, name, valueType, key);
                        ForkObjectInputStream.sendObject(value, output);
                        output.flush();
                        // waits the parent to finish, keeping the communication synchronous
                        input.readBoolean();
                    }
                } catch (Exception e) {
                    LOGGER.warn("Error writing to cache {}: {}", name, e.toString());
                }
            }
        };
    }

    private void sendRequest(int operation, String name, Class<?> valueType, String key) throws java.io.IOException {
        output.writeByte(ForkServer.RESOURCE);
        output.writeByte(resource);
        output.writeByte(operation);
        output.writeUTF(name);
        output.writeUTF(valueType.getName());
        output.writeUTF(key);
    }
}
