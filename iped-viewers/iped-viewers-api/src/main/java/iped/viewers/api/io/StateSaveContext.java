package iped.viewers.api.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.viewers.api.IFilter;
import iped.viewers.api.IItemRef;

/** Services available while saving a filter state. */
public interface StateSaveContext {
    String filterId(IFilter filter) throws IOException;

    void itemReference(JsonObject state, IItemRef reference, String vectorName) throws IOException;
}
