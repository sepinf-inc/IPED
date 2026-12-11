package iped.parsers.emule;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.List;
import java.util.Scanner;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import iped.parsers.emule.data.ECollection;
import iped.parsers.emule.data.ECollectionFile;
import iped.parsers.emule.data.ED2KURLCollection;
import iped.parsers.emule.data.ED2KURLCollectionFile;
import iped.parsers.emule.data.EmuleCollection;
import iped.parsers.util.ChildPornHashLookup;
import iped.parsers.util.Messages;
import iped.properties.ExtraProperties;

/*
 * Emule collections are files with collections of links to emule urls to download.
 * 
 */

public class EmuleCollectionParser extends AbstractParser {
    public static final String EMULE_COLLECTION_MIME_TYPE = "application/x-emule-collection";
    private static final Set<MediaType> SUPPORTED_TYPES = Collections.singleton(MediaType.parse(EMULE_COLLECTION_MIME_TYPE));
    private static final long MAX_FILE_SIZE = 100 * 1024 * 1024;

    static String ED2K_URL_REGEX = "(ed2k://)\\|file\\|(?<filename>[^\\|]*)\\|(?<size>[^\\|]*)\\|(?<hash>[^\\|]*)\\|";

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext arg0) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context) throws IOException, SAXException, TikaException {
        final DateFormat df = new SimpleDateFormat(Messages.getString("KnownMetParser.DataFormat"));
        df.setTimeZone(TimeZone.getTimeZone("GMT+0"));

        TemporaryResources tmp = new TemporaryResources();
        try {
            TikaInputStream tikaStream = TikaInputStream.get(stream, tmp);
            long size = tikaStream.getLength();
            if (size > MAX_FILE_SIZE)
                throw new TikaException("EmuleCollection is too big (" + size + " bytes): maximum supported size to parse is " + MAX_FILE_SIZE + " bytes");
            ByteBuffer bb = ByteBuffer.wrap(tikaStream.readAllBytes());
            ECollection collection = null;
            try {
                collection = EmuleCollection.loadCollectionFile(bb);
                List<ECollectionFile> files = collection.getFiles();
                if (files.size() <= 0) {
                    collection = null;
                }
            } catch (Exception e) {
                collection = null;
            }

            if (collection == null) {// tries to find ed2k urls with regex

                collection = new ED2KURLCollection(metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
                List<ECollectionFile> files = collection.getFiles();

                Pattern p = Pattern.compile(ED2K_URL_REGEX);
                Scanner sc = new Scanner(new ByteArrayInputStream(bb.array()), "UTF-8");
                StringBuilder input = new StringBuilder();
                while (sc.hasNextLine()) {
                    input.append(sc.nextLine());
                }

                Matcher m = p.matcher(input);
                while (m.find()) {
                    files.add(new ED2KURLCollectionFile(m.group("filename"), m.group("hash"), m.group("size")));
                }

                if (files.size() <= 0) {
                    collection = null;
                }
            }
            if (collection != null) {
                parse(collection, handler, metadata, context);
            }

        } finally {
            tmp.dispose();
        }

    }

    public void parse(ECollection collection, ContentHandler handler, Metadata metadata, ParseContext context) throws IOException, SAXException, TikaException {
        metadata.set(HttpHeaders.CONTENT_TYPE, EMULE_COLLECTION_MIME_TYPE);
        metadata.remove(TikaCoreProperties.RESOURCE_NAME_KEY);

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        xhtml.startElement("style");
        xhtml.characters(".dt {border-collapse: collapse; border-style: solid; font-family: Arial, sans-serif; width: 1800px; margin-right: 32px; margin-bottom: 32px; width: 100%;  } "
                + ".rh { font-weight: bold; text-align: center; background-color:#AAAAEE; vertical-align: middle; word-wrap: break-word;} "
                + ".ra { vertical-align: middle; } "
                + ".rb { background-color:#E7E7F0; vertical-align: middle; } "
                + ".rr { background-color:#E77770; vertical-align: middle; } "
                + ".hashtd { text-align:center; } "
                + ".sizetd { text-align:right; } "
                + "th { border-style: solid; border-width:1px; width:fit-content;}"
                + "td { border-style: solid; border-width:1px; width:fit-content;}"
                + ".nametd { word-wrap: break-word; width:70% }"
                + ".s { border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 80px; } "
                + ".e { border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 140px; font-family: monospace; } "
                + ".a { border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 110px; } "
                + ".b { border: solid; border-width: thin; padding: 3px; text-align: left; vertical-align: middle; word-wrap: break-word; word-break: break-all; width: 420px; } "
                + ".c { border: solid; border-width: thin; padding: 3px; text-align: right; vertical-align: middle; word-wrap: break-word;  width: 110px; }");
        xhtml.endElement("style");
        xhtml.newline();

        xhtml.startElement("p");
        xhtml.characters(collection.getName());
        xhtml.endElement("p");
        xhtml.newline();

        List<ECollectionFile> files = collection.getFiles();
        xhtml.startElement("table", "class", "dt");

        xhtml.startElement("tr");

        AttributesImpl attributes = new AttributesImpl();
        attributes.addAttribute("", "class", "class", "CDATA", "rh");
        xhtml.startElement("th", attributes);
        xhtml.characters(Messages.getString("KnownMetParser.Seq"));
        xhtml.endElement("th");

        attributes = new AttributesImpl();
        attributes.addAttribute("", "class", "class", "CDATA", "rh");
        xhtml.startElement("th", attributes);
        xhtml.characters(Messages.getString("KnownMetParser.Name"));
        xhtml.endElement("th");

        attributes = new AttributesImpl();
        attributes.addAttribute("", "class", "class", "CDATA", "rh");
        xhtml.startElement("th", attributes);
        xhtml.characters(Messages.getString("KnownMetParser.Hash"));
        xhtml.endElement("th");

        attributes = new AttributesImpl();
        attributes.addAttribute("", "class", "class", "CDATA", "rh");
        xhtml.startElement("th", attributes);
        xhtml.characters(Messages.getString("KnownMetParser.Size"));
        xhtml.endElement("th");

        xhtml.endElement("tr");


        int i = 0;
        String linkedItens = "";

        long totalSize = 0;
        for (ECollectionFile cf : files) {
            String trClass = "ra";

            String hashStr = cf.getHashStr();
            List<String> hashset = null;
            if (hashStr != null && hashStr.length() == 32) {
                linkedItens += " || " + KnownMetParser.EDONKEY + ":" + hashStr;


                hashset = ChildPornHashLookup.lookupHash(KnownMetParser.EDONKEY, hashStr);
            }

            if (hashset != null && hashset.size() > 0) {
                trClass = "rr";
            }
            attributes = new AttributesImpl();
            attributes.addAttribute("", "class", "class", "CDATA", trClass);
            xhtml.startElement("tr", attributes);

            xhtml.startElement("td");
            xhtml.characters(Integer.toString(i + 1));
            xhtml.endElement("td");

            attributes = new AttributesImpl();
            attributes.addAttribute("", "class", "class", "CDATA", "nametd");
            xhtml.startElement("td", attributes);
            xhtml.characters(cf.getName());
            xhtml.endElement("td");

            attributes = new AttributesImpl();
            attributes.addAttribute("", "class", "class", "CDATA", "hashtd");
            xhtml.startElement("td", attributes);
            xhtml.characters(cf.getHashStr());
            if (hashset != null && hashset.size() > 0) {
                xhtml.newline();
                xhtml.characters(hashset.toString());
            }
            xhtml.endElement("td");

            attributes = new AttributesImpl();
            attributes.addAttribute("", "class", "class", "CDATA", "sizetd");
            xhtml.startElement("td", attributes);
            xhtml.characters(Long.toString(cf.getSize()));
            totalSize+=cf.getSize();
            xhtml.endElement("td");

            xhtml.endElement("tr");
            i++;
        }
        if (linkedItens != "") {
            linkedItens = linkedItens.substring(3);
            metadata.add(ExtraProperties.LINKED_ITEMS, linkedItens);
        }
        xhtml.endElement("table");
        xhtml.startElement("p");
        xhtml.characters(Messages.getString("EmuleCollectionParser.CollectionTotalSize") + totalSize);
        xhtml.endElement("p");
        xhtml.endDocument();
    }
}
