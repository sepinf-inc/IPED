package iped.engine.config;

import java.util.ArrayList;

import iped.utils.UTF8Properties;

public class IndexTaskConfig extends AbstractTaskPropertiesConfig {

    private static final long serialVersionUID = 1L;

    private static final String ENABLE_PARAM = "indexFileContents";
    private static final String CONFIG_FILE = "IndexTaskConfig.txt";

    private boolean indexUnallocated = false;
    private boolean convertCharsToLowerCase = false;
    private boolean convertCharsToAscii = false;
    private boolean filterNonLatinChars = false;
    private boolean useNIOFSDirectory = false;
    private boolean forceMerge = false;
    private int textSplitSize = 10485760;
    private int textOverlapSize = 10000;
    private boolean storeTermVectors = true;
    private int maxTokenLength = 255;
    private int[] extraCharsToIndexArray;
    private int commitIntervalSeconds = 1800;

    @Override
    public String getTaskEnableProperty() {
        return ENABLE_PARAM;
    }

    @Override
    public String getTaskConfigFileName() {
        return CONFIG_FILE;
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        indexUnallocated = properties.getBooleanProperty("indexUnallocated", indexUnallocated);

        String value = properties.getProperty("extraCharsToIndex");
        if (value != null) {
            extraCharsToIndexArray = convertExtraCharsToIndex(value.trim());
        }

        convertCharsToLowerCase = properties.getBooleanProperty("convertCharsToLowerCase", convertCharsToLowerCase);
        storeTermVectors = properties.getBooleanProperty("storeTermVectors", storeTermVectors);
        maxTokenLength = properties.getIntProperty("maxTokenLength", maxTokenLength);
        filterNonLatinChars = properties.getBooleanProperty("filterNonLatinChars", filterNonLatinChars);
        convertCharsToAscii = properties.getBooleanProperty("convertCharsToAscii", convertCharsToAscii);
        textSplitSize = properties.getIntProperty("textSplitSize", textSplitSize);
        useNIOFSDirectory = properties.getBooleanProperty("useNIOFSDirectory", useNIOFSDirectory);
        forceMerge = properties.getBooleanProperty("forceMerge", forceMerge);
        commitIntervalSeconds = properties.getIntProperty("commitIntervalSeconds", commitIntervalSeconds);
    }

    private int[] convertExtraCharsToIndex(String chars) {

        ArrayList<Integer> codePoints = new ArrayList<Integer>();
        // code points, not chars, so supplementary characters can be configured too
        chars.codePoints().filter(c -> c != ' ').forEach(codePoints::add);

        int[] extraCodePoints = null;
        if (codePoints.size() > 0) {
            extraCodePoints = new int[codePoints.size()];
            for (int i = 0; i < extraCodePoints.length; i++) {
                extraCodePoints[i] = codePoints.get(i);
            }
        }
        return extraCodePoints;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    public boolean isIndexFileContents() {
        return super.enabledProp.isEnabled();
    }

    public boolean isIndexUnallocated() {
        return indexUnallocated;
    }

    public boolean isConvertCharsToLowerCase() {
        return convertCharsToLowerCase;
    }

    public boolean isConvertCharsToAscii() {
        return convertCharsToAscii;
    }

    public boolean isFilterNonLatinChars() {
        return filterNonLatinChars;
    }

    public boolean isUseNIOFSDirectory() {
        return useNIOFSDirectory;
    }

    public boolean isForceMerge() {
        return forceMerge;
    }

    public int getTextSplitSize() {
        return textSplitSize;
    }

    public int getTextOverlapSize() {
        return textOverlapSize;
    }

    public int[] getExtraCharsToIndex() {
        return extraCharsToIndexArray;
    }

    public boolean isStoreTermVectors() {
        return storeTermVectors;
    }

    public int getMaxTokenLength() {
        return maxTokenLength;
    }

    public int getCommitIntervalSeconds() {
        return commitIntervalSeconds;
    }

}
