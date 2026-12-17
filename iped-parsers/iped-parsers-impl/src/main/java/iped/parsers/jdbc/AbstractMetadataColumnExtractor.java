package iped.parsers.jdbc;

import java.util.ArrayList;

import iped.utils.tika.IpedMetadata;

public abstract class AbstractMetadataColumnExtractor implements MetadataColumnExtractor {
    ArrayList<String> extractedValues = new ArrayList<String>();

    /**
     * Checks, ignoring case, if the column name matches one of the patterns
     * returned by {@link #getColumnNames()}, which may start and/or end with "*"
     * to match any text.
     */
    protected boolean isCompatibleColName(String colName) {
        String name = colName.toLowerCase();
        for (String pattern : getColumnNames()) {
            pattern = pattern.toLowerCase();
            boolean anyPrefix = pattern.startsWith("*");
            boolean anySuffix = pattern.length() > 1 && pattern.endsWith("*");
            String text = pattern.substring(anyPrefix ? 1 : 0, pattern.length() - (anySuffix ? 1 : 0));
            boolean found;
            if (anyPrefix && anySuffix) {
                found = name.contains(text);
            } else if (anyPrefix) {
                found = name.endsWith(text);
            } else if (anySuffix) {
                found = name.startsWith(text);
            } else {
                found = name.equals(text);
            }
            if (found) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void applyExtractedMetadatas(IpedMetadata tableM) {
        tableM.set(getMetadataName(), extractedValues);
    }

    @Override
    public void cancelLastExtraction() {
        extractedValues.remove(extractedValues.size() - 1);
    }

    @Override
    public String getLastExtraction() {
        return extractedValues.get(extractedValues.size() - 1);
    }

}
