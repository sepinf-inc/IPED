package iped.viewers.mplayer;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * How an MPlayer process shows the video in the window given to it, with
 * Direct3D or with what works in the computer: the arguments to start it, and
 * what is asked to it to change that while it plays. Filters of MPlayer turn
 * and blur the pictures and remove their colors, for which it must be started
 * again, except for the colors.
 * <p>
 * It is used from the thread of the player.
 */
final class FilterOutput {

    /**
     * Width of the frames, in pixels, before they are enlarged to be shown, to
     * blur them. The image viewer blurs images about as much.
     */
    private static final int BLUR_WIDTH = 64;

    /**
     * How the picture is shown.
     *
     * @param rotation
     *            in clockwise quarter turns.
     */
    record View(int rotation, boolean gray, boolean blur) {
    }

    private final boolean windows;
    private final long windowId;
    // Sends a command that changes how the next frames are shown and, if it is
    // paused, shows the current one again. It has no prefix
    private final Consumer<String> sender;
    private View view;
    private boolean started;
    // If the colors are removed now
    private boolean gray;

    FilterOutput(boolean windows, long windowId, View view, Consumer<String> sender) {
        this.windows = windows;
        this.windowId = windowId;
        this.view = view;
        this.sender = sender;
        this.gray = view.gray();
    }

    View getView() {
        return view;
    }

    /**
     * @return the arguments of MPlayer to show the video.
     */
    List<String> getArgs() {
        List<String> args = new ArrayList<>(List.of("-wid", String.valueOf(windowId)));
        if (windows) {
            args.add("-vo");
            args.add("direct3d,gl,");
        }
        args.add("-vf");
        args.add(getFilters(view));
        return args;
    }

    static String getFilters(View view) {
        StringBuilder filters = new StringBuilder();
        switch (view.rotation()) {
            case 1:
                filters.append("rotate=1,");
                break;
            case 2:
                filters.append("flip,mirror,");
                break;
            case 3:
                filters.append("rotate=2,");
                break;
            default:
        }
        // Always there, so that the colors can be removed while it plays
        filters.append(view.gray() ? "eq2=1:1:0:0" : "eq2");
        if (view.blur()) {
            filters.append(",scale=").append(BLUR_WIDTH).append(":-2,boxblur=1:1");
        }
        return filters.toString();
    }

    /**
     * Changes how the video is shown.
     *
     * @return false if MPlayer must be started again for it.
     */
    boolean setView(View wanted) {
        if (wanted.rotation() != view.rotation() || wanted.blur() != view.blur()) {
            return false;
        }
        view = wanted;
        // Else when it starts
        if (started) {
            updateGray();
        }
        return true;
    }

    private void updateGray() {
        if (gray != view.gray()) {
            gray = view.gray();
            sender.accept("saturation " + (gray ? -100 : 0) + " 1");
        }
    }

    /**
     * MPlayer started playing.
     */
    void started() {
        started = true;
        updateGray();
    }
}
