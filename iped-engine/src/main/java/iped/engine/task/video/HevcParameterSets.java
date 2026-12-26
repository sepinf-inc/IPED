package iped.engine.task.video;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads the picture parameter sets of an HEVC video from its extradata: an
 * HEVCDecoderConfigurationRecord (MP4, Matroska) or NAL units after start codes
 * (MPEG-TS and raw streams, extracted by the demuxer).
 */
final class HevcParameterSets {

    private static final int PPS_NUT = 34;

    private HevcParameterSets() {
    }

    /**
     * @return if all the picture parameter sets read enable wavefront parallel
     *         processing without tiles, the only pictures that the slice threads of
     *         the FFmpeg decoder decode in parallel; null if none can be read.
     */
    static Boolean hasWavefronts(byte[] extradata) {
        Boolean result = null;
        for (byte[] nal : getNalUnits(extradata)) {
            if (nal.length < 3 || ((nal[0] >> 1) & 0x3F) != PPS_NUT) {
                continue;
            }
            Boolean wavefronts;
            try {
                wavefronts = readWavefronts(unescape(nal, 2));
            } catch (RuntimeException e) {
                // Truncated or invalid
                continue;
            }
            if (!wavefronts) {
                return false;
            }
            result = true;
        }
        return result;
    }

    private static List<byte[]> getNalUnits(byte[] data) {
        List<byte[]> nals = new ArrayList<>();
        if (data == null || data.length < 4) {
            return nals;
        }
        if (data[0] != 0 || data[1] != 0 || data[2] > 1) {
            // HEVCDecoderConfigurationRecord: arrays of NAL units of the same type,
            // after a header of 22 bytes and their count
            if (data.length < 23) {
                return nals;
            }
            int pos = 23;
            for (int i = 0, arrays = data[22] & 0xFF; i < arrays && pos + 3 <= data.length; i++) {
                int count = ((data[pos + 1] & 0xFF) << 8) | (data[pos + 2] & 0xFF);
                pos += 3;
                for (int j = 0; j < count && pos + 2 <= data.length; j++) {
                    int length = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
                    pos += 2;
                    if (pos + length > data.length) {
                        return nals;
                    }
                    nals.add(Arrays.copyOfRange(data, pos, pos + length));
                    pos += length;
                }
            }
            return nals;
        }
        // Start codes 00 00 01, the zeros before them not included
        int start = -1;
        for (int i = 0; i + 2 < data.length; i++) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                if (start >= 0) {
                    int end = i;
                    while (end > start && data[end - 1] == 0) {
                        end--;
                    }
                    nals.add(Arrays.copyOfRange(data, start, end));
                }
                start = i + 3;
                i += 2;
            }
        }
        if (start >= 0 && start < data.length) {
            nals.add(Arrays.copyOfRange(data, start, data.length));
        }
        return nals;
    }

    /**
     * @return the payload of a NAL unit after its header, without the emulation
     *         prevention bytes.
     */
    private static byte[] unescape(byte[] nal, int headerLength) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(nal.length);
        int zeros = 0;
        for (int i = headerLength; i < nal.length; i++) {
            int b = nal[i] & 0xFF;
            if (zeros >= 2 && b == 3) {
                zeros = 0;
                continue;
            }
            zeros = b == 0 ? zeros + 1 : 0;
            out.write(b);
        }
        return out.toByteArray();
    }

    /**
     * Reads a picture parameter set (H.265 7.3.2.3.1) up to its flags of tiles and
     * wavefronts.
     */
    private static boolean readWavefronts(byte[] rbsp) {
        BitReader in = new BitReader(rbsp);
        in.ue(); // pps_pic_parameter_set_id
        in.ue(); // pps_seq_parameter_set_id
        in.bits(1); // dependent_slice_segments_enabled_flag
        in.bits(1); // output_flag_present_flag
        in.bits(3); // num_extra_slice_header_bits
        in.bits(1); // sign_data_hiding_enabled_flag
        in.bits(1); // cabac_init_present_flag
        in.ue(); // num_ref_idx_l0_default_active_minus1
        in.ue(); // num_ref_idx_l1_default_active_minus1
        in.se(); // init_qp_minus26
        in.bits(1); // constrained_intra_pred_flag
        in.bits(1); // transform_skip_enabled_flag
        if (in.bits(1) != 0) { // cu_qp_delta_enabled_flag
            in.ue(); // diff_cu_qp_delta_depth
        }
        in.se(); // pps_cb_qp_offset
        in.se(); // pps_cr_qp_offset
        in.bits(1); // pps_slice_chroma_qp_offsets_present_flag
        in.bits(1); // weighted_pred_flag
        in.bits(1); // weighted_bipred_flag
        in.bits(1); // transquant_bypass_enabled_flag
        boolean tiles = in.bits(1) != 0;
        boolean wavefronts = in.bits(1) != 0;
        return wavefronts && !tiles;
    }

    private static final class BitReader {

        private final byte[] data;
        private int pos;

        BitReader(byte[] data) {
            this.data = data;
        }

        int bits(int n) {
            int value = 0;
            for (int i = 0; i < n; i++) {
                if (pos >= data.length * 8) {
                    throw new IndexOutOfBoundsException("End of the parameter set");
                }
                value = (value << 1) | ((data[pos >> 3] >> (7 - (pos & 7))) & 1);
                pos++;
            }
            return value;
        }

        /**
         * @return an unsigned Exp-Golomb code.
         */
        long ue() {
            int zeros = 0;
            while (bits(1) == 0) {
                if (++zeros > 31) {
                    throw new IllegalArgumentException("Invalid Exp-Golomb code");
                }
            }
            return (1L << zeros) - 1 + bits(zeros);
        }

        /**
         * @return a signed Exp-Golomb code.
         */
        long se() {
            long code = ue();
            return (code & 1) != 0 ? (code + 1) / 2 : -(code / 2);
        }
    }
}
