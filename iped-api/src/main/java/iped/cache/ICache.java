package iped.cache;

/**
 * A cache of values identified by string keys. It is only an optimization: a
 * stored value may not be found later and failures of the underlying storage
 * are not propagated.
 */
public interface ICache<V> {

    /**
     * Returns the value stored with the key or null if it is not in the cache.
     */
    V get(String key);

    void put(String key, V value);

}
