import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The filters of a command line. An item must pass all of them. */
public class Filters {

    public static final String USAGE = """
            A filter is <field>=<regular expression>. It takes the items with a value of the field that contains a match,
            in upper or lower case, and <field>!=<regular expression> takes all the others. <field>= takes the items that
            have a value there, <field>!= those without one. An item must pass all filters.
            The field content is the text of the item. content=<text> isn't a regular expression: it takes the items in
            which IPED finds content:"<text>".""";
    public static final String TEXT = "content";

    private record Filter(String field, boolean negated, String value) {
    }

    private final List<Filter> filters = new ArrayList<>();

    /** Returns false if this argument isn't a filter. */
    public boolean add(String arg) {
        int equal = arg.indexOf('=');
        if (equal <= 0) {
            return false;
        }
        boolean negated = arg.charAt(equal - 1) == '!';
        filters.add(new Filter(name(arg.substring(0, negated ? equal - 1 : equal)), negated, arg.substring(equal + 1)));
        return true;
    }

    /** The name of a field ignores upper and lower case, also the one of the text. */
    public static String name(String field) {
        return field.equalsIgnoreCase(TEXT) ? TEXT : field;
    }

    public boolean isEmpty() {
        return filters.isEmpty();
    }

    /** The fields of the filters, without the text. */
    public Set<String> fields() {
        Set<String> fields = new LinkedHashSet<>();
        filters.stream().map(Filter::field).filter(field -> !field.equals(TEXT)).forEach(fields::add);
        return fields;
    }

    /** The texts that the items must contain. */
    public List<String> texts() {
        return filters.stream().filter(filter -> filter.field.equals(TEXT) && !filter.negated && !filter.value.isEmpty())
                .map(filter -> withLetters(filter.value)).toList();
    }

    /** The shell and Java can change the filters before they arrive here, which would give wrong results without an error. */
    public void print() {
        filters.forEach(filter -> IO.println("Filter: " + filter.field + (filter.negated ? "!=" : "=") + filter.value));
        String encoding = System.getProperty("sun.jnu.encoding");
        if (!"UTF-8".equalsIgnoreCase(encoding) && filters.stream().anyMatch(filter -> filter.value.matches(".*[?\uFFFD].*"))) {
            IO.println("If you didn't write a ?: it is a letter that Java can't receive in the encoding " + encoding
                    + ". Write such letters as \\u0434, for example.");
        }
    }

    /** The document numbers of the items that pass all filters. */
    public BitSet find(CaseIndex index) throws IOException {
        record Check(String field, boolean negated, Predicate<String> match) {
        }
        BitSet items = index.items();
        List<Check> checks = new ArrayList<>();
        for (Filter filter : filters) {
            if (!filter.field.equals(TEXT)) {
                Pattern pattern = Pattern.compile(filter.value, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                // IPED stores some fields of all items, also without a value
                checks.add(new Check(filter.field, filter.negated, filter.value.isEmpty() ? value -> !value.isEmpty() : pattern.asPredicate()));
            } else if (filter.negated) {
                items.andNot(withText(index, filter.value));
            } else {
                items.and(withText(index, filter.value));
            }
        }
        if (checks.isEmpty()) {
            return items;
        }
        // only the items that are left have to be read
        BitSet passed = new BitSet();
        index.forEachItem(items, fields(), (doc, fields) -> {
            if (checks.stream().allMatch(check -> check.negated != fields.getOrDefault(check.field, List.of()).stream().anyMatch(check.match))) {
                synchronized (passed) {
                    passed.set(doc);
                }
            }
        });
        return passed;
    }

    /** The items with this text, or with any text if it is empty. */
    private static BitSet withText(CaseIndex index, String text) throws IOException {
        if (!text.isEmpty()) {
            return index.find(withLetters(text));
        }
        int[] words = index.wordCounts(null);
        BitSet found = new BitSet();
        for (int doc = 0; doc < words.length; doc++) {
            found.set(doc, words[doc] > 0);
        }
        return found;
    }

    /** Regular expressions know letters written like \u0434, a text doesn't. */
    private static String withLetters(String text) {
        return Pattern.compile("\\\\u(\\p{XDigit}{4})").matcher(text)
                .replaceAll(match -> Matcher.quoteReplacement(Character.toString(Integer.parseInt(match.group(1), 16))));
    }
}
