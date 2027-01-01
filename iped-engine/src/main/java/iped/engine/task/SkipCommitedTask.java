package iped.engine.task;

import java.io.IOException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.DocValues;
import org.apache.lucene.index.IndexNotFoundException;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.util.BytesRef;

import iped.configuration.Configurable;
import iped.data.IItem;
import iped.engine.CmdLineArgs;
import iped.engine.config.ConfigurationManager;
import iped.engine.core.ParentIds;
import iped.engine.datasource.UfedXmlReader;
import iped.engine.lucene.DocValuesUtil;
import iped.engine.lucene.SlowCompositeReaderWrapper;
import iped.engine.task.carver.BaseCarveTask;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.exception.IPEDException;
import iped.properties.BasicProps;
import iped.utils.HashValue;

/**
 * Task to ignore already commited files into index. Commited containers without
 * all their subitems commited are not ignored to be processed again. Redefines
 * ids and parentIds of incomming items to be equal of commited items if they
 * have same trackID.
 * 
 * @author Luis Nassif
 *
 */
public class SkipCommitedTask extends AbstractTask {

    public static final String PARENTS_WITH_LOST_SUBITEMS = "PARENTS_WITH_LOST_SUBITEMS";

    public static final String DATASOURCE_NAMES = "CMD_LINE_DATASOURCE_NAMES";

    public static final String IS_COMMITTED = "IS_COMMITTED";

    private static Logger logger = LogManager.getLogger(SkipCommitedTask.class);

    private static HashValue[] commitedtrackIDs;

    /** The ids of the items in commitedtrackIDs, in the same order */
    private static int[] commitedIds;

    private static Set<HashValue> parentsWithLostSubitems = Collections.synchronizedSet(new TreeSet<>());

    private static Set<HashValue> removedParents = Collections.synchronizedSet(new TreeSet<>());

    /** The ids of items above the commited ones, which may not be commited yet */
    private static Map<HashValue, Integer> parentTrackIDToId = new HashMap<>();

    private static int lastParentId = -1;

    private static HashMap<String, String> prevRootNameToEvidenceUUID = new HashMap<>();

    private static CmdLineArgs args;

    private static AtomicBoolean inited = new AtomicBoolean();

    public static boolean isAlreadyCommited(IItem item) {
        if (commitedtrackIDs == null) {
            return false;
        }
        HashValue trackID = new HashValue(Util.getTrackID(item));
        boolean isCommitted = Arrays.binarySearch(commitedtrackIDs, trackID) >= 0;
        if (isCommitted) {
            item.setTempAttribute(IS_COMMITTED, Boolean.TRUE.toString());
        }
        return isCommitted;
    }

    /**
     * @return the id that the item with this trackID had in the processing being
     *         resumed, or null if no processing is resumed or the id is not known
     */
    public static Integer getPreviousId(HashValue trackID) {
        if (commitedtrackIDs == null) {
            return null;
        }
        int i = Arrays.binarySearch(commitedtrackIDs, trackID);
        return i >= 0 ? Integer.valueOf(commitedIds[i]) : parentTrackIDToId.get(trackID);
    }

    /**
     * @return the last id reserved for an item above other ones, or -1. The item may
     *         not be in the index yet, but new items can't get its id.
     */
    public static int getLastParentId() {
        return lastParentId;
    }

    @Override
    public List<Configurable<?>> getConfigurables() {
        return Collections.emptyList();
    }

    @Override
    public void init(ConfigurationManager configurationManager) throws Exception {

        if (inited.getAndSet(true)) {
            return;
        }

        try (IndexReader reader = DirectoryReader.open(worker.writer, true, true)) {
            LeafReader aReader = SlowCompositeReaderWrapper.wrap(reader);

            SortedDocValues evidenceUUIDs = aReader.getSortedDocValues(BasicProps.EVIDENCE_UUID);
            StoredFields storedFields = aReader.storedFields();
            for (int doc = 0; doc < aReader.maxDoc(); doc++) {
                String uuid = DocValuesUtil.getVal(evidenceUUIDs, doc);
                if (uuid != null && !prevRootNameToEvidenceUUID.containsValue(uuid)) {
                    Document luceneDoc = storedFields.document(doc);
                    String path = luceneDoc.get(BasicProps.PATH);
                    prevRootNameToEvidenceUUID.put(Util.getRootName(path), uuid);
                }
            }
            args = (CmdLineArgs) caseData.getCaseObject(CmdLineArgs.class.getName());

            Set<String> evidenceNames = (Set<String>) caseData.getCaseObject(SkipCommitedTask.DATASOURCE_NAMES);
            for (String name : evidenceNames) {
                if (!args.isContinue() && prevRootNameToEvidenceUUID.containsKey(name))
                    throw new IPEDException("Evidence name already exists in case: " + name);
            }

            ParentIds parentIds = (ParentIds) caseData.getCaseObject(ParentIds.class.getName());
            Map<HashValue, Integer> savedIds = parentIds.load();
            // also when appending, to not give these ids to the new items
            lastParentId = savedIds.values().stream().mapToInt(Integer::intValue).max().orElse(-1);

            if (!args.isContinue()) {
                return;
            }
            parentTrackIDToId.putAll(savedIds);

            SortedDocValues persistIds = aReader.getSortedDocValues(IndexItem.TRACK_ID);
            int size = persistIds == null ? 0 : persistIds.getValueCount();
            commitedtrackIDs = new HashValue[size];
            commitedIds = new int[size];
            for (int ord = 0; ord < commitedtrackIDs.length; ord++) {
                String trackID = persistIds.lookupOrd(ord).utf8ToString();
                commitedtrackIDs[ord] = new HashValue(trackID);
            }
            // Arrays.sort(trackIDs);

            SortedDocValues globalParents = aReader.getSortedDocValues(IndexItem.PARENT_TRACK_ID);
            NumericDocValues prevParentIds = aReader.getNumericDocValues(IndexItem.PARENTID);
            NumericDocValues prevIds = aReader.getNumericDocValues(IndexItem.ID);
            for (int doc = 0; doc < aReader.maxDoc(); doc++) {
                String hashVal = globalParents == null ? null : DocValuesUtil.getVal(globalParents, doc);
                if (hashVal != null && !hashVal.isEmpty()) {
                    HashValue persistParent = new HashValue(hashVal);
                    if (prevParentIds != null && Arrays.binarySearch(commitedtrackIDs, persistParent) < 0) {
                        int parentId = DocValuesUtil.get(prevParentIds, doc).intValue();
                        parentTrackIDToId.put(persistParent, parentId);
                        lastParentId = Math.max(lastParentId, parentId);
                    }
                }
                int ord = persistIds == null ? -1 : DocValuesUtil.getOrd(persistIds, doc);
                if (ord != -1) {
                    commitedIds[ord] = DocValuesUtil.get(prevIds, doc).intValue();
                }
            }

            collectParentsWithoutAllSubitems(aReader, IndexItem.CONTAINER_TRACK_ID, ParsingTask.NUM_SUBITEMS);
            collectParentsWithoutAllSubitems(aReader, IndexItem.PARENT_TRACK_ID, BaseCarveTask.NUM_CARVED_AND_FRAGS);

            caseData.putCaseObject(PARENTS_WITH_LOST_SUBITEMS, parentsWithLostSubitems);

            logger.info("Commited items: {}", commitedtrackIDs.length);
            logger.info("Parents with lost subitems: {}", parentsWithLostSubitems.size());

        } catch (IndexNotFoundException e) {
            commitedtrackIDs = new HashValue[0];
        }

    }

    private void collectParentsWithoutAllSubitems(LeafReader aReader, String parentIdField, String subitemCountField)
            throws IOException {
        // reset doc values to iterate again
        SortedDocValues persistIds = aReader.getSortedDocValues(IndexItem.TRACK_ID);
        NumericDocValues ids = aReader.getNumericDocValues(IndexItem.ID);
        SortedDocValues parentContainers = aReader.getSortedDocValues(parentIdField);

        if (persistIds == null || ids == null) {
            return;
        }
        if (parentContainers == null) {
            // no subitem was commited, all of them are lost
            parentContainers = DocValues.emptySorted();
        }
        NumericDocValues numSubitems = aReader.getNumericDocValues(subitemCountField);
        if (numSubitems == null) {
            return;
        }
        SortedDocValues subitems = aReader.getSortedDocValues(BasicProps.SUBITEM);

        int[] referencingSubitems = new int[parentContainers.getValueCount()];

        BitSet countedIds = new BitSet();
        for (int doc = 0; doc < aReader.maxDoc(); doc++) {
            Long longId = DocValuesUtil.get(ids, doc);
            if (longId == null) {
                continue;
            }
            int id = longId.intValue();
            int ord = DocValuesUtil.getOrd(parentContainers, doc);
            if (ord != -1 && !countedIds.get(id)) {
                if (parentIdField == IndexItem.CONTAINER_TRACK_ID || subitems == null
                        || !Boolean.valueOf(DocValuesUtil.getVal(subitems, doc))) {
                    referencingSubitems[ord]++;
                }
            }
            // splited items occur more than once, so we track seen ids
            countedIds.set(id);
        }

        for (int doc = 0; doc < aReader.maxDoc(); doc++) {
            Long subitemsCount = DocValuesUtil.get(numSubitems, doc);
            if (subitemsCount != null) {
                if (!persistIds.advanceExact(doc))
                    continue;

                BytesRef persistId = persistIds.lookupOrd(persistIds.ordValue());
                int ord = parentContainers.lookupTerm(persistId);
                int carvedIgnored = 0;
                if (subitemCountField == BaseCarveTask.NUM_CARVED_AND_FRAGS) {
                    carvedIgnored = stats.getCarvedIgnoredNum(new HashValue(persistId.utf8ToString()));
                }
                int references = ord < 0 ? 0 : referencingSubitems[ord];
                if (subitemsCount != references + carvedIgnored) {
                    parentsWithLostSubitems.add(new HashValue(persistId.utf8ToString()));
                    // System.out.println("Parent with lost child " + persistId.utf8ToString() + "
                    // subitems " + subitemsCount +
                    // " carvedIgnored " + carvedIgnored + (ord >= 0 ? " references " +
                    // referencingSubitems[ord] : ""));
                }
            }
        }
    }

    @Override
    public void finish() throws Exception {
        commitedtrackIDs = null;
        parentsWithLostSubitems.clear();
        removedParents.clear();
        commitedIds = null;
        parentTrackIDToId.clear();
        lastParentId = -1;
        prevRootNameToEvidenceUUID.clear();
    }

    // Check again parents that are going to be processed in later processing queues
    // to avoid ignoring them in a second pass in this task.
    public static void checkAgainLaterProcessedParents(IItem item) {
        HashValue trackID = new HashValue(Util.getTrackID(item));
        if (removedParents.remove(trackID)) {
            parentsWithLostSubitems.add(trackID);
        }
    }

    @Override
    protected void process(IItem item) throws Exception {

        // must be calculated first, in all cases, to allow recovering in the future
        HashValue trackID = new HashValue(Util.getTrackID(item));

        if (item.getExtraAttribute(IndexItem.PARENT_TRACK_ID) == null && !item.isRoot()) {
            // this property is needed when resuming processing to get a previous parent id
            // referenced by subitems which parents were not commited, then when
            // reprocessing parents, their id can be updated to the previous value, so
            // parent-child relationships will be preserved.
            throw new RuntimeException(IndexItem.PARENT_TRACK_ID + " must be stored for all items!");
        }

        if (!args.isContinue()) {
            return;
        }

        // ignore already committed items. If they are containers without all their
        // subitems committed, process again
        if (Arrays.binarySearch(commitedtrackIDs, trackID) >= 0) {
            // we must "remove" seen containers from set below. It is possible for the same
            // container to be enqueued twice: if it is a subItem/carved of some allocated
            // parent being processed again, coming from some datasource reader, AND if it
            // was already committed, coming from the index.
            if (!parentsWithLostSubitems.remove(trackID)) {
                item.setToIgnore(true);
                item.setTempAttribute(IS_COMMITTED, Boolean.TRUE.toString());
                return;
            } else {
                removedParents.add(trackID);
            }
        }

        // reset number of carved ignored subitems because parent will be processed
        // again
        stats.resetCarvedIgnored(item);

        // change evidenceUUID to previous processing evidenceUUID
        String rootPrefix = Util.getRootName(item.getPath());
        String oldUUID = prevRootNameToEvidenceUUID.get(rootPrefix);
        if (oldUUID != null) {
            if (caseData.getCaseObject(UfedXmlReader.MSISDN_PROP + oldUUID) == null) {
                synchronized (caseData) {
                    Object msisdns = caseData.getCaseObject(UfedXmlReader.MSISDN_PROP + item.getDataSource().getUUID());
                    caseData.putCaseObject(UfedXmlReader.MSISDN_PROP + oldUUID, msisdns);
                }
            }
            item.getDataSource().setUUID(oldUUID);
        }
    }

}
