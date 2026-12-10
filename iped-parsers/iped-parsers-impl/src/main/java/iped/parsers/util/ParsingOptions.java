package iped.parsers.util;

import java.io.Serializable;
import java.util.List;

import org.apache.tika.parser.ParseContext;

import iped.parsers.misc.PDFTextOptions;
import iped.parsers.standard.RawStringOptions;

/**
 * The options that parsers take from the {@link ParseContext}, each one in an
 * immutable and serializable object of its own class, e.g.
 * {@link RawStringOptions}. They are put in the contexts by who starts the
 * parsing and must be kept in the contexts derived from them: the ones created
 * by a parser to parse part of its content and the one sent to an external
 * parsing process.
 */
public final class ParsingOptions {

    /** Classes of all the option objects, the keys of the context. */
    private static final List<Class<? extends Serializable>> TYPES = List.of(RawStringOptions.class,
            PDFTextOptions.class);

    private ParsingOptions() {
    }

    /**
     * Copies the options from a context to another one. Options absent in the
     * source are not changed in the destination.
     *
     * @param from
     *            context with the options, may be null
     * @param to
     *            context that receives them
     */
    public static void copy(ParseContext from, ParseContext to) {
        if (from == null) {
            return;
        }
        for (Class<? extends Serializable> type : TYPES) {
            copy(type, from, to);
        }
    }

    private static <T> void copy(Class<T> type, ParseContext from, ParseContext to) {
        T options = from.get(type);
        if (options != null) {
            to.set(type, options);
        }
    }

    /**
     * @return a new context with only the options of the given one, to be filled
     *         by a parser that parses part of its content apart
     */
    public static ParseContext newContext(ParseContext parent) {
        ParseContext context = new ParseContext();
        copy(parent, context);
        return context;
    }
}
