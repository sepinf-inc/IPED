package iped.viewers.mplayer;

/**
 * How the colors of a video are coded, with the numbers of ITU-T H.273, which
 * all the formats use.
 *
 * @param primaries
 *            the colors of its red, green and blue.
 * @param transfer
 *            the curve of its brightness, which tells the HDR videos.
 * @param matrix
 *            how it was converted from RGB to YUV.
 * @param range
 *            0 if black is 16 and white is 235, as usual in videos, 1 if they
 *            are 0 and 255, or -1 if it is not known.
 */
record VideoColors(int primaries, int transfer, int matrix, int range) {

    static final int UNSPECIFIED = 2;

    // Transfer characteristics of HDR videos: PQ (HDR10, HDR10+, Dolby Vision) and
    // HLG (e.g. of iPhones and TV)
    static final int PQ = 16;
    static final int HLG = 18;

    // Matrix coefficients
    static final int BT709 = 1;
    static final int FCC = 4;
    static final int BT601 = 6;
    static final int SMPTE240M = 7;
    static final int BT2020 = 9;

    static final int FULL = 1;
    static final int LIMITED = 0;

    static final VideoColors UNKNOWN = new VideoColors(UNSPECIFIED, UNSPECIFIED, UNSPECIFIED, -1);

    /**
     * @param codec
     *            name of the decoder of MPlayer.
     * @return what is known of the pictures of a decoder, whatever the file tells:
     *         those of JPEG, and of some others, have all the values from 0 to 255.
     */
    static VideoColors ofCodec(String codec) {
        switch (codec) {
            case "ffmjpeg":
            case "ffmjpegb":
            case "ffmxpeg":
            case "ffsp5x":
            case "ffamv":
            case "ffthp":
            case "ijpg":
                return new VideoColors(UNSPECIFIED, UNSPECIFIED, BT601, FULL);
            case "fffraps":
                return new VideoColors(UNSPECIFIED, UNSPECIFIED, BT709, FULL);
            case "ffsvq3":
            case "ffroqvideo":
            case "ffmdec":
            case "ffimm4":
                return new VideoColors(UNSPECIFIED, UNSPECIFIED, UNSPECIFIED, FULL);
            default:
                return UNKNOWN;
        }
    }

    /**
     * @param codec
     *            name of the decoder of MPlayer.
     * @return if its pictures are YUV, even if they must be converted to be shown:
     *         just the order of their values changes, not the colors.
     */
    static boolean isYuv(String codec) {
        return codec.startsWith("raw") && !codec.startsWith("rawrgb") && !codec.startsWith("rawbgr");
    }

    /**
     * @param codec
     *            name of the decoder of MPlayer.
     * @return these colors, with what is not known in them as usual in gray
     *         pictures: they have all the values, but in the formats made just for
     *         videos.
     */
    VideoColors ofGray(String codec) {
        boolean video = codec.contains("h264") || codec.contains("hevc") || codec.contains("av1");
        return or(new VideoColors(UNSPECIFIED, UNSPECIFIED, UNSPECIFIED, video ? LIMITED : FULL));
    }

    boolean isHdr() {
        return transfer == PQ || transfer == HLG;
    }

    /**
     * @return these colors, with what is not known in them taken from others.
     */
    VideoColors or(VideoColors other) {
        return new VideoColors(isKnown(primaries) ? primaries : other.primaries,
                isKnown(transfer) ? transfer : other.transfer, isKnown(matrix) ? matrix : other.matrix,
                range >= 0 ? range : other.range);
    }

    private static boolean isKnown(int code) {
        // 0 and 3 are reserved. A matrix 0 is RGB, which is not given as YUV
        return code != 0 && code != UNSPECIFIED && code != 3;
    }

    /**
     * @return these colors, with what is not known in them as usual in videos of a
     *         size: most files do not tell it.
     */
    VideoColors complete(int width, int height) {
        int usual = isHdr() || primaries == BT2020 ? BT2020 : width >= 1280 || height > 576 ? BT709 : BT601;
        return or(new VideoColors(usual, UNSPECIFIED, usual, LIMITED));
    }
}
