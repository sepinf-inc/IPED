package iped.app.timelinegraph;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import org.jfree.chart.axis.DateAxis;
import org.jfree.chart.axis.NumberAxis;
import org.jfree.chart.axis.ValueAxis;
import org.jfree.chart.plot.CrosshairState;
import org.jfree.chart.plot.PlotRenderingInfo;
import org.jfree.chart.plot.XYPlot;
import org.jfree.chart.renderer.xy.XYItemRendererState;
import org.jfree.data.xy.AbstractIntervalXYDataset;
import org.jfree.data.xy.TableXYDataset;
import org.jfree.data.xy.XYDataset;
import org.junit.Test;

import iped.app.timelinegraph.datasets.TimelineDataset;
import iped.data.IItemId;

public class IpedXYPlotTest {

    private static final long DAY = 24 * 3600 * 1000L;
    private static final int PERIODS = 400;
    private static final int SERIES = 50;

    /** Days in random order, each with events of a few series. */
    private static class Days extends AbstractIntervalXYDataset implements TimelineDataset, TableXYDataset {
        private static final long serialVersionUID = 1L;
        final List<Long> starts = new ArrayList<>();
        final List<TreeMap<Integer, Integer>> counts = new ArrayList<>();

        Days() {
            Random random = new Random(7);
            for (long i = 0; i < PERIODS; i++) {
                starts.add(random.nextInt(starts.size() + 1), i * DAY);
                TreeMap<Integer, Integer> values = new TreeMap<>();
                for (int n = random.nextInt(4); n >= 0; n--) {
                    values.put(random.nextInt(SERIES), 1 + random.nextInt(100));
                }
                counts.add(values);
            }
        }

        @Override
        public int getItemCount() {
            return PERIODS;
        }

        @Override
        public int getItemCount(int series) {
            return PERIODS;
        }

        @Override
        public int getSeriesCount() {
            return SERIES;
        }

        @Override
        public Comparable<?> getSeriesKey(int series) {
            return "event " + series;
        }

        @Override
        public Number getX(int series, int item) {
            return starts.get(item);
        }

        @Override
        public Number getY(int series, int item) {
            return counts.get(item).get(series);
        }

        @Override
        public Number getStartX(int series, int item) {
            return starts.get(item);
        }

        @Override
        public Number getEndX(int series, int item) {
            return starts.get(item) + DAY - 1;
        }

        @Override
        public Number getStartY(int series, int item) {
            return getY(series, item);
        }

        @Override
        public Number getEndY(int series, int item) {
            return getY(series, item);
        }

        @Override
        public List<IItemId> getItems(int item, int seriesId) {
            return null;
        }

        @Override
        public int[] getSeriesWithEvents(int item) {
            return counts.get(item).keySet().stream().mapToInt(Integer::intValue).toArray();
        }
    }

    private static class Recorder extends IpedStackedXYBarRenderer {
        private static final long serialVersionUID = 1L;
        final List<String> drawn = new ArrayList<>();

        Recorder() {
            super(null);
        }

        @Override
        public void drawItem(Graphics2D g2, XYItemRendererState state, Rectangle2D dataArea, PlotRenderingInfo info, XYPlot plot, ValueAxis domainAxis, ValueAxis rangeAxis, XYDataset dataset, int series, int item,
                CrosshairState crosshairState, int pass) {
            drawn.add(item + " " + series);
        }
    }

    private static void check(long from, long to, boolean inverted) {
        Days days = new Days();
        DateAxis axis = new DateAxis();
        axis.setRange(from, to);
        axis.setInverted(inverted);
        Recorder recorder = new Recorder();
        IpedXYPlot plot = new IpedXYPlot(null, days, axis, new NumberAxis(), recorder);
        Rectangle2D area = new Rectangle2D.Double(60, 10, 1000, 300);
        Graphics2D g2 = new BufferedImage(1100, 320, BufferedImage.TYPE_INT_RGB).createGraphics();
        plot.render(g2, area, 0, null, null);

        // all the combinations, with the limits of the drawn area in pixels
        List<String> expected = new ArrayList<>();
        int visible = 0;
        for (int item = 0; item < PERIODS; item++) {
            double x1 = axis.valueToJava2D(days.getStartXValue(0, item), area, plot.getDomainAxisEdge());
            double x2 = axis.valueToJava2D(days.getEndXValue(0, item), area, plot.getDomainAxisEdge());
            for (int series = 0; series < SERIES; series++) {
                if (Math.max(x1, x2) >= 0 && Math.min(x1, x2) <= 2 * area.getWidth() && days.getY(series, item) != null) {
                    expected.add(item + " " + series);
                    if (days.starts.get(item) <= to && days.starts.get(item) + DAY > from) {
                        visible++;
                    }
                }
            }
        }
        assertTrue(visible > 0);
        assertEquals(expected, recorder.drawn);
    }

    @Test
    public void testAllPeriodsInView() {
        check(0, PERIODS * DAY, false);
        check(0, PERIODS * DAY, true);
    }

    @Test
    public void testOnlyPeriodsInViewAreDrawn() {
        check(100 * DAY + 1, 120 * DAY + DAY / 2, false);
        check(100 * DAY + 1, 120 * DAY + DAY / 2, true);
    }

    @Test
    public void testRangeInsideOnePeriod() {
        check(200 * DAY + DAY / 4, 200 * DAY + DAY / 2, false);
        check(200 * DAY, 201 * DAY - 1, true);
    }
}
