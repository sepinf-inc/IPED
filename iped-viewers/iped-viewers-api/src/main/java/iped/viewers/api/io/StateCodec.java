package iped.viewers.api.io;

import java.io.IOException;

import com.google.gson.JsonObject;

/** Converts one stable state type to and from its JSON representation. */
public interface StateCodec<T> {
    String typeId();

    JsonObject save(T value, StateSaveContext context) throws IOException;

    T load(JsonObject state, StateLoadContext context) throws IOException;
}
