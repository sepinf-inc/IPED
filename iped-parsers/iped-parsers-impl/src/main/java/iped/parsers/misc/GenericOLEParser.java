package iped.parsers.misc;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.Set;

import org.apache.poi.hpsf.Property;
import org.apache.poi.hpsf.PropertySet;
import org.apache.poi.hpsf.Section;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.standard.RawStringParser;
import iped.parsers.util.EmbeddedDocuments;
import iped.utils.IOUtil;

@TikaComponent(name = "iped-generic-ole-parser", spi = false)
public class GenericOLEParser extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;
    private static Set<MediaType> SUPPORTED_MIMES = MediaType.set("application/x-tika-msoffice");

    private static final int MAX_SIZE_TO_LOAD = 1 << 27;

    private final RawStringParser rawParser = new RawStringParser();

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_MIMES;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        File file = stream.getFile();
        POIFSFileSystem poiFS = null;
        FileInputStream fis = null;
        if (file.length() <= MAX_SIZE_TO_LOAD) {
            fis = new FileInputStream(file);
            // 50x faster than loading from file, see POI-64322
            poiFS = new POIFSFileSystem(fis);
        } else {
            poiFS = new POIFSFileSystem(file);
        }
        try {
            recurseDir(poiFS.getRoot(), extractor, xhtml, context);

            rawParser.parse(stream, handler, metadata, context);

        } finally {
            IOUtil.closeQuietly(poiFS);
            IOUtil.closeQuietly(fis);
            xhtml.endDocument();
        }

    }

    private void recurseDir(DirectoryEntry dir, EmbeddedDocumentExtractor extractor, XHTMLContentHandler handler, ParseContext context) {
        for (Entry entry : dir) {
            try {
                if (entry instanceof DirectoryEntry) {
                    // System.out.println("dir=" + entry.getName());
                    recurseDir((DirectoryEntry) entry, extractor, handler, context);
                }
                if (entry instanceof DocumentEntry) {
                    // System.out.println("doc=" + entry.getName());
                    DocumentEntry de = (DocumentEntry) entry;
                    try (DocumentInputStream dis = new DocumentInputStream(de)) {
                        Metadata metadata = new Metadata();
                        metadata.add(TikaCoreProperties.TITLE, de.getName());

                        if (PropertySet.isPropertySetStream(dis)) {
                            dis.mark(10000000);
                            PropertySet ps = null;
                            try {
                                ps = new PropertySet(dis);

                            } catch (UnsupportedEncodingException e) {
                                // ignore
                            }
                            if (ps != null) {
                                for (Section section : ps.getSections())
                                    for (Property p : section.getProperties()) {
                                        String prop = section.getDictionary() != null
                                                ? section.getDictionary().get(p.getID())
                                                : String.valueOf(p.getID());
                                        if (p.getValue() != null)
                                            metadata.add("property_" + prop, p.getValue().toString());
                                    }
                            }
                            dis.reset();
                        }
                        /*
                         * if(de instanceof POIFSViewable) { List<String> props =
                         * POIFSViewEngine.inspectViewable(de, true, 4, " "); for(String prop : props)
                         * metadata.add("oleProp", prop); }
                         */
                        EmbeddedDocuments.parseEmbedded(extractor, dis, handler, metadata, context, true);
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }

        }

    }

}
