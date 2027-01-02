package iped.app.timelinegraph.cache;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jfree.data.time.TimePeriod;
import org.roaringbitmap.RoaringBitmap;

import iped.app.timelinegraph.IpedChartsPanel;
import iped.app.timelinegraph.cache.persistance.CacheFolders;
import iped.app.timelinegraph.cache.persistance.CachePersistance;
import iped.app.timelinegraph.datasets.IpedTimelineDatasetManager;
import iped.engine.core.Manager;
import iped.viewers.api.IMultiSearchResultProvider;

public class IndexTimeStampCache implements TimeStampCache {

    private static final Logger logger = LogManager.getLogger(IndexTimeStampCache.class);

    ArrayList<Class<? extends TimePeriod>> periodClassesToCache = new ArrayList<Class<? extends TimePeriod>>();

    AtomicInteger running = new AtomicInteger();
    Semaphore timeStampCacheSemaphore = new Semaphore(1);
    IMultiSearchResultProvider resultsProvider;
    IpedChartsPanel ipedChartsPanel;
    private final IpedTimelineDatasetManager datasetManager;
    TimeZone timezone;

    private final TimelineCache timelineCache;
    TimeIndexedMap newCache;
    private volatile boolean cancelled = false;

    /**
     * @param datasetManager
     *            manager that has this cache, which may no longer be the one of the
     *            panel when the cache is ready
     */
    public IndexTimeStampCache(IpedChartsPanel ipedChartsPanel, IpedTimelineDatasetManager datasetManager,
            IMultiSearchResultProvider resultsProvider, TimelineCache timelineCache) {
        this.datasetManager = datasetManager;
        this.timelineCache = timelineCache;
        this.newCache = new TimeIndexedMap(timelineCache);
        this.resultsProvider = resultsProvider;
        this.ipedChartsPanel = ipedChartsPanel;
        this.timezone = ipedChartsPanel.getTimeZone();
        try {
            timeStampCacheSemaphore.acquire();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    SortedSet<String> eventTypes = new TreeSet<String>();
    final Object monitor = new Object();

    @Override
    public void run() {
        int oldPriority = Thread.currentThread().getPriority();
        Thread.currentThread().setPriority(Thread.MIN_PRIORITY);
        try {

            if (cancelled || newCache.size() > 0) {
                return;
            }

            if (periodClassesToCache.size() == 0) {
                periodClassesToCache.add(ipedChartsPanel.getTimePeriodClass());
            }
            loadOrCreateCache();
            if (!cancelled) {
                datasetManager.setCacheLoaded(true);
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            Thread.currentThread().setPriority(oldPriority);
            timeStampCacheSemaphore.release();
        }
    }

    void loadOrCreateCache() throws IOException {
        // if the same cache is already being created, waits and uses it
        synchronized (CachePersistance.getInstance().getCacheFolders().getLock(periodClassesToCache.get(0), timezone)) {
            if (!cancelled && !loadCache()) {
                createCache();
            }
        }
    }

    /**
     * Uses the caches already saved, if all of them exist.
     */
    private boolean loadCache() throws IOException {
        CacheFolders cacheFolders = CachePersistance.getInstance().getCacheFolders();
        TimeIndexedMap savedCache = new TimeIndexedMap(timelineCache);
        for (Class<? extends TimePeriod> periodClass : periodClassesToCache) {
            File folder = cacheFolders.findCache(periodClass, timezone);
            if (folder == null) {
                return false;
            }
            savedCache.setIndexFile(periodClass.getSimpleName(), folder);
        }
        savedCache.createOrLoadUpperPeriodIndex(this);
        newCache = savedCache;
        return true;
    }

    private void createCache() throws IOException {
        Date d1 = new Date();
        logger.info("Starting to build time cache of [{}]...", periodClassesToCache.toString());

        ArrayList<EventTimestampCache> cacheLoaders = new ArrayList<EventTimestampCache>();

        String[] cachedEventNames = ipedChartsPanel.getOrdToEventName();

        int ord = 0;
        while (ord < cachedEventNames.length) {
            String eventType = cachedEventNames[ord];
            if (eventType != null && !eventType.isEmpty()) {
                cacheLoaders.add(new EventTimestampCache(ipedChartsPanel, resultsProvider, this,
                        cachedEventNames[ord], ord));
            }
            ord++;
        }
        running.set(cacheLoaders.size());

        ExecutorService threadPool = Executors.newFixedThreadPool(1);
        for (EventTimestampCache cacheLoader : cacheLoaders) {
            threadPool.execute(cacheLoader);
        }
        threadPool.shutdown();

        try {
            synchronized (monitor) {
                while (running.get() > 0) {
                    monitor.wait();
                }

                if (Manager.getInstance() != null && Manager.getInstance().isProcessingFinished()) {
                }
                CachePersistance cp = CachePersistance.getInstance();
                cp.saveNewCache(this);

                cacheLoaders.clear();

                if (cancelled) {
                    logger.info("Creation of time cache of [{}] for {} cancelled", periodClassesToCache.toString(),
                            timezone.getID());
                    newCache = new TimeIndexedMap(timelineCache);
                    return;
                }

                newCache = null;// liberates data used to create indexes for garbage collection

                newCache = new TimeIndexedMap(timelineCache);
                for (Class periodClasses : periodClassesToCache) {
                    newCache.setIndexFile(periodClasses.getSimpleName(), cp.getCacheFolders().getFolder(timezone));
                    LinkedHashSet<CacheTimePeriodEntry> times = new LinkedHashSet<CacheTimePeriodEntry>();
                    newCache.put(periodClasses.getSimpleName(), times);
                }

                newCache.createOrLoadUpperPeriodIndex(this);

                Date d2 = new Date();
                logger.info("Time to build timeline index of [{}]: {}ms", periodClassesToCache.toString(),
                        (d2.getTime() - d1.getTime()));
            }
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

    }

    public void addTimePeriodClassToCache(Class<? extends TimePeriod> timePeriodClass) {
        periodClassesToCache.add(timePeriodClass);
    }

    public boolean hasTimePeriodClassToCache(Class<? extends TimePeriod> timePeriodClass) {
        try {
            timeStampCacheSemaphore.acquire();// pause until cache is populated
        } catch (InterruptedException e) {
            e.printStackTrace();
        } finally {
            timeStampCacheSemaphore.release();
        }
        return periodClassesToCache.contains(timePeriodClass);
    }

    @Override
    public ArrayList<Class<? extends TimePeriod>> getPeriodClassesToCache() {
        return periodClassesToCache;
    }

    @Override
    public Map<String, List<CacheTimePeriodEntry>> getCachedList() {
        // TODO Auto-generated method stub
        return null;
    }

    public RoaringBitmap add(Class<? extends TimePeriod> timePeriodClass, Date t, String eventType,
            RoaringBitmap docs) {
        PersistedArrayList l = (PersistedArrayList) newCache.get(timePeriodClass.getSimpleName());
        if (l == null) {
            l = new PersistedArrayList(timePeriodClass);
            newCache.put(timePeriodClass.getSimpleName(), l);
        }

        if (docs == null) {
            docs = new RoaringBitmap();
        }

        CacheTimePeriodEntry selectedCt = null;
        CacheEventEntry selectedCe = null;

        selectedCt = l.get(t.getTime());

        if (selectedCt == null) {
            selectedCt = new CacheTimePeriodEntry();
            selectedCt.date = t.getTime();
            l.add(selectedCt);
        }

        selectedCt.addEventEntry(eventType, docs);

        return docs;
    }

    public RoaringBitmap add(Class<? extends TimePeriod> timePeriodClass, Date t, int eventInternalOrd,
            RoaringBitmap docs) {
        PersistedArrayList l = (PersistedArrayList) newCache.get(timePeriodClass.getSimpleName());
        if (l == null) {
            l = new PersistedArrayList(timePeriodClass);
            newCache.put(timePeriodClass.getSimpleName(), l);
        }

        if (docs == null) {
            docs = new RoaringBitmap();
        }

        CacheTimePeriodEntry selectedCt = null;
        CacheEventEntry selectedCe = null;

        selectedCt = l.get(t.getTime());

        if (selectedCt == null) {
            selectedCt = new CacheTimePeriodEntry();
            selectedCt.date = t.getTime();
            l.add(selectedCt);
        }

        selectedCt.addEventEntry(eventInternalOrd, docs);

        return docs;
    }

    public RoaringBitmap get(Class<? extends TimePeriod> timePeriodClass, Date t, Integer eventInternalOrd) {
        PersistedArrayList l = (PersistedArrayList) newCache.get(timePeriodClass.getSimpleName());
        if (l == null) {
            l = new PersistedArrayList(timePeriodClass);
            newCache.put(timePeriodClass.getSimpleName(), l);
        }
        CacheTimePeriodEntry selectedCt = l.get(t.getTime());

        if (selectedCt == null) {
            return null;
        }

        RoaringBitmap result = selectedCt.getEventDocIds(eventInternalOrd);
        if (result == null) {
            return null;
        }

        return result;
    }

    public RoaringBitmap get(Class<? extends TimePeriod> timePeriodClass, Date t, String eventType) {
        PersistedArrayList l = (PersistedArrayList) newCache.get(timePeriodClass.getSimpleName());
        if (l == null) {
            l = new PersistedArrayList(timePeriodClass);
            newCache.put(timePeriodClass.getSimpleName(), l);
        }
        CacheTimePeriodEntry selectedCt = l.get(t.getTime());

        if (selectedCt == null) {
            return null;
        }

        RoaringBitmap result = selectedCt.getEventDocIds(eventType);
        if (result == null) {
            return null;
        }

        return result;
    }

    @Override
    public Map<String, Set<CacheTimePeriodEntry>> getNewCache() {
        return newCache;
    }

    @Override
    public TimeZone getCacheTimeZone() {
        return this.timezone;
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    public void add(Class<? extends TimePeriod> timePeriodClass, Date t, Integer eventInternalOrd, int doc) {
        PersistedArrayList l = (PersistedArrayList) newCache.get(timePeriodClass.getSimpleName());
        if (l == null) {
            l = new PersistedArrayList(timePeriodClass);
            synchronized (this) {
                newCache.put(timePeriodClass.getSimpleName(), l);
            }
        }

        CacheTimePeriodEntry selectedCt = null;
        CacheEventEntry selectedCe = null;

        selectedCt = l.get(t.getTime());

        if (selectedCt == null) {
            selectedCt = new CacheTimePeriodEntry();
            selectedCt.date = t.getTime();
            l.add(selectedCt);
        }

        selectedCt.addEventEntry(eventInternalOrd, doc);
    }

}
