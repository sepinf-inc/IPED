package iped.viewers.api.io;

import java.io.IOException;

import com.google.gson.JsonObject;

@FunctionalInterface
public interface StateLoadListener<T> {
    void loaded(T value, JsonObject state, StateLoadContext context) throws IOException;
}
