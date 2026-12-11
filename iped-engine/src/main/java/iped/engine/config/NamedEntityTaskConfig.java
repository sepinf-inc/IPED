package iped.engine.config;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import iped.utils.UTF8Properties;

public class NamedEntityTaskConfig extends AbstractTaskPropertiesConfig {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    public static final String CONF_FILE = "NamedEntityRecognitionConfig.txt";

    private static final String ENABLE_PARAM = "enableNamedEntityRecogniton";

    private String nerImpl;

    private float minLangScore = 0;

    private Map<String, String> langToModelMap = new HashMap<>();

    private Set<String> mimeTypesToIgnore = new HashSet<String>();

    private Set<String> categoriesToIgnore = new HashSet<String>();

    public String getNerImpl() {
        return this.nerImpl;
    }

    public float getMinLangScore() {
        return minLangScore;
    }

    public Map<String, String> getLangToModelMap() {
        return langToModelMap;
    }

    public Set<String> getMimeTypesToIgnore() {
        return mimeTypesToIgnore;
    }

    public Set<String> getCategoriesToIgnore() {
        return categoriesToIgnore;
    }

    @Override
    public String getTaskEnableProperty() {
        return ENABLE_PARAM;
    }

    @Override
    public String getTaskConfigFileName() {
        return CONF_FILE;
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        nerImpl = properties.getProperty("NERImpl");

        String langAndModel;
        int i = 0;
        while ((langAndModel = properties.getProperty("langModel_" + i++)) != null) {
            String[] strs = langAndModel.split(":");
            String lang = strs[0].trim();
            String modelPath = strs[1].trim();
            langToModelMap.put(lang, modelPath);
        }

        String mimes = properties.getProperty("mimeTypesToIgnore");
        for (String mime : mimes.split(";")) {
            mimeTypesToIgnore.add(mime.trim());
        }

        String categories = properties.getProperty("categoriesToIgnore");
        for (String cat : categories.split(";")) {
            categoriesToIgnore.add(cat.trim());
        }

        minLangScore = Float.valueOf(properties.getProperty("minLangScore").trim());

    }

}
