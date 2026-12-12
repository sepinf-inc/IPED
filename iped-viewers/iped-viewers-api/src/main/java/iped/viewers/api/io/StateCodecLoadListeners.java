package iped.viewers.api.io;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonObject;

final class StateCodecLoadListeners {
    private static final Map<StateCodec<?>, List<StateLoadListener<?>>> LISTENERS = new IdentityHashMap<>();

    private StateCodecLoadListeners() {
    }

    static synchronized <T> void add(StateCodec<T> codec, StateLoadListener<T> listener) {
        LISTENERS.computeIfAbsent(codec, unused -> new ArrayList<>()).add(Objects.requireNonNull(listener));
    }

    @SuppressWarnings("unchecked")
    static <T> void notify(StateCodec<T> codec, T value, JsonObject state, StateLoadContext context) throws IOException {
        List<StateLoadListener<?>> listeners;
        synchronized (StateCodecLoadListeners.class) {
            listeners = LISTENERS.get(codec);
            if (listeners == null) {
                return;
            }
            listeners = new ArrayList<>(listeners);
        }
        for (StateLoadListener<?> listener : listeners) {
            ((StateLoadListener<T>) listener).loaded(value, state, context);
        }
    }
}
