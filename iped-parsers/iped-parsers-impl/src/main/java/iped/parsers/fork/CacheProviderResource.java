package iped.parsers.fork;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Serializable;

import org.apache.tika.fork.ForkResource;

import iped.cache.ICache;
import iped.cache.ICacheProvider;

/**
 * Executes, in the parent process, the cache operations requested by the
 * {@link CacheProviderProxy} of a forked parsing process.
 */
class CacheProviderResource implements ForkResource {

    private final ICacheProvider cacheProvider;

    public CacheProviderResource(ICacheProvider cacheProvider) {
        this.cacheProvider = cacheProvider;
    }

    @Override
    public Throwable process(DataInputStream input, DataOutputStream output) throws IOException {
        int operation = input.readByte();
        String name = input.readUTF();
        String valueTypeName = input.readUTF();
        String key = input.readUTF();

        // the whole request must be read, even if it can't be executed
        Class<? extends Serializable> valueType = null;
        Serializable value = null;
        try {
            valueType = Class.forName(valueTypeName).asSubclass(Serializable.class);
            if (operation == CacheProviderProxy.PUT) {
                value = (Serializable) ForkObjectInputStream.readObject(input, valueType.getClassLoader());
            }
        } catch (ClassNotFoundException | ClassCastException e) {
            if (operation == CacheProviderProxy.PUT && valueType == null) {
                input.readFully(new byte[input.readInt()]);
            }
            valueType = null;
        }

        if (operation == CacheProviderProxy.PUT) {
            if (valueType != null) {
                put(name, valueType, key, value);
            }
            output.writeBoolean(true);
        } else {
            Serializable result = valueType != null ? cacheProvider.getCache(name, valueType).get(key) : null;
            output.writeBoolean(result != null);
            if (result != null) {
                ForkObjectInputStream.sendObject(result, output);
            }
        }
        output.flush();
        return null;
    }

    private <V extends Serializable> void put(String name, Class<V> valueType, String key, Serializable value) {
        ICache<V> cache = cacheProvider.getCache(name, valueType);
        cache.put(key, valueType.cast(value));
    }
}
