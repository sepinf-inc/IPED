package iped.engine.search;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToIntFunction;

import org.apache.lucene.index.BinaryDocValues;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.util.ArrayUtil;
import org.apache.lucene.util.BytesRef;

import iped.data.IItemId;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.ItemId;
import iped.engine.lucene.DocValuesUtil;
import iped.engine.task.index.IndexItem;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

public class TimelineResults {

    private SortedSetDocValues timeStampValues = null;
    private SortedSetDocValues timeEventGroupValues = null;
    private BinaryDocValues eventsInDocOrdsValues = null;

    private IPEDMultiSource ipedCase;

    private void loadDocValues(LeafReader reader) throws IOException {
        timeStampValues = reader.getSortedSetDocValues(BasicProps.TIMESTAMP);
        timeEventGroupValues = reader.getSortedSetDocValues(ExtraProperties.TIME_EVENT_GROUPS);
        eventsInDocOrdsValues = reader.getBinaryDocValues(ExtraProperties.TIME_EVENT_ORDS);
    }

    public TimelineResults(IPEDMultiSource ipedCase) {
        this.ipedCase = ipedCase;
    }

    public MultiSearchResult expandTimestamps(MultiSearchResult items) throws IOException {

        return expandTimestamps(items, ipedCase.getAtomicReader(), ipedCase::getLuceneId);
    }

    MultiSearchResult expandTimestamps(MultiSearchResult items, LeafReader reader, ToIntFunction<IItemId> luceneIds)
            throws IOException {

        loadDocValues(reader);

        ArrayList<IItemId> ids = new ArrayList<>();
        ArrayList<Float> scores = new ArrayList<>();
        int[] eventOrd = new int[64];
        int idx = 0;
        for (IItemId id : items.getIterator()) {
            float score = items.getScore(idx++);
            int luceneId = luceneIds.applyAsInt(id);
            BytesRef eventsInDoc = DocValuesUtil.getBytesRef(eventsInDocOrdsValues, luceneId);
            if (eventsInDoc == null || eventsInDoc.length == 0 || !timeStampValues.advanceExact(luceneId)
                    || !timeEventGroupValues.advanceExact(luceneId)) {
                continue;
            }

            int numTimeStamps = timeStampValues.docValueCount();
            if (eventOrd.length < numTimeStamps) {
                eventOrd = new int[ArrayUtil.oversize(numTimeStamps, Integer.BYTES)];
            }
            Arrays.fill(eventOrd, 0, numTimeStamps, -1);
            loadEventOrds(eventsInDoc, eventOrd, numTimeStamps);

            for (int pos = 0; pos < numTimeStamps; pos++) {
                long ord = timeStampValues.nextOrd();
                if (ord > Integer.MAX_VALUE) {
                    throw new RuntimeException("Integer overflow when converting timestamp ord to int");
                }
                if (eventOrd[pos] != -1) {
                    ids.add(new TimeItemId(this, id.getSourceId(), id.getId(), (int) ord, eventOrd[pos]));
                    scores.add(score);
                }
            }
        }
        return new MultiSearchResult(ids.toArray(new IItemId[ids.size()]), toPrimitive(scores));

    }

    /**
     * Fills the event group ord of each timestamp of the current document.
     * 
     * @param eventsInDoc
     *            for each event group of the document, in ord order, the positions of
     *            its timestamps, like "0,2;1". See IndexItem.storeTimeStamps()
     */
    private void loadEventOrds(BytesRef eventsInDoc, int[] eventOrd, int numTimeStamps) throws IOException {
        int numGroups = timeEventGroupValues.docValueCount();
        int end = eventsInDoc.offset + eventsInDoc.length;
        int i = eventsInDoc.offset;
        for (int group = 0; group < numGroups && i < end; group++) {
            int ord = (int) timeEventGroupValues.nextOrd();
            boolean endOfGroup = false;
            while (!endOfGroup && i < end) {
                int pos = 0;
                byte b = 0;
                while (i < end && (b = eventsInDoc.bytes[i++]) >= '0' && b <= '9') {
                    pos = pos * 10 + b - '0';
                }
                if (pos < numTimeStamps) {
                    eventOrd[pos] = ord;
                }
                endOfGroup = b == IndexItem.EVENT_IDX_SEPARATOR;
            }
        }
    }

    private static float[] toPrimitive(List<Float> list) {
        if (list == null) {
            return null;
        }
        final float[] result = new float[list.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = list.get(i).floatValue();
        }
        return result;
    }

    public static class TimeItemId extends ItemId {

        private TimelineResults timelineResults;
        private int timeStampOrd, timeEventOrd = -1;

        public TimeItemId(TimelineResults timelineResults, int sourceId, int id, int timeStampOrd, int timeEventOrd) {
            super(sourceId, id);
            this.timelineResults = timelineResults;
            this.timeStampOrd = timeStampOrd;
            this.timeEventOrd = timeEventOrd;
        }

        public int getTimeStampOrd() {
            return this.timeStampOrd;
        }

        /**
         * This is not thread-safe.
         * 
         * @return
         * @throws IOException
         */
        public String getTimeStampValue() throws IOException {
            return timelineResults.timeStampValues.lookupOrd(timeStampOrd).utf8ToString();
        }

        public int getTimeEventOrd() {
            return this.timeEventOrd;
        }

        /**
         * This is not thread-safe.
         * 
         * @return
         * @throws IOException
         */
        public String getTimeEventValue() throws IOException {
            return timelineResults.timeEventGroupValues.lookupOrd(timeEventOrd).utf8ToString();
        }

        public String getTimeEventValue(SortedSetDocValues ssdv) throws IOException {
            return ssdv.lookupOrd(timeEventOrd).utf8ToString();
        }

        @Override
        public int compareTo(IItemId o) {
            int ret = super.compareTo(o);
            if (ret != 0 || !(o instanceof TimeItemId)) {
                return ret;
            }
            return Integer.compare(timeStampOrd, ((TimeItemId) o).timeStampOrd);
        }

    }

}
