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
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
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

    /**
     * Bytes of the frames kept for subitems that are held in memory. Beyond it, all
     * of them go to files: numFramesEquation may ask for thousands. Up to it, they
     * stay in memory, because files cost more (an antivirus scans each one).
     */
    static final long MAX_FRAMES_IN_MEMORY = 16 << 20;

    private long videoDuration;
    private Dimension dimension;
    private int rotation;
    private float FPS;
    private long bitRate;
    private String videoFormat, videoCodec;
    private Map<String, String> clipInfos = new HashMap<String, String>();
    private final long maxFramesInMemory;
    private List<byte[]> frames = new ArrayList<>();
    private long framesBytes;
    // Not null once the frames are in files, in framesFolder
    private List<File> frameFiles;
    private File framesFolder;
    private BufferedImage preview;
    private String previewComment;
    private boolean success, timeout;
    private long processingTime;
    private FFmpegVideo.ExtractResult extractResult;

    public VideoProcessResult() {
        this(MAX_FRAMES_IN_MEMORY);
    }

    /**
     * @param maxFramesInMemory
     *            bytes of the frames kept for subitems held in memory, see
     *            {@link #MAX_FRAMES_IN_MEMORY}.
     */
    VideoProcessResult(long maxFramesInMemory) {
        this.maxFramesInMemory = maxFramesInMemory;
    }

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
     * Keeps a frame extracted, to be added as a subitem: in memory while they are
     * small, else in a temporary folder deleted by {@link #close()}.
     *
     * @param jpeg
     *            the frame, as a JPEG image.
     */
    void addFrame(byte[] jpeg) throws IOException {
        if (frameFiles == null) {
            if (framesBytes + jpeg.length <= maxFramesInMemory) {
                frames.add(jpeg);
                framesBytes += jpeg.length;
                return;
            }
            // Too many for memory: all go to files
            framesFolder = Files.createTempDirectory("video-frames").toFile();
            frameFiles = new ArrayList<>();
            for (byte[] frame : frames) {
                writeFrame(frame);
            }
            frames = new ArrayList<>();
            framesBytes = 0;
        }
        writeFrame(jpeg);
    }

    private void writeFrame(byte[] jpeg) throws IOException {
        File file = new File(framesFolder, String.format("%05d.jpg", frameFiles.size()));
        Files.write(file.toPath(), jpeg);
        frameFiles.add(file);
    }

    /**
     * @return the number of frames kept, to be added as subitems.
     */
    public int getFrameCount() {
        return frameFiles != null ? frameFiles.size() : frames.size();
    }

    /**
     * @return the frame, as a JPEG image.
     */
    public InputStream openFrame(int index) throws IOException {
        if (frameFiles != null) {
            return new BufferedInputStream(new FileInputStream(frameFiles.get(index)));
        }
        return new ByteArrayInputStream(frames.get(index));
    }

    /**
     * @return the folder of the frames kept in files, null if they are in memory.
     *         For tests.
     */
    File getFramesFolder() {
        return framesFolder;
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
     * Releases the images kept in memory and deletes the frames kept in files.
     */
    @Override
    public void close() {
        preview = null;
        frames = new ArrayList<>();
        framesBytes = 0;
        frameFiles = null;
        if (framesFolder != null) {
            File[] files = framesFolder.listFiles();
            if (files != null) {
                for (File file : files) {
                    file.delete();
                }
            }
            framesFolder.delete();
            framesFolder = null;
        }
    }
}
