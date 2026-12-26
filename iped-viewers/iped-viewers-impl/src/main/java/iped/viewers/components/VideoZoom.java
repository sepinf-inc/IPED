package iped.viewers.components;

/**
 * Which part of a video is seen in the place where it is shown, as big as it
 * fits: it can be enlarged and moved. The player draws it, here it is just
 * found.
 */
final class VideoZoom {

    static final double MAX_ZOOM = 16;

    private double zoom = 1;
    // Point of the picture at the center of its place, from 0 to 1
    private double centerX = 0.5;
    private double centerY = 0.5;
    // Width divided by height of the picture, as it is shown
    private double shape = 16 / 9.0;
    // Size of its place, 0 if it is not known
    private double width;
    private double height;

    double getZoom() {
        return zoom;
    }

    double getCenterX() {
        return centerX;
    }

    double getCenterY() {
        return centerY;
    }

    /**
     * @return the same one, not changed anymore.
     */
    VideoZoom copy() {
        VideoZoom copy = new VideoZoom();
        copy.zoom = zoom;
        copy.centerX = centerX;
        copy.centerY = centerY;
        copy.shape = shape;
        copy.width = width;
        copy.height = height;
        return copy;
    }

    /**
     * Sets the size of the picture, as it is shown.
     */
    void setPicture(double pictureWidth, double pictureHeight) {
        if (pictureWidth > 0 && pictureHeight > 0) {
            shape = pictureWidth / pictureHeight;
            limit();
        }
    }

    /**
     * Sets the size of the place where it is shown.
     */
    void setPlace(double placeWidth, double placeHeight) {
        width = placeWidth;
        height = placeHeight;
        limit();
    }

    /**
     * Shows all the picture.
     */
    void reset() {
        zoom = 1;
        centerX = 0.5;
        centerY = 0.5;
    }

    /**
     * Turns the picture, and what is seen of it.
     *
     * @param quarterTurns
     *            clockwise.
     */
    void turn(int quarterTurns) {
        for (int i = Math.floorMod(quarterTurns, 4); i > 0; i--) {
            double x = centerX;
            centerX = 1 - centerY;
            centerY = x;
            shape = 1 / shape;
        }
        limit();
    }

    /**
     * Enlarges the picture, or reduces it, keeping where it is the point of it that
     * is at a point of its place.
     */
    void zoom(double factor, double x, double y) {
        if (width <= 0 || height <= 0) {
            return;
        }
        double pointX = clamp(centerX + (x - width / 2) / getPictureWidth(), 0, 1);
        double pointY = clamp(centerY + (y - height / 2) / getPictureHeight(), 0, 1);
        double old = zoom;
        zoom = clamp(zoom * factor, 1, MAX_ZOOM);
        centerX = pointX + (centerX - pointX) * old / zoom;
        centerY = pointY + (centerY - pointY) * old / zoom;
        limit();
    }

    /**
     * Moves the picture in its place.
     */
    void move(double x, double y) {
        if (width <= 0 || height <= 0) {
            return;
        }
        centerX -= x / getPictureWidth();
        centerY -= y / getPictureHeight();
        limit();
    }

    /**
     * @return its width as it is drawn, more than that of its place if just a part
     *         is seen.
     */
    private double getPictureWidth() {
        return Math.min(width, height * shape) * zoom;
    }

    private double getPictureHeight() {
        return getPictureWidth() / shape;
    }

    /**
     * Nothing out of the picture is seen if there is more of it to be seen.
     */
    private void limit() {
        if (width > 0 && height > 0) {
            centerX = limit(centerX, width / getPictureWidth());
            centerY = limit(centerY, height / getPictureHeight());
        }
    }

    /**
     * @param part
     *            of the picture that fits in its place, 1 being all of it.
     */
    private static double limit(double center, double part) {
        return part >= 1 ? 0.5 : clamp(center, part / 2, 1 - part / 2);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
