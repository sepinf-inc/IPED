package iped.geo.impl.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.geo.impl.GeoRadiusFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

import static iped.geo.impl.io.GeoCodecValues.number;

public final class GeoRadiusCodec implements StateCodec<GeoRadiusFilter> {
    @Override
    public String typeId() {
        return "geo.radius";
    }

    @Override
    public JsonObject save(GeoRadiusFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("latitude", filter.getLatitude());
        state.addProperty("longitude", filter.getLongitude());
        state.addProperty("radiusMeters", filter.getRadiusMeters());
        state.addProperty("enabled", filter.isEnabled());
        return state;
    }

    @Override
    public GeoRadiusFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        GeoRadiusFilter filter = new GeoRadiusFilter(number(state, "latitude"), number(state, "longitude"),
                number(state, "radiusMeters"));
        filter.setEnabled(state.get("enabled").getAsBoolean());
        return filter;
    }
}
