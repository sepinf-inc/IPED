package iped.engine.task;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.engine.CmdLineArgs;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ProcessingPriorityConfig;
import iped.engine.core.ProcessingQueues;
import iped.engine.core.Worker;
import iped.engine.data.CaseData;
import iped.engine.data.DataSource;
import iped.engine.data.Item;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.utils.HashValue;
import sun.reflect.ReflectionFactory;

public class SkipCommitedTaskTest {

    private final DataSource dataSource = new DataSource(new File("evidence"));
    private final SkipCommitedTask task = new SkipCommitedTask();
    private IndexWriter writer;

    @Before
    public void setUp() throws Exception {
        ConfigurationManager.createInstance(null).addObject(new ProcessingPriorityConfig());
        writer = new IndexWriter(new ByteBuffersDirectory(), new IndexWriterConfig(new KeywordAnalyzer()));
    }

    @After
    public void tearDown() throws Exception {
        writer.close();
        task.finish();
        getField(SkipCommitedTask.class, "inited", AtomicBoolean.class).set(false);
        Item.setStartID(0);
        Field singleton = ConfigurationManager.class.getDeclaredField("singleton");
        singleton.setAccessible(true);
        singleton.set(null, null);
    }

    private static <T> T getField(Class<?> clazz, String name, Class<T> type) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(null));
    }

    private CaseData startRun(boolean isContinue) throws Exception {
        CaseData caseData = new CaseData();
        caseData.putCaseObject(CmdLineArgs.class.getName(), Proxy.newProxyInstance(CmdLineArgs.class.getClassLoader(),
                new Class<?>[] { CmdLineArgs.class }, (proxy, method, args) -> method.getName().equals("isContinue") ? isContinue : null));
        caseData.putCaseObject(SkipCommitedTask.DATASOURCE_NAMES, Set.of());

        @SuppressWarnings("unchecked")
        Constructor<Worker> cons = (Constructor<Worker>) ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(Worker.class, Object.class.getDeclaredConstructor());
        Worker worker = cons.newInstance();
        worker.writer = writer;
        worker.caseData = caseData;
        getField(SkipCommitedTask.class, "inited", AtomicBoolean.class).set(false);
        task.setWorker(worker);
        task.init(ConfigurationManager.get());
        return caseData;
    }

    /** Adds folders inside each other and a file in the last one to the queue */
    private List<Item> addItems(CaseData caseData, String... names) throws Exception {
        ProcessingQueues queues = new ProcessingQueues(caseData);
        List<Item> items = new ArrayList<>();
        for (String name : names) {
            Item parent = items.isEmpty() ? null : items.get(items.size() - 1);
            Item item = new Item();
            item.setName(name);
            item.setPath(parent == null ? name : parent.getPath() + "/" + name);
            item.setIdInDataSource(item.getPath());
            item.setDataSource(dataSource);
            if (parent == null) {
                item.setRoot(true);
            } else {
                item.setParent(parent);
            }
            queues.addItem(item);
            items.add(item);
        }
        return items;
    }

    private void commit(CaseData caseData, Item item) throws Exception {
        Document doc = new Document();
        doc.add(new NumericDocValuesField(IndexItem.ID, item.getId()));
        doc.add(new NumericDocValuesField(IndexItem.PARENTID, item.getParentId()));
        for (String name : new String[] { IndexItem.TRACK_ID, IndexItem.PARENT_TRACK_ID }) {
            doc.add(new SortedDocValuesField(name, new BytesRef(item.getExtraAttribute(name).toString())));
        }
        doc.add(new SortedDocValuesField(IndexItem.EVIDENCE_UUID, new BytesRef(item.getDataSource().getUUID())));
        doc.add(new StoredField(IndexItem.PATH, item.getPath()));
        Integer numSubitems = (Integer) item.getExtraAttribute(ParsingTask.NUM_SUBITEMS);
        if (numSubitems != null) {
            doc.add(new NumericDocValuesField(ParsingTask.NUM_SUBITEMS, numSubitems));
        }
        writer.addDocument(doc);
        writer.commit();
    }

    private static List<Integer> getIds(List<Item> items) {
        return items.stream().map(Item::getId).toList();
    }

    @Test
    public void testContainerWithoutCommittedSubitemsIsProcessedAgain() throws Exception {
        CaseData caseData = startRun(false);
        Item container = addItems(caseData, "root", "container").get(1);
        container.setExtraAttribute(ParsingTask.NUM_SUBITEMS, 3);
        commit(caseData, container);

        caseData = startRun(true);
        assertEquals(Set.of(new HashValue(Util.getTrackID(container))), caseData.getCaseObject(SkipCommitedTask.PARENTS_WITH_LOST_SUBITEMS));
    }
}
