package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.TimelineListener;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class TimelineViewCodec implements StateCodec<TimelineListener.TimelineViewFilter> {
    @Override
    public String typeId() {
        return "timeline.view";
    }

    @Override
    public JsonObject save(TimelineListener.TimelineViewFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public TimelineListener.TimelineViewFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return App.get().timelineListener.new TimelineViewFilter();
    }
}
