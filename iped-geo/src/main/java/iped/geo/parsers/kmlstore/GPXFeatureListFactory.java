package iped.geo.parsers.kmlstore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.utils.XMLReaderUtils;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;

import iped.geo.localization.Messages;
import iped.geo.parsers.GeofileParser;
import iped.utils.XMLUtil;

public class GPXFeatureListFactory implements FeatureListFactory {

    @Override
    public boolean canParse(String mimeType) {
        return GeofileParser.GPX_MIME.toString().equals(mimeType);
    }

    @Override
    public List<Object> parseFeatureList(File file) throws IOException {
        try (TemporaryResources tmp = new TemporaryResources()) {
            File srcFile = tmp.createTemporaryFile();
            xslTransform(file, srcFile, GeofileParser.class.getResourceAsStream("gpxtokml.xsl"));

            return KMLParser.parse(srcFile);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    public static void xslTransform(File srcFile, File destFile, InputStream xslStream)
            throws ParserConfigurationException, FileNotFoundException, SAXException, IOException, TransformerException, TikaException {
        // gpxtokml.xsl matches the GPX elements without namespace
        DocumentBuilder builder = XMLUtil.newNonNSDocumentBuilder();
        Document document;
        try (InputStream is = new FileInputStream(srcFile)) {
            document = builder.parse(is);
        }
        // secure processing: no extension functions nor external resources
        TransformerFactory tFactory = XMLReaderUtils.getTransformerFactory();
        StreamSource stylesource = new StreamSource(xslStream);
        Transformer transformer = tFactory.newTransformer(stylesource);
        transformer.setParameter("gpxXslt.dateTrailLabel", Messages.getString("gpxXslt.dateTrailLabel"));
        transformer.setParameter("gpxXslt.routeLabel", Messages.getString("gpxXslt.routeLabel"));
        DOMSource source = new DOMSource(document);
        StreamResult result = new StreamResult(destFile);
        transformer.transform(source, result);
    }

}
