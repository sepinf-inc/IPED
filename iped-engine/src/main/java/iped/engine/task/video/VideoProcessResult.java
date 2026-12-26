/*
 * Copyright 2015-2015, Wladimir Leite
 * 
 * This file is part of Indexador e Processador de Evidencias Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.engine.task.video;

import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.Closeable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Classe de armazenamento de dados do resultado de saída do processo de geração
 * de imagens com cenas extraídas de vídeos.
 *
 * @author Wladimir Leite
 */
public class VideoProcessResult implements Closeable {

    private long videoDuration;
    private Dimension dimension;
    private int rotation;
    private float FPS;
    private long bitRate;
    private String videoFormat, videoCodec;
    private Map<String, String> clipInfos = new HashMap<String, String>();
    private List<byte[]> frames = new ArrayList<>();
    private BufferedImage preview;
    private String previewComment;
    private byte[] previewJpeg;
    private boolean success, timeout;
    private long processingTime;
    private FFmpegVideo.ExtractResult extractResult;

    public long getVideoDuration() {
        return videoDuration;
    }

    public void setVideoDuration(long videoDuration) {
        this.videoDuration = videoDuration;
    }

    public long getProcessingTime() {
        return processingTime;
    }

    public void setProcessingTime(long processingTime) {
        this.processingTime = processingTime;
    }

    public Dimension getDimension() {
        return dimension;
    }

    public void setDimension(Dimension dimension) {
        this.dimension = dimension;
    }

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public boolean isTimeout() {
        return timeout;
    }

    public void setTimeout(boolean timeout) {
        this.timeout = timeout;
    }

    public int getRotation() {
        return rotation;
    }

    public void setRotation(int rotation) {
        this.rotation = rotation;
    }

    public Map<String, String> getClipInfos() {
        return this.clipInfos;
    }

    /**
     * @param frames
     *            the frames extracted, as JPEG images, kept only when they are
     *            needed as subitems.
     */
    public void setFrames(List<byte[]> frames) {
        this.frames = frames;
    }

    public List<byte[]> getFrames() {
        return this.frames;
    }

    /**
     * @param preview
     *            the image with the frames of the video, as it was written to the
     *            preview file, before its compression.
     * @param comment
     *            the comment written in the preview file with it.
     */
    public void setPreview(BufferedImage preview, String comment) {
        this.preview = preview;
        this.previewComment = comment;
    }

    public BufferedImage getPreview() {
        return preview;
    }

    public String getPreviewComment() {
        return previewComment;
    }

    /**
     * @return the preview as a JPEG file with its comment, when the output it was
     *         made for had no file to write it to, else null.
     */
    public byte[] getPreviewJpeg() {
        return previewJpeg;
    }

    void setPreviewJpeg(byte[] previewJpeg) {
        this.previewJpeg = previewJpeg;
    }

    /**
     * @return what the extraction of the frames did, null if it was not done.
     */
    FFmpegVideo.ExtractResult getExtractResult() {
        return extractResult;
    }

    void setExtractResult(FFmpegVideo.ExtractResult extractResult) {
        this.extractResult = extractResult;
    }

    public float getFPS() {
        return FPS;
    }

    public void setFPS(float fPS) {
        FPS = fPS;
    }

    public long getBitRate() {
        return bitRate;
    }

    public void setBitRate(long bitRate) {
        this.bitRate = bitRate;
    }

    public String getVideoCodec() {
        return videoCodec;
    }

    public void setVideoCodec(String videoCodec) {
        this.videoCodec = videoCodec;
    }

    public String getVideoFormat() {
        return videoFormat;
    }

    public void setVideoFormat(String videoFormat) {
        this.videoFormat = videoFormat;
    }

    /**
     * Releases the images kept in memory.
     */
    @Override
    public void close() {
        frames = new ArrayList<>();
        preview = null;
        previewJpeg = null;
    }
}
