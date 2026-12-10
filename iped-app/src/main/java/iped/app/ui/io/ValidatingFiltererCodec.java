package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.viewers.api.IFilterer;

/** Optional validation before a filterer's saved state is applied. */
interface ValidatingFiltererCodec {
    void validate(IFilterer owner, JsonObject state) throws IOException;
}
