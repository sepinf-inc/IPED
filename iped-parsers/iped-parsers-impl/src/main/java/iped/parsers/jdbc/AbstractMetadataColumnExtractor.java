package iped.parsers.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;

import iped.utils.tika.IpedMetadata;
import java.util.Locale;

public abstract class AbstractMetadataColumnExtractor implements MetadataColumnExtractor {
    ArrayList<String> extractedValues = new ArrayList<String>();

    /**
     * Checks, ignoring case, if the column name matches one of the patterns
     * returned by {@link #getColumnNames()}, which may start and/or end with "*"
     * to match any text.
     */
    protected boolean isCompatibleColName(String colName) {
        String name = colName.toLowerCase(Locale.ROOT);
        for (String pattern : getColumnNames()) {
            pattern = pattern.toLowerCase(Locale.ROOT);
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

    /**
     * Adds the value of the cell if it is a number between min and max. NULL and
     * non numeric values, which SQLite accepts in any column, are ignored.
     */
    protected boolean addValueInRange(ResultSet rs, int columnIndex, double min, double max) throws SQLException {
        String value = rs.getString(columnIndex);
        if (value == null) {
            return false;
        }
        value = value.trim();
        try {
            double d = Double.parseDouble(value);
            if (d >= min && d <= max) {
                extractedValues.add(value);
                return true;
            }
        } catch (NumberFormatException e) {
            // not a number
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
