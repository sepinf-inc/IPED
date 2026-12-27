package iped.geo.parsers.kmlstore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.geotools.api.feature.simple.SimpleFeature;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;

import iped.geo.localization.Messages;
import iped.geo.parsers.GeofileParser;
import iped.utils.XMLUtil;

public class GPXFeatureListFactoryTest {

    private static final String GPX = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n"
            + "  <wpt lat=\"-15.5\" lon=\"-47.5\"><ele>1000</ele><time>2020-01-02T03:04:05Z</time>"
            + "<name>waypoint &amp; one</name><desc>first description</desc></wpt>\n"
            + "  <wpt lat=\"-16.5\" lon=\"-48.5\"><name>waypoint two</name></wpt>\n"
            + "  <trk><name>the track</name><trkseg>\n"
            + "    <trkpt lat=\"-15.1\" lon=\"-47.1\"><ele>1001</ele><time>2020-01-02T03:05:00Z</time></trkpt>\n"
            + "    <trkpt lat=\"-15.2\" lon=\"-47.2\"><ele>1002</ele><time>2020-01-02T03:06:00Z</time></trkpt>\n"
            + "  </trkseg></trk>\n"
            + "  <rte><name>the route</name>\n"
            + "    <rtept lat=\"-15.3\" lon=\"-47.3\"><ele>1003</ele><time>2020-01-02T03:07:00Z</time></rtept>\n"
            + "  </rte>\n"
            + "</gpx>\n";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File write(String name, String content) throws Exception {
        File file = folder.newFile(name);
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static InputStream xsl() {
        return GeofileParser.class.getResourceAsStream("gpxtokml.xsl");
    }

    @Test
    public void testSameKmlOfThePlainTransformerFactory() throws Exception {
        File gpx = write("test.gpx", GPX);
        File kml = folder.newFile("test.kml");
        GPXFeatureListFactory.xslTransform(gpx, kml, xsl());

        Document document = XMLUtil.newNonNSDocumentBuilder().parse(gpx);
        Transformer transformer = TransformerFactory.newInstance().newTransformer(new StreamSource(xsl()));
        transformer.setParameter("gpxXslt.dateTrailLabel", Messages.getString("gpxXslt.dateTrailLabel"));
        transformer.setParameter("gpxXslt.routeLabel", Messages.getString("gpxXslt.routeLabel"));
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        transformer.transform(new DOMSource(document), new StreamResult(expected));

        String result = new String(Files.readAllBytes(kml.toPath()), StandardCharsets.UTF_8);
        assertEquals(expected.toString("UTF-8"), result);
        assertTrue(result.contains("<name>waypoint &amp; one</name>"));
        assertTrue(result.contains("<coordinates>-47.5,-15.5,1000</coordinates>"));
        assertTrue(result.contains("<name>the track</name>"));
    }

    @Test
    public void testFeaturesOfGpx() throws Exception {
        File gpx = write("test.gpx", GPX);
        List<Object> features = new GPXFeatureListFactory().parseFeatureList(gpx);

        // two waypoints, the track and the route
        assertEquals(4, features.size());
        SimpleFeature waypoint = (SimpleFeature) features.get(0);
        assertEquals("waypoint & one", waypoint.getAttribute("name"));
        assertEquals("first description", waypoint.getAttribute("description"));
        assertTrue(features.get(2) instanceof Folder);
        assertTrue(features.get(3) instanceof Folder);
    }

    @Test
    public void testExternalEntityOfGpxIsNotLoaded() throws Exception {
        File secret = write("secret.txt", "content of another file");
        String doctype = "<!DOCTYPE gpx [<!ENTITY internal \"internal value\">"
                + "<!ENTITY external SYSTEM \"" + secret.toURI() + "\">]>\n";
        String content = GPX.replace("<gpx ", doctype + "<gpx ").replace("waypoint two", "two &internal; &external;");
        File gpx = write("test.gpx", content);
        File kml = folder.newFile("test.kml");
        GPXFeatureListFactory.xslTransform(gpx, kml, xsl());

        String result = new String(Files.readAllBytes(kml.toPath()), StandardCharsets.UTF_8);
        assertTrue(result.contains("two internal value"));
        assertFalse(result.contains("content of another file"));
        assertTrue(result.contains("<name>the route"));
    }

    @Test
    public void testExternalEntityOfKmlIsNotLoaded() throws Exception {
        File secret = write("secret.txt", "content of another file");
        String kml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE kml [<!ENTITY internal \"internal value\">"
                + "<!ENTITY external SYSTEM \"" + secret.toURI() + "\">]>\n"
                + "<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n"
                + "<Placemark><name>place &internal; &external;</name><description>the description</description>"
                + "<Point><coordinates>-47.5,-15.5,1000</coordinates></Point></Placemark>\n"
                + "<Placemark><name>second place</name><Point><coordinates>-48.5,-16.5</coordinates></Point></Placemark>\n"
                + "</Document></kml>\n";
        List<Object> features = new KMLFeatureListFactory().parseFeatureList(write("test.kml", kml));

        assertEquals(2, features.size());
        SimpleFeature place = (SimpleFeature) features.get(0);
        assertEquals("place internal value", place.getAttribute("name").toString().trim());
        assertEquals("the description", place.getAttribute("description"));
        assertEquals("second place", ((SimpleFeature) features.get(1)).getAttribute("name"));
    }
}
