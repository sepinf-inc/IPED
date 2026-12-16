package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.ComboFilterer;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class ChatsSelectedMessagesCodec implements StateCodec<ComboFilterer.ChatsSelMessagesFilter> {
    @Override
    public String typeId() {
        return "chats.selected-messages";
    }

    @Override
    public JsonObject save(ComboFilterer.ChatsSelMessagesFilter filter, StateSaveContext ctx) throws IOException {
        return new JsonObject();
    }

    @Override
    public ComboFilterer.ChatsSelMessagesFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return App.get().getFilterManager().getComboFilterer().new ChatsSelMessagesFilter();
    }
}
