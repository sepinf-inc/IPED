package iped.app.timelinegraph;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import java.util.Date;
import java.util.TimeZone;

import org.jfree.data.time.Hour;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class IpedChartPanelTest {

    private TimeZone defaultZone;

    @Before
    public void changeDefaultZone() {
        defaultZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @After
    public void restoreDefaultZone() {
        TimeZone.setDefault(defaultZone);
    }

    @Test
    public void selectedIntervalHasPeriodsOfTheTimeZoneOfTheChart() {
        IpedChartsPanel chartsPanel = new IpedChartsPanel(false);
        chartsPanel.getDomainAxis().setTimeZone(TimeZone.getTimeZone("Asia/Tokyo"));
        IpedChartPanel chartPanel = new IpedChartPanel(new IpedChart(new IpedCombinedDomainXYPlot(chartsPanel)),
                chartsPanel);
        Date date = Date.from(Instant.parse("2020-06-15T03:10:00Z"));

        assertEquals(Instant.parse("2020-06-14T15:00:00Z"), chartPanel.removeFromDatePart(date).toInstant());
        assertEquals(Instant.parse("2020-06-15T14:59:59.999Z"), chartPanel.lastdateFromDatePart(date).toInstant());
        assertEquals(Instant.parse("2020-06-15T15:00:00Z"), chartPanel.removeNextFromDatePart(date).toInstant());

        // 08:40 in Kolkata
        chartsPanel.getDomainAxis().setTimeZone(TimeZone.getTimeZone("Asia/Kolkata"));
        chartsPanel.setTimePeriodClass(Hour.class);
        assertEquals(Instant.parse("2020-06-15T02:30:00Z"), chartPanel.removeFromDatePart(date).toInstant());
        assertEquals(Instant.parse("2020-06-15T03:30:00Z"), chartPanel.removeNextFromDatePart(date).toInstant());
    }
}
