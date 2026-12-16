package iped.geo.impl.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.geo.impl.GeoBoundsFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

import static iped.geo.impl.io.GeoCodecValues.number;

public final class GeoBoundsCodec implements StateCodec<GeoBoundsFilter> {
    @Override
    public String typeId() {
        return "geo.bounds";
    }

    @Override
    public JsonObject save(GeoBoundsFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("minLatitude", filter.getMinLatitude());
        state.addProperty("minLongitude", filter.getMinLongitude());
        state.addProperty("maxLatitude", filter.getMaxLatitude());
        state.addProperty("maxLongitude", filter.getMaxLongitude());
        return state;
    }

    @Override
    public GeoBoundsFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return new GeoBoundsFilter(number(state, "minLatitude"), number(state, "minLongitude"),
                number(state, "maxLatitude"), number(state, "maxLongitude"));
    }
}
