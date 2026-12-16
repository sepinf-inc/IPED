package iped.geo.impl.io;

import java.io.IOException;

import com.google.gson.JsonObject;

final class GeoCodecValues {
    private GeoCodecValues() {
    }

    static double number(JsonObject state, String name) throws IOException {
        try {
            return state.get(name).getAsDouble();
        } catch (RuntimeException e) {
            throw new IOException("Missing or invalid '" + name + "' in filter state", e);
        }
    }
}
