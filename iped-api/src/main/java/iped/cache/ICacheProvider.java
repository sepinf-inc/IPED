package iped.cache;

import java.io.Serializable;

/**
 * Provides caches of results of expensive computations, like OCR or audio
 * transcription. How and where the values are stored (memory, disk, a remote
 * server) is defined by the implementation and by the user configuration.
 */
public interface ICacheProvider {

    /**
     * Returns the cache with the given name, creating it if it does not exist.
     *
     * @param name
     *            unique name of the cache
     * @param valueType
     *            class of the cached values
     */
    <V extends Serializable> ICache<V> getCache(String name, Class<V> valueType);

}
