package iped.app.ui.io;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.timelinegraph.IpedChartPanel;
import iped.app.timelinegraph.IpedChartsPanel;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class TimelineChartFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "timeline-chart";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        IpedChartsPanel chartOwner = (IpedChartsPanel) owner;
        IpedChartPanel chart = chartOwner.getChartPanel();
        state.addProperty("applyFilters", chartOwner.hasFiltersApplied());
        JsonArray ranges = new JsonArray();
        for (Date[] range : chart.getDefinedFilters()) {
            JsonArray values = new JsonArray();
            values.add(range[0].getTime());
            values.add(range[1].getTime());
            ranges.add(values);
        }
        state.add("ranges", ranges);
        JsonArray events = new JsonArray();
        for (String event : chart.getExcludedEvents()) events.add(event);
        state.add("excludedEvents", events);
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        return owner;
    }
}
