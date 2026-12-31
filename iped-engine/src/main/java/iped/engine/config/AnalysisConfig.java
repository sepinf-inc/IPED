package iped.engine.config;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Path;

import iped.engine.util.SaveStateThread;
import iped.utils.IOUtil;
import iped.utils.IOUtil.ExternalOpenEnum;
import iped.utils.UTF8Properties;

public class AnalysisConfig extends AbstractPropertiesConfigurable {

    private static final long serialVersionUID = 1L;

    public static final String CONFIG_FILE = "AnalysisConfig.txt"; //$NON-NLS-1$

    private boolean embedLibreOffice = true;
    private boolean embedMediaPlayer = true;
    private int searchThreads = 1;
    private boolean autoManageCols = true;
    private boolean preOpenImagesOnSleuth = false;
    private boolean openImagesCacheWarmUpEnabled = false;
    private int openImagesCacheWarmUpThreads = 255;
    private boolean copyJREToUserHome = true;

    public static final DirectoryStream.Filter<Path> filter = new Filter<Path>() {
        @Override
        public boolean accept(Path entry) throws IOException {
            return entry.endsWith(CONFIG_FILE);
        }
    };

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return filter;
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        embedLibreOffice = properties.getBooleanProperty("embedLibreOffice", embedLibreOffice);
        embedMediaPlayer = properties.getBooleanProperty("embedMediaPlayer", embedMediaPlayer);
        copyJREToUserHome = properties.getBooleanProperty("copyJREToUserHome", copyJREToUserHome);
        searchThreads = properties.getIntProperty("searchThreads", searchThreads);
        SaveStateThread.MAX_BACKUPS = properties.getIntProperty("maxBackups", SaveStateThread.MAX_BACKUPS);
        SaveStateThread.BKP_INTERVAL = properties.getLongProperty("backupInterval", SaveStateThread.BKP_INTERVAL);
        autoManageCols = properties.getBooleanProperty("autoManageCols", autoManageCols);
        preOpenImagesOnSleuth = properties.getBooleanProperty("preOpenImagesOnSleuth", preOpenImagesOnSleuth);
        openImagesCacheWarmUpEnabled = properties.getBooleanProperty("openImagesCacheWarmUpEnabled", openImagesCacheWarmUpEnabled);
        openImagesCacheWarmUpThreads = properties.getIntProperty("openImagesCacheWarmUpThreads", openImagesCacheWarmUpThreads);

        String value = properties.getProperty("openWithDoubleClick"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            value = value.trim();
            if (ExternalOpenEnum.ALWAYS.toString().equalsIgnoreCase(value))
                IOUtil.setExternalOpenConfig(ExternalOpenEnum.ALWAYS);
            else if (ExternalOpenEnum.ASK_ALWAYS.toString().equalsIgnoreCase(value))
                IOUtil.setExternalOpenConfig(ExternalOpenEnum.ASK_ALWAYS);
            else if (ExternalOpenEnum.ASK_IF_EXE.toString().equalsIgnoreCase(value))
                IOUtil.setExternalOpenConfig(ExternalOpenEnum.ASK_IF_EXE);
            else if (ExternalOpenEnum.NEVER.toString().equalsIgnoreCase(value))
                IOUtil.setExternalOpenConfig(ExternalOpenEnum.NEVER);
        }

    }

    public boolean isEmbedLibreOffice() {
        return embedLibreOffice;
    }

    /**
     * @return if MPlayer is copied to the case, for the media player of the
     *         analysis interface.
     */
    public boolean isEmbedMediaPlayer() {
        return embedMediaPlayer;
    }

    public boolean getCopyJREToUserHome() {
        return copyJREToUserHome;
    }

    public int getSearchThreads() {
        return searchThreads;
    }

    public boolean isAutoManageCols() {
        return autoManageCols;
    }

    public boolean isPreOpenImagesOnSleuth() {
        return preOpenImagesOnSleuth;
    }

    public boolean isOpenImagesCacheWarmUpEnabled() {
        return openImagesCacheWarmUpEnabled;
    }

    public int getOpenImagesCacheWarmUpThreads() {
        return openImagesCacheWarmUpThreads;
    }

}
