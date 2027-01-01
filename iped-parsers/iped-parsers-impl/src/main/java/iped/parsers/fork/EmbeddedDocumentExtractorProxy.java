package iped.parsers.fork;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.NotSerializableException;
import java.util.ArrayList;
import java.util.List;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.io.TikaInputStream;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.EmbeddedDocuments;

public class EmbeddedDocumentExtractorProxy implements EmbeddedDocumentExtractor, ForkProxy {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    private static final int STREAM = 1;

    private static final int HANDLER = 2;

    private static final int METADATA = 3;

    private final int resource;

    private transient DataInputStream input;

    private transient DataOutputStream output;

    public EmbeddedDocumentExtractorProxy(int resource) {
        this.resource = resource;
    }

    @Override
    public void init(DataInputStream input, DataOutputStream output) {
        this.input = input;
        this.output = output;
    }

    @Override
    public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
        return true;
    }

    @Override
    public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
            throws SAXException, IOException {

        // System.err.println(count++);

        InputStream content = getContent(stream);

        try {
            // needed to update progress
            handler.characters("".toCharArray(), 0, 0);

            output.writeByte(ForkServer.RESOURCE);
            output.writeByte(resource);

            List<ForkResource> r = new ArrayList<>();

            sendObject(content, r);
            sendObject(metadata, r);

            waitForResponse(r);

        } catch (Exception e) {
            // do not throw exception with embedded doc to not interrupt parent doc parsing
            // throw new IOException(e);
            e.printStackTrace();
        }

    }

    /**
     * The main process only gets the bytes of the stream. A document embedded in an
     * OLE2 document has none, only its open container.
     */
    private static InputStream getContent(TikaInputStream stream) {
        try {
            InputStream file = EmbeddedDocuments.getPOIFSInputStream(stream);
            return file != null ? file : stream;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            // damaged or too large: the main process creates an empty item
            e.printStackTrace();
            return stream;
        }
    }

    private void sendObject(Object object, List<ForkResource> resources) throws IOException, TikaException {
        int n = resources.size();
        if (object instanceof InputStream) {
            resources.add(new InputStreamResource2((InputStream) object));
            object = new InputStreamProxy2(n, null);

        } else if (object instanceof ContentHandler) {
            resources.add(new ContentHandlerResource2((ContentHandler) object));
            object = new ContentHandlerProxy2(n);
        }

        try {
            ForkObjectInputStream.sendObject(object, output);

        } catch (NotSerializableException nse) {
            // Build a more friendly error message for this
            throw new TikaException(
                    "Unable to serialize " + object.getClass().getSimpleName() + " to pass to the Forked Parser", nse);
        }

        waitForResponse(resources);
    }

    private Throwable waitForResponse(List<ForkResource> resources) throws IOException {
        output.flush();
        while (true) {
            int type = input.read();
            if (type == -1) {
                throw new IOException("Lost connection to a forked client process");
            } else if (type == ForkServer.RESOURCE) {
                ForkResource resource = resources.get(input.readUnsignedByte());
                resource.process(input, output);
            } else if ((byte) type == ForkServer.ERROR) {
                throw new IOException("Error waiting response from fork client");
            } else {
                return null;
            }
        }
    }

}
