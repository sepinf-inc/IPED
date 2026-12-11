package iped.app.ui.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import com.google.gson.JsonObject;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public class StateCodecLoadListenerTest {
    @Test
    public void loadListenersRunInRegistrationOrderAfterSuccessfulLoad() throws IOException {
        List<String> calls = new ArrayList<>();
        StateCodec<String> codec = new StateCodec<String>() {
            @Override
            public String typeId() {
                return "test";
            }

            @Override
            public JsonObject save(String value, StateSaveContext context) {
                return new JsonObject();
            }

            @Override
            public String load(JsonObject state, StateLoadContext context) {
                calls.add("load");
                return "restored";
            }
        };
        codec.addLoadListener((value, state, context) -> calls.add("first:" + value));
        codec.addLoadListener((value, state, context) -> calls.add("second:" + value));

        assertEquals("restored", codec.loadAndNotify(new JsonObject(), null));
        assertEquals(Arrays.asList("load", "first:restored", "second:restored"), calls);
    }

    @Test
    public void failedLoadDoesNotNotifyListeners() {
        List<String> calls = new ArrayList<>();
        StateCodec<String> codec = new StateCodec<String>() {
            @Override
            public String typeId() {
                return "failing-test";
            }

            @Override
            public JsonObject save(String value, StateSaveContext context) {
                return new JsonObject();
            }

            @Override
            public String load(JsonObject state, StateLoadContext context) throws IOException {
                throw new IOException("load failed");
            }
        };
        codec.addLoadListener((value, state, context) -> calls.add("called"));

        try {
            codec.loadAndNotify(new JsonObject(), null);
            fail("Expected the load to fail");
        } catch (IOException expected) {
            assertEquals("load failed", expected.getMessage());
        }
        assertEquals(0, calls.size());
    }
}
