package iped.parsers.fork;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.xml.sax.ContentHandler;

import iped.parsers.util.EmbeddedDocuments;

public class EmbeddedDocumentExtractorResource implements ForkResource {

    private EmbeddedDocumentExtractor extractor;
    private ContentHandler handler;
    private ParseContext context;

    public EmbeddedDocumentExtractorResource(EmbeddedDocumentExtractor extractor, ContentHandler handler,
            ParseContext context) {
        this.extractor = extractor;
        this.handler = handler;
        this.context = context;
    }

    @Override
    public Throwable process(DataInputStream input, DataOutputStream output) throws IOException {

        // int type = input.readUnsignedByte();

        try {
            InputStream is = (InputStream) readObject(input, output);
            Metadata metadata = (Metadata) readObject(input, output);

            EmbeddedDocuments.parseEmbedded(extractor, is, handler, metadata, context, true);
            output.write(ForkServer.DONE);

        } catch (Exception e) {
            output.write(ForkServer.ERROR);
            e.printStackTrace();
            return e;
        } finally {
            output.flush();
        }

        return null;
    }

    private Object readObject(DataInputStream input, DataOutputStream output)
            throws IOException, ClassNotFoundException {
        Object object = ForkObjectInputStream.readObject(input, this.getClass().getClassLoader());
        if (object instanceof ForkProxy) {
            ((ForkProxy) object).init(input, output);
        }

        // Tell the parent process that we successfully received this object
        output.writeByte(ForkServer.DONE);
        output.flush();

        return object;
    }

}
