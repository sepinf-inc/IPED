package iped.app.ui.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;

import org.junit.Test;

import com.google.gson.JsonObject;

import iped.app.ui.filters.EqualsFilter;
import iped.app.ui.filters.StartsWithFilter;
import iped.app.ui.TableHeaderFilterManager;
import iped.app.ui.FilterManager;
import iped.geo.impl.GeoBoundsFilter;
import iped.geo.impl.GeoRadiusFilter;

public class FilterStateRegistryTest {

    @Test
    public void roundTripsStableGeoAndValueTypes() throws Exception {
        FilterStateRegistry registry = FilterManager.createFilterStateRegistry();
        GeoRadiusFilter radius = new GeoRadiusFilter(-24.8, 124.8, 3124604.0);
        radius.setEnabled(false);
        JsonObject radiusState = registry.save(radius, null);
        assertEquals("geo.radius", radiusState.get("type").getAsString());
        GeoRadiusFilter restoredRadius = (GeoRadiusFilter) registry.load(radiusState, null);
        assertEquals(radius.getLatitude(), restoredRadius.getLatitude(), 0.0);
        assertEquals(radius.getLongitude(), restoredRadius.getLongitude(), 0.0);
        assertEquals(radius.getRadiusMeters(), restoredRadius.getRadiusMeters(), 0.0);
        assertEquals(radius.isEnabled(), restoredRadius.isEnabled());

        GeoBoundsFilter bounds = new GeoBoundsFilter(-20, 100, -10, 110);
        JsonObject boundsState = registry.save(bounds, null);
        assertEquals("geo.bounds", boundsState.get("type").getAsString());
        assertTrue(registry.load(boundsState, null) instanceof GeoBoundsFilter);

        EqualsFilter equals = new EqualsFilter("name", "photo");
        JsonObject equalsState = registry.save(equals, null);
        assertEquals("value.equals", equalsState.get("type").getAsString());
        EqualsFilter restoredEquals = (EqualsFilter) registry.load(equalsState, null);
        assertEquals(equals.getField(), restoredEquals.getField());
        assertEquals(equals.getValue(), restoredEquals.getValue());

        StartsWithFilter prefix = new StartsWithFilter("name", "pho");
        JsonObject prefixState = registry.save(prefix, null);
        assertEquals("value.starts-with", prefixState.get("type").getAsString());
        assertTrue(registry.load(prefixState, null) instanceof StartsWithFilter);
    }

    @Test
    public void tableHeaderOwnerKeepsItsStableId() throws Exception {
        assertEquals("table-header", FiltererCodecs.id(TableHeaderFilterManager.get()));
        JsonObject state = FiltererCodecs.save(TableHeaderFilterManager.get(),
                new SaveContext(new FilterStateIO.Encoder(FilterManager.createFilterStateRegistry())));
        assertTrue(state.has("fields"));
        assertTrue(state.has("selectedValues"));
    }

    @Test
    public void registrationsBelongToEachRegistryInstance() throws Exception {
        FilterStateRegistry registered = new FilterStateRegistry();
        registered.register(EqualsFilter.class, new EqualsCodec());
        FilterStateRegistry empty = new FilterStateRegistry();
        EqualsFilter filter = new EqualsFilter("name", "photo");

        assertEquals("value.equals", registered.save(filter, null).get("type").getAsString());
        try {
            empty.save(filter, null);
            fail("The second registry should have no codecs");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("no JSON codec"));
        }
    }
}
