package iped.parsers.jdbc;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;

import org.apache.tika.metadata.Geographic;

import iped.properties.ExtraProperties;

public class LngColumnExtractor extends AbstractMetadataColumnExtractor {
    protected String[] columnNames = { "*LONGITUDE", "LON", "LNG", "LONG" };
    protected double min = -180;
    protected double max = 180;

    @Override
    public String[] getColumnNames() {
        return columnNames;
    }

    @Override
    public boolean extractMetadata(ResultSet rs, int columnIndex) throws SQLException {
        ResultSetMetaData rsmd = rs.getMetaData();
        String colName = rsmd.getColumnName(columnIndex);
        if (isCompatibleColName(colName) && (rsmd.getColumnType(columnIndex) == Types.REAL
                || rsmd.getColumnType(columnIndex) == Types.DOUBLE || rsmd.getColumnType(columnIndex) == Types.FLOAT)) {
            return addValueInRange(rs, columnIndex, min, max);
        }
        return false;
    }

    @Override
    public String getMetadataName() {
        return ExtraProperties.COMMON_META_PREFIX + Geographic.LONGITUDE.getName();
    }

}
