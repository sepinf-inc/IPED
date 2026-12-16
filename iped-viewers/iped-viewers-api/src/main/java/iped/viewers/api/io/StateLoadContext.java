package iped.viewers.api.io;

import java.io.IOException;
import java.util.List;

import com.google.gson.JsonObject;

import iped.data.IItem;
import iped.data.IItemId;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;

/** Services available while loading a filter state. */
public interface StateLoadContext {
    IFilter filter(String id) throws IOException;

    IItemId itemId(JsonObject state, String vectorName);

    IItem reference(JsonObject state, String vectorName) throws IOException;

    IFilterer owner();

    List<IFilter> ownerFilters();
}
