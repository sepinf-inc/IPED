package iped.viewers.components;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class VideoZoomTest {

    private static VideoZoom create(double pictureWidth, double pictureHeight) {
        VideoZoom zoom = new VideoZoom();
        zoom.setPicture(pictureWidth, pictureHeight);
        zoom.setPlace(800, 400);
        return zoom;
    }

    private static void assertView(double value, double centerX, double centerY, VideoZoom zoom) {
        assertEquals(value, zoom.getZoom(), 1e-9);
        assertEquals(centerX, zoom.getCenterX(), 1e-9);
        assertEquals(centerY, zoom.getCenterY(), 1e-9);
    }

    /**
     * The point under the pointer stays there.
     */
    @Test
    public void testZoom() {
        VideoZoom zoom = create(1920, 960);
        assertView(1, 0.5, 0.5, zoom);
        // A quarter of the picture from its left and top: it goes on 200 pixels from
        // the left and 100 from the top of the 800x400 seen
        zoom.zoom(2, 200, 100);
        assertView(2, 0.375, 0.375, zoom);
        assertEquals(0.25, zoom.getCenterX() + (200 - 400) / (800 * 2.0), 1e-9);
        zoom.zoom(2, 200, 100);
        assertView(4, 0.3125, 0.3125, zoom);
        // Up to 16 times
        zoom.zoom(100, 0, 0);
        assertEquals(16, zoom.getZoom(), 0);
        // Reduced, all of it is seen again
        zoom.zoom(0.001, 799, 399);
        assertView(1, 0.5, 0.5, zoom);
    }

    @Test
    public void testMove() {
        VideoZoom zoom = create(1920, 960);
        // It can't be moved while all of it is seen
        zoom.move(100, 100);
        assertView(1, 0.5, 0.5, zoom);
        zoom.zoom(4, 400, 200);
        // It goes with the mouse: 320 of its 3200 pixels to the right
        zoom.move(320, -160);
        assertView(4, 0.4, 0.6, zoom);
        // Not beyond its edges
        zoom.move(10000, -10000);
        assertView(4, 0.125, 0.875, zoom);
        zoom.reset();
        assertView(1, 0.5, 0.5, zoom);
    }

    /**
     * A picture that is not as wide as its place is at the center of it until it is.
     */
    @Test
    public void testNarrow() {
        VideoZoom zoom = create(1080, 1920);
        // 225x400 pixels of the place
        zoom.zoom(2, 0, 0);
        assertView(2, 0.5, 0.25, zoom);
        zoom.move(-100, 0);
        assertView(2, 0.5, 0.25, zoom);
        // Now 900 pixels: 50 of them can be seen at each side
        zoom.zoom(2, 400, 200);
        zoom.move(-1000, 0);
        assertView(4, 1 - 800 / 900.0 / 2, 0.25, zoom);
        // In a higher place there is nothing to move
        zoom.setPlace(1000, 1000);
        zoom.setPlace(2000, 100);
        assertEquals(0.5, zoom.getCenterX(), 1e-9);
    }

    /**
     * What is seen turns with the picture.
     */
    @Test
    public void testTurn() {
        VideoZoom zoom = create(1920, 960);
        zoom.zoom(4, 400, 200);
        zoom.move(320, 80);
        assertView(4, 0.4, 0.45, zoom);
        // Clockwise: it is seen as wide as its place, so at the center of it
        zoom.turn(1);
        assertView(4, 0.5, 0.4, zoom);
        zoom.zoom(4, 400, 200);
        zoom.move(800, 160);
        assertView(16, 0.25, 0.375, zoom);
        // What was above is at the right
        zoom.turn(1);
        assertView(16, 1 - 0.375, 0.25, zoom);
        zoom.turn(-1);
        assertView(16, 0.25, 0.375, zoom);
        zoom.turn(2);
        assertView(16, 0.75, 0.625, zoom);
    }

    @Test
    public void testNotShown() {
        VideoZoom zoom = new VideoZoom();
        zoom.zoom(2, 10, 10);
        zoom.move(10, 10);
        zoom.turn(1);
        assertView(1, 0.5, 0.5, zoom);
        zoom.setPicture(0, 0);
        assertView(1, 0.5, 0.5, zoom);
    }
}
