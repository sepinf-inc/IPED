package iped.properties;

import java.util.HashSet;
import java.util.Set;

public class BasicProps {

    public static final String ID = "id";
    public static final String PARENTID = "parentId";
    public static final String PARENTIDs = "parentIds";
    public static final String EVIDENCE_UUID = "evidenceUUID";
    public static final String NAME = "name";
    public static final String EXT = "ext";
    public static final String TYPE = "type";
    public static final String LENGTH = "size";
    public static final String CREATED = "created";
    public static final String ACCESSED = "accessed";
    public static final String MODIFIED = "modified";
    public static final String CHANGED = "changed";
    public static final String PATH = "path";
    public static final String CATEGORY = "category";
    public static final String DELETED = "deleted";
    public static final String CONTENT = "content";
    public static final String HASH = "hash";
    public static final String ISDIR = "isDir";
    public static final String ISROOT = "isRoot";
    public static final String HASCHILD = "hasChildren";
    public static final String CARVED = "carved";
    public static final String SUBITEM = "subitem";
    public static final String SUBITEMID = "subitemId";
    public static final String OFFSET = "offset";
    public static final String TIMEOUT = "timeout";
    public static final String CONTENTTYPE = "contentType";
    public static final String TREENODE = "treeNode";
    public static final String THUMB = "thumbnail";
    public static final String META_ADDRESS = "metaAddress";
    public static final String MFT_SEQUENCE = "MFTSequence";
    public static final String FILESYSTEM_ID = "fileSystemId";
    public static final String TIMESTAMP = "timeStamp";
    public static final String TIME_EVENT = "timeEvent";

    public static final String TRACK_ID = "trackId";
    public static final String PARENT_TRACK_ID = "parentTrackId";
    public static final String CONTAINER_TRACK_ID = "containerTrackId";

    public static final Set<String> SET = getBasicProps();

    private static Set<String> getBasicProps() {
        HashSet<String> basicProps = new HashSet<>();
        basicProps.add(ID);
        basicProps.add(PARENTID);
        basicProps.add(PARENTIDs);
        basicProps.add(EVIDENCE_UUID);
        basicProps.add(NAME);
        basicProps.add(EXT);
        basicProps.add(TYPE);
        basicProps.add(LENGTH);
        basicProps.add(CREATED);
        basicProps.add(ACCESSED);
        basicProps.add(MODIFIED);
        basicProps.add(CHANGED);
        basicProps.add(PATH);
        basicProps.add(CATEGORY);
        basicProps.add(DELETED);
        basicProps.add(CONTENT);
        basicProps.add(HASH);
        basicProps.add(ISDIR);
        basicProps.add(ISROOT);
        basicProps.add(HASCHILD);
        basicProps.add(CARVED);
        basicProps.add(SUBITEM);
        basicProps.add(SUBITEMID);
        basicProps.add(OFFSET);
        basicProps.add(TIMEOUT);
        basicProps.add(CONTENTTYPE);
        basicProps.add(TREENODE);
        basicProps.add(THUMB);
        basicProps.add(TIMESTAMP);
        basicProps.add(TIME_EVENT);
        return basicProps;
    }

}
