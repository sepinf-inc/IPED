package iped.parsers.util.metadata;

import java.util.Map;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

/**
 * Renames keys, already with their prefixes, to the names used by IPED.
 * <p>
 * It is not replaced by FieldNameMappingFilter of Tika because that one
 * iterates over the keys of the metadata, instead of the keys of the map, what
 * changes the order of the renamed keys in the metadata, and it has no
 * equivalent to the keys renamed only if the new name has no value.
 */
public class RenameKeysFilter extends MetadataFilterBase {

    private final Map<String, String> renameMap;

    private final Map<String, String> renameOrRemoveMap;

    /**
     * @param renameMap
     *            new names by the old ones. The values are added to the ones that
     *            the new name may already have.
     * @param renameOrRemoveMap
     *            new names by the old ones. They are renamed if there is no value
     *            already associated with the new name, otherwise they are simply
     *            removed.
     */
    public RenameKeysFilter(Map<String, String> renameMap, Map<String, String> renameOrRemoveMap) {
        this.renameMap = renameMap;
        this.renameOrRemoveMap = renameOrRemoveMap;
    }

    @Override
    protected void filter(Metadata metadata) {
        for (String oldName : renameMap.keySet()) {
            String[] values = metadata.getValues(oldName);
            if (values != null && values.length > 0) {
                metadata.remove(oldName);
                String newName = renameMap.get(oldName);
                for (String val : values) {
                    metadata.addTrusted(newName, val);
                }
            }
        }
        for (String oldName : renameOrRemoveMap.keySet()) {
            String[] oldValues = metadata.getValues(oldName);
            if (oldValues != null && oldValues.length > 0) {
                metadata.remove(oldName);
                String newName = renameOrRemoveMap.get(oldName);
                String[] newValues = metadata.getValues(newName);
                if (newValues == null || newValues.length == 0) {
                    // Add old values only if there is no values associated with the new name
                    for (String val : oldValues) {
                        metadata.addTrusted(newName, val);
                    }
                }
            }
        }
    }

}
