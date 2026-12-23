package iped.parsers.fork;

import java.io.DataInputStream;
import java.io.DataOutputStream;

import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.IdentityHtmlMapper;
import org.apache.tika.parser.html.JsoupFilter;

import iped.parsers.util.HtmlHeadFilter;

public class ParseContextProxy extends ParseContext implements ForkProxy {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    private final ParseContext context;
    private transient DataInputStream input;
    private transient DataOutputStream output;

    public ParseContextProxy() {
        this.context = new ParseContext();
    }

    public ParseContextProxy(ParseContext context) {
        this.context = context;
    }

    @Override
    public void init(DataInputStream input, DataOutputStream output) {
        this.input = input;
        this.output = output;

        // Tratamento p/ acentos de subitens de ZIP
        context.set(ArchiveStreamFactory.class, new ArchiveStreamFactory("Cp850")); //$NON-NLS-1$
        // Indexa conteudo de todos os elementos de HTMLs, como script, etc
        context.set(HtmlMapper.class, IdentityHtmlMapper.INSTANCE);
        // reads the title and the meta tags of HTML that has something before the markup, and
        // the scripts of the head
        context.set(JsoupFilter.class, HtmlHeadFilter.INSTANCE);
        // we have seen very large records in valid docs
        org.apache.poi.hpsf.CodePageString.setMaxRecordLength(512_000);
    }

    public <T> void set(Class<T> key, T value) {
        context.set(key, value);
    }

    public <T> T get(Class<T> key) {
        T obj = context.get(key);
        if (obj instanceof ForkProxy) {
            ((ForkProxy) obj).init(input, output);
        }
        return obj;
    }

}
