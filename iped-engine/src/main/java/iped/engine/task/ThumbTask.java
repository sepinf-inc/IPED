package iped.engine.task;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;

import iped.cache.ICache;
import iped.data.IItem;
import iped.engine.cache.CacheProvider;
import iped.engine.cache.ThumbCacheEntry;
import iped.engine.config.CacheConfig;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.HtmlReportTaskConfig;
import iped.engine.preview.PreviewRepository;
import iped.engine.preview.PreviewRepositoryManager;
import iped.engine.util.Util;

public abstract class ThumbTask extends AbstractTask {

    public static final String THUMBS_FOLDER_NAME = "thumbs";
    public static final String HAS_THUMB = "hasThumb";

    public static final String THUMB_EXT = "jpg";

    // Maximum size of the thumbnail plus the preview of an item to be stored in the cache
    private static final int MAX_CACHED_SIZE = 4 << 20;

    private ICache<ThumbCacheEntry> thumbCache;
    private String thumbCacheKeyPrefix;

    private static final String SELECT_THUMB = "SELECT thumb FROM thumbs WHERE id=?;"; //$NON-NLS-1$
    private static final String INSERT_THUMB = "INSERT INTO thumbs(id, thumb) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET thumb=? WHERE thumb IS NULL;"; //$NON-NLS-1$

    protected File getThumbFile(IItem evidence) throws Exception {
        HtmlReportTaskConfig htmlReportConfig = ConfigurationManager.get().findObject(HtmlReportTaskConfig.class);
        boolean storeThumbsInDisk = caseData.containsReport() && htmlReportConfig.isEnabled();
        if (storeThumbsInDisk) {
            File reportSubFolder = HTMLReportTask.getReportSubFolder();
            return Util.getFileFromHash(new File(reportSubFolder, THUMBS_FOLDER_NAME), evidence.getHash(), THUMB_EXT);
        }
        return null; // it will be stored in DB
    }

    protected boolean hasThumb(IItem evidence, File thumbFile) throws Exception {
        if (evidence.getThumb() != null) {
            return true;
        }
        if (thumbFile == null) {
            Connection con = ExportFileTask.getSQLiteStorageCon(output, evidence.getHashValue().getBytes());
            try (PreparedStatement ps = con.prepareStatement(SELECT_THUMB)) {
                ps.setString(1, evidence.getHash());
                ResultSet rs = ps.executeQuery();
                if (rs.next()) {
                    byte[] thumb = rs.getBytes(1);
                    if (thumb != null) {
                        evidence.setThumb(thumb);
                        evidence.setExtraAttribute(HAS_THUMB, thumb.length > 0);
                        rs.close();
                        ps.close();
                        return true;
                    }
                }
                rs.close();
                ps.close();
            }
        } else {
            // if exists, do not need to compute again
            if (thumbFile.exists()) {
                evidence.setThumb(Files.readAllBytes(thumbFile.toPath()));
                evidence.setExtraAttribute(HAS_THUMB, thumbFile.length() != 0);
                return true;
            }
        }
        return false;
    }

    protected void saveThumb(IItem evidence, File thumbFile) throws Throwable {
        File tmp = null;
        try {
            if (evidence.getThumb() == null) {
                evidence.setThumb(new byte[0]); // zero size thumb means thumb error
            }
            if (thumbFile == null) {
                Connection con = ExportFileTask.getSQLiteStorageCon(output, evidence.getHashValue().getBytes());
                try (PreparedStatement ps = con.prepareStatement(INSERT_THUMB)) {
                    ps.setString(1, evidence.getHash());
                    ps.setBytes(2, evidence.getThumb());
                    ps.setBytes(3, evidence.getThumb());
                    ps.executeUpdate();
                    ps.close();
                }
            } else {
                if (!thumbFile.getParentFile().exists()) {
                    thumbFile.getParentFile().mkdirs();
                }
                tmp = File.createTempFile("thumb", ".tmp", thumbFile.getParentFile());
                Files.write(tmp.toPath(), evidence.getThumb());
            }

        } catch (Throwable e) {
            throw e;

        } finally {
            try {
                if (tmp != null && !tmp.renameTo(thumbFile)) {
                    tmp.delete();
                }
            } catch (Exception e) {
            }
        }
    }

    /**
     * Enables the cache of thumbnails for this task. The key prefix must identify
     * the settings that change the created thumbnails.
     */
    protected void initThumbCache(ConfigurationManager configurationManager, String cacheName, String keyPrefix) {
        CacheConfig cacheConfig = configurationManager.findObject(CacheConfig.class);
        thumbCache = CacheProvider.getInstance(cacheConfig).getCache(cacheName, ThumbCacheEntry.class);
        thumbCacheKeyPrefix = keyPrefix + ":";
    }

    protected ThumbCacheEntry getCachedThumb(IItem evidence) {
        return thumbCache == null ? null : thumbCache.get(thumbCacheKeyPrefix + evidence.getHash());
    }

    protected void cacheThumb(IItem evidence, ThumbCacheEntry entry) {
        // very large previews are not cached, they are created again if needed
        if (thumbCache != null && entry.size() > 0 && entry.size() <= MAX_CACHED_SIZE) {
            thumbCache.put(thumbCacheKeyPrefix + evidence.getHash(), entry);
        }
    }

    /**
     * Sets and stores in the case the thumbnail, the preview, the extra attributes
     * and the metadata of a cached result.
     */
    protected void applyCachedThumb(IItem evidence, ThumbCacheEntry entry) throws Throwable {
        if (entry.preview != null) {
            PreviewRepository previewRepo = PreviewRepositoryManager.get(output);
            if (!previewRepo.previewExists(evidence)) {
                previewRepo.storeRawPreview(evidence, new ByteArrayInputStream(entry.preview));
            }
            evidence.setHasPreview(true);
            evidence.setPreviewExt(entry.previewExt);
        }
        for (Map.Entry<String, String> attr : entry.extraAttributes.entrySet()) {
            evidence.setExtraAttribute(attr.getKey(), attr.getValue());
        }
        for (Map.Entry<String, String[]> meta : entry.metadata.entrySet()) {
            evidence.getMetadata().remove(meta.getKey());
            for (String value : meta.getValue()) {
                evidence.getMetadata().add(meta.getKey(), value);
            }
        }
        if (entry.thumb != null) {
            evidence.setThumb(entry.thumb);
            saveThumb(evidence, getThumbFile(evidence));
        }
    }

    /**
     * Reads the preview stored in the case for the item, to be cached.
     */
    protected byte[] readPreview(IItem evidence) throws Exception {
        try (InputStream is = PreviewRepositoryManager.get(output).readPreview(evidence, false)) {
            return is.readAllBytes();
        }
    }

    protected boolean updateHasThumb(IItem evidence) {
        boolean hasThumb = evidence.getThumb() != null && evidence.getThumb().length > 0;
        evidence.setExtraAttribute(HAS_THUMB, hasThumb);
        return hasThumb;
    }
}
