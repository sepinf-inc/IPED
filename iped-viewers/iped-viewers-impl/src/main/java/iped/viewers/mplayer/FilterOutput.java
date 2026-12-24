package iped.viewers.mplayer;

import java.util.ArrayList;
import java.util.List;

import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Shows the video with Direct3D, or with what works in the computer, where
 * {@link OpenGlOutput} does not, e.g. in virtual machines. Filters of MPlayer
 * turn and blur the pictures and remove their colors, for which it must be
 * started again, except for the colors. The pictures can't be enlarged.
 */
final class FilterOutput extends VideoOutput {

    /**
     * Width of the frames, in pixels, before they are enlarged to be shown, to
     * blur them. The image viewer blurs images about as much.
     */
    private static final int BLUR_WIDTH = 64;

    static final String BLUR = "scale=" + BLUR_WIDTH + ":-2,boxblur=1:1";

    private final boolean windows;
    private boolean started;
    // If the colors are removed now
    private boolean gray;

    FilterOutput(boolean windows, long windowId, View view, Picture picture, VideoColors colors, Player player) {
        super(windowId, view, picture, colors, player);
        this.windows = windows;
        this.gray = view.gray();
    }

    @Override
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
            filters.append(',').append(BLUR);
        }
        return filters.toString();
    }

    @Override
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
            player.sendAndShowAgain("saturation " + (gray ? -100 : 0) + " 1");
        }
    }

    @Override
    void started() {
        started = true;
        updateGray();
    }

    @Override
    void configured() {
        if (view.rotation() % 2 != 0) {
            // It was turned by the filter
            picture = new Picture(picture.height(), picture.width(), 1 / picture.shape(), picture.bits(),
                    picture.flipped());
        }
    }
}
