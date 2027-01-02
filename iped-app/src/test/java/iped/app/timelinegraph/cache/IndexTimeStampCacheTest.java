package iped.app.timelinegraph.cache;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.jfree.data.time.Day;
import org.junit.Test;

import iped.app.timelinegraph.IpedChartsPanel;
import iped.app.timelinegraph.datasets.IpedTimelineDatasetManager;

public class IndexTimeStampCacheTest {

    @Test
    public void onlyTheManagerOfTheCacheIsLoaded() {
        IpedChartsPanel panel = new IpedChartsPanel(false);
        IpedTimelineDatasetManager owner = new IpedTimelineDatasetManager(panel);
        IpedTimelineDatasetManager replacement = new IpedTimelineDatasetManager(panel);
        panel.setIpedTimelineDatasetManager(owner);

        IndexTimeStampCache cache = new IndexTimeStampCache(panel, owner, null, new TimelineCache()) {
            @Override
            void loadOrCreateCache() {
                // the time zone changes when the cache is already finishing
                panel.setIpedTimelineDatasetManager(replacement);
            }
        };
        cache.addTimePeriodClassToCache(Day.class);
        cache.run();

        assertTrue(owner.isCacheLoaded());
        assertFalse(replacement.isCacheLoaded());
    }
}
