package iped.viewers.api.io;

import java.io.IOException;

import com.google.gson.JsonObject;

/** Converts one stable state type to and from its JSON representation. */
public interface StateCodec<T> {
    String typeId();

    JsonObject save(T value, StateSaveContext context) throws IOException;

    T load(JsonObject state, StateLoadContext context) throws IOException;

    /** Registers a callback for a successfully loaded value. Callbacks run in registration order. */
    default void addLoadListener(StateLoadListener<T> listener) {
        StateCodecLoadListeners.add(this, listener);
    }

    /** Loads the value and runs its listeners before returning it. */
    default T loadAndNotify(JsonObject state, StateLoadContext context) throws IOException {
        T value = load(state, context);
        StateCodecLoadListeners.notify(this, value, state, context);
        return value;
    }
}
