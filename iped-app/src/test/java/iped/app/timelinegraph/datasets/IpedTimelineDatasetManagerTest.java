package iped.app.timelinegraph.datasets;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.TimeUnit;

import org.jfree.data.time.Day;
import org.junit.Test;

import iped.app.timelinegraph.IpedChartsPanel;
import iped.app.timelinegraph.cache.TimeStampCache;

public class IpedTimelineDatasetManagerTest {

    @Test
    public void cancellingBeforeTheStartReleasesWhoWaitsForTheCaches() throws Exception {
        IpedTimelineDatasetManager manager = new IpedTimelineDatasetManager(new IpedChartsPanel(false));

        // as a chart refresh does
        Thread refresh = new Thread(() -> {
            for (TimeStampCache cache : manager.timeStampCaches) {
                cache.hasTimePeriodClassToCache(Day.class);
            }
        });
        refresh.setDaemon(true);
        refresh.start();
        refresh.join(200);
        assertTrue("must wait for the caches", refresh.isAlive());

        manager.cancelCacheCreation();
        manager.startCacheCreation();

        refresh.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse("still waiting for caches that will not be created", refresh.isAlive());
        assertFalse(manager.isCacheLoaded());
    }
}
