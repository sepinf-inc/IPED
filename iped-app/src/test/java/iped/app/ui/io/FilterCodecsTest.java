package iped.app.ui.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.google.gson.JsonObject;

import iped.app.ui.filters.EqualsFilter;
import iped.app.ui.filters.StartsWithFilter;
import iped.app.ui.TableHeaderFilterManager;
import iped.geo.impl.GeoBoundsFilter;
import iped.geo.impl.GeoRadiusFilter;

public class FilterCodecsTest {

    @Test
    public void roundTripsStableGeoAndValueTypes() throws Exception {
        GeoRadiusFilter radius = new GeoRadiusFilter(-24.8, 124.8, 3124604.0);
        radius.setEnabled(false);
        JsonObject radiusState = FilterCodecs.save(radius, null);
        assertEquals("geo.radius", radiusState.get("type").getAsString());
        GeoRadiusFilter restoredRadius = (GeoRadiusFilter) FilterCodecs.load(radiusState, null);
        assertEquals(radius.getLatitude(), restoredRadius.getLatitude(), 0.0);
        assertEquals(radius.getLongitude(), restoredRadius.getLongitude(), 0.0);
        assertEquals(radius.getRadiusMeters(), restoredRadius.getRadiusMeters(), 0.0);
        assertEquals(radius.isEnabled(), restoredRadius.isEnabled());

        GeoBoundsFilter bounds = new GeoBoundsFilter(-20, 100, -10, 110);
        JsonObject boundsState = FilterCodecs.save(bounds, null);
        assertEquals("geo.bounds", boundsState.get("type").getAsString());
        assertTrue(FilterCodecs.load(boundsState, null) instanceof GeoBoundsFilter);

        EqualsFilter equals = new EqualsFilter("name", "photo");
        JsonObject equalsState = FilterCodecs.save(equals, null);
        assertEquals("value.equals", equalsState.get("type").getAsString());
        EqualsFilter restoredEquals = (EqualsFilter) FilterCodecs.load(equalsState, null);
        assertEquals(equals.getField(), restoredEquals.getField());
        assertEquals(equals.getValue(), restoredEquals.getValue());

        StartsWithFilter prefix = new StartsWithFilter("name", "pho");
        JsonObject prefixState = FilterCodecs.save(prefix, null);
        assertEquals("value.starts-with", prefixState.get("type").getAsString());
        assertTrue(FilterCodecs.load(prefixState, null) instanceof StartsWithFilter);
    }

    @Test
    public void tableHeaderOwnerKeepsItsStableId() throws Exception {
        assertEquals("table-header", FiltererCodecs.id(TableHeaderFilterManager.get()));
        JsonObject state = FiltererCodecs.save(TableHeaderFilterManager.get(),
                new SaveContext(new FilterStateIO.Encoder()));
        assertTrue(state.has("fields"));
        assertTrue(state.has("selectedValues"));
    }
}
