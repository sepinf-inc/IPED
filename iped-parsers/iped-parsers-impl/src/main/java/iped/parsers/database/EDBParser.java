package iped.parsers.database;

import iped.utils.CharsetUtil;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashMap;
import java.util.Set;

import org.apache.commons.codec.DecoderException;
import org.apache.commons.codec.binary.Hex;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.standard.RawStringParser;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.Util;
import iped.properties.ExtraProperties;
import iped.utils.SimpleHTMLEncoder;

public class EDBParser extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1938967091470933178L;

    public static final MediaType EDB = MediaType.application("x-edb");

    private static Logger LOGGER = LoggerFactory.getLogger(EDBParser.class);
    private static Set<MediaType> SUPPORTED_TYPES = Collections.singleton(EDB);
    private static String TOOL_NAME = "esedbexport";
    private static String OUT_SUFFIX = ".export";
    private static boolean tested = false;
    private static String TABLE_PREFIX = "Table";

    private RawStringParser rawParser = new RawStringParser();

    public static final String TOOL_PATH_PROP = TOOL_NAME + ".path";
    private String TOOL_PATH = System.getProperty(TOOL_PATH_PROP, "");

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {

        synchronized (this.getClass()) {
            if (!tested)
                try {
                    String[] cmd = { TOOL_PATH + TOOL_NAME, "-V" };
                    Process p = Runtime.getRuntime().exec(cmd);
                    p.waitFor();
                    if (p.exitValue() != 0)
                        throw new Exception();

                } catch (Exception e) {
                    LOGGER.error("Error testing esedbexport (libesedb): EDB databases will NOT be parsed!");
                    SUPPORTED_TYPES = Collections.EMPTY_SET;
                }
            tested = true;
        }

        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                new ParsingEmbeddedDocumentExtractor(context));

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        TemporaryResources tmp = new TemporaryResources();
        File file = null;
        try {
            TikaInputStream tis = TikaInputStream.get(stream, tmp);
            file = tis.getFile();

            // indexa strings brutas como garantia, caso expansão seja incompleta
            rawParser.parse(tis, handler, metadata, context);

            File tmpFile = tmp.createTemporaryFile();

            String[] cmd = { TOOL_PATH + TOOL_NAME, "-t", tmpFile.getAbsolutePath(), file.getAbsolutePath() };
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();

            try {
                // p.waitFor();
                Util.waitFor(p, xhtml);

            } catch (InterruptedException e) {
                p.destroyForcibly();
                throw new TikaException(this.getClass().getSimpleName() + " interrupted", e);
            }

            File tmpDir = new File(tmpFile.getAbsolutePath() + OUT_SUFFIX);
            File[] tables = tmpDir.listFiles();
            if (tables != null)
                for (File table : tables) {

                    Metadata tableMetadata = new Metadata();
                    tableMetadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, TABLE_PREFIX + "-" + table.getName());
                    tableMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    if (metadata.get(Metadata.CONTENT_TYPE).endsWith("x-webcache"))
                        tableMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, "application/x-webcache-table");

                    if (extractor.shouldParseEmbedded(tableMetadata)) {
                        File htmlTable = processTable(table, tmp, extractor, xhtml);
                        try (InputStream is = new FileInputStream(htmlTable)) {
                            extractor.parseEmbedded(is, xhtml, tableMetadata, true);
                        }
                    }
                    table.delete();
                }
            tmpDir.delete();

        } catch (Exception e) {
            if (e instanceof IOException && file == null)
                throw (IOException) e;
            e.printStackTrace();
            throw new TikaException("EDBParser error", e);

        } finally {
            tmp.close();
        }

        xhtml.endDocument();

    }

    private File processTable(File tabFile, TemporaryResources tmp, EmbeddedDocumentExtractor extractor,
            ContentHandler handler) throws IOException, SAXException {
        Charset charset = Charset.forName("UTF-8");
        File html = tmp.createTemporaryFile();
        try (BufferedReader reader = new BufferedReader(new FileReader(tabFile, CharsetUtil.NATIVE));
                BufferedWriter writer = new BufferedWriter(
                        new OutputStreamWriter(new FileOutputStream(html), charset));) {
            writer.write("<html>");
            writer.write("<!--EDB Extracted Table-->");
            writer.write("<head>");
            writer.write("<meta http-equiv=\"content-type\" content=\"text/html; charset=" + charset + "\" />");

            // Torna renderização mto mais lenta
            /*
             * writer.println("<style>"); writer.
             * println("table {border-collapse: collapse; table-layout:fixed;} table, td, th {border: 1px solid black; word-wrap:break-word;}"
             * ); writer.println("</style>");
             */

            writer.write("</head>");

            writer.write("<body>");
            writer.write("<table>\n");

            String line;
            int row = 0;
            boolean header = true;
            HashMap<Integer, String> colnames = new HashMap<Integer, String>();
            while ((line = reader.readLine()) != null) {
                writer.write("<tr>");
                String[] values = line.split("\t");
                for (int i = 0; i < values.length; i++) {
                    String value = values[i].trim();
                    writer.write("<td>");
                    if (header) {
                        writer.write("<b>");
                        colnames.put(i, value);
                    }

                    if (value.length() <= 128 || !isHexBinary(value))
                        writer.write(SimpleHTMLEncoder.htmlEncode(value));
                    else {
                        String name = TABLE_PREFIX + "_" + tabFile.getName() + "_col-" + colnames.get(i) + "_row" + row
                                + ".data";
                        writer.write(SimpleHTMLEncoder.htmlEncode(name));

                        Metadata meta = new Metadata();
                        meta.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
                        try (InputStream is = new ByteArrayInputStream(Hex.decodeHex(value.toCharArray()))) {
                            extractor.parseEmbedded(is, handler, meta, true);

                        } catch (DecoderException e) {
                            e.printStackTrace();
                        }
                    }
                    if (header)
                        writer.write("</b>");
                    writer.write("</td>");
                }
                writer.write("</tr>\n");
                header = false;
                row++;
            }
            writer.write("</table>");
            writer.write("</body>");
            writer.write("</html>");
        }

        return html;
    }

    private boolean isHexBinary(String data) {
        if (data.length() % 2 != 0)
            return false;
        int max = data.length() > 1000 ? 1000 : data.length();
        for (int i = 0; i < max; i++) {
            char c = data.charAt(i);
            if (c < '0' || (c > '9' && c < 'a') || c > 'f')
                return false;
        }
        return true;
    }

}
