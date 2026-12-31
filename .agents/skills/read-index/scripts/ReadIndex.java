// Shows the items of a case, their fields and the words of their text.
// It only reads the index: it doesn't change the case and doesn't open the evidence.

static final String USAGE = """
        Usage: java -cp "<release>/lib/*" ReadIndex.java <case> <command> [--max=<n>]

          fields [filters]             the fields of the items, how many items have each one and an example
          values <field> [filters]     the values of a field and how many items have each one
          list [fields] [filters]      a line for each item, with its id, these fields and the path
          show <id>                    all fields of an item and the words of its text

        """ + Filters.USAGE + """

        list shows how often it was found and the words around the first place. As a field of list, content shows the
        number of words.
        --max is the number of lines, or of words with show. Without it: 100.""";
static final int MAX_LENGTH = 1000;

int max = 100;
List<String> fields = new ArrayList<>();
Filters filters = new Filters();

void main(String[] args) throws IOException {
    List<String> rest = new ArrayList<>();
    for (String arg : args) {
        if (arg.startsWith("--max=")) {
            max = Integer.parseInt(arg.substring(6));
        } else if (rest.size() < 2) {
            rest.add(arg);
        } else if (!filters.add(arg)) {
            fields.add(Filters.name(arg));
        }
    }
    boolean valid = rest.size() == 2 && switch (rest.get(1)) {
        case "fields" -> fields.isEmpty();
        case "list" -> true;
        case "values" -> fields.size() == 1 && !fields.get(0).equals(Filters.TEXT);
        case "show" -> fields.size() == 1 && fields.get(0).matches("[0-9]+") && filters.isEmpty();
        default -> false;
    };
    if (!valid) {
        IO.println(USAGE);
        System.exit(2);
    }
    System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
    filters.print();
    Path folder = Path.of(rest.get(0));
    List<String> unfinished = CaseIndex.unfinishedEvidences(folder);
    if (!unfinished.isEmpty()) {
        IO.println("The processing of " + unfinished + " didn't finish: items can be missing.");
    }
    try (CaseIndex index = new CaseIndex(folder)) {
        if (rest.get(1).equals("show")) {
            show(index, Integer.parseInt(fields.get(0)));
            return;
        }
        for (String field : Stream.concat(fields.stream(), filters.fields().stream()).distinct().toList()) {
            if (!field.equals(Filters.TEXT) && index.spellings(List.of(field)).isEmpty()) {
                IO.println("No item has the field " + field);
            }
        }
        BitSet items = filters.find(index);
        BitSet treeNodes = index.treeNodes();
        treeNodes.and(items);
        IO.println("Items: " + items.cardinality() + (treeNodes.isEmpty() ? "" : " (" + treeNodes.cardinality() + " only for the tree: treeNode)")
                + (rest.get(1).equals("list") && items.cardinality() > max ? ", the first " + max + ":" : ""));
        switch (rest.get(1)) {
            case "fields" -> fields(index, items);
            case "values" -> values(index, items);
            case "list" -> list(index, items);
        }
    }
}

void fields(CaseIndex index, BitSet items) {
    class Use {
        final LongAdder items = new LongAdder();
        int doc = Integer.MAX_VALUE;
        String example;

        void add(int doc, String value) {
            items.increment();
            // the threads only have to wait for each other if this is the first item until now
            if (doc < this.doc) {
                synchronized (this) {
                    if (doc < this.doc) {
                        this.doc = doc;
                        example = value;
                    }
                }
            }
        }
    }
    Map<String, Use> uses = new ConcurrentHashMap<>();
    index.forEachItem(items, null, (doc, all) -> all.forEach((name, values) -> values.stream().filter(value -> !value.isEmpty()).findFirst()
            .ifPresent(value -> uses.computeIfAbsent(name, n -> new Use()).add(doc, value))));
    print("items\tfield\texample", uses.entrySet().stream().sorted(Comparator.comparing((Map.Entry<String, Use> use) -> -use.getValue().items.sum())
            .thenComparing(Map.Entry::getKey)).map(use -> use.getValue().items + "\t" + line(use.getKey(), MAX_LENGTH) + "\t" + line(use.getValue().example, 80)).toList());
}

void values(CaseIndex index, BitSet items) {
    Map<String, Integer> counts = new ConcurrentHashMap<>();
    index.forEachItem(items, fields, (doc, all) -> new HashSet<>(all.getOrDefault(fields.get(0), List.of("(none)")))
            .forEach(value -> counts.merge(value.isEmpty() ? "(none)" : value, 1, Integer::sum)));
    print("items\t" + fields.get(0), counts.entrySet().stream().sorted(Comparator.comparing((Map.Entry<String, Integer> count) -> -count.getValue())
            .thenComparing(Map.Entry::getKey)).map(count -> count.getValue() + "\t" + line(count.getKey(), MAX_LENGTH)).toList());
}

void list(CaseIndex index, BitSet items) throws IOException {
    BitSet shown = new BitSet();
    items.stream().limit(max).forEach(shown::set);
    Map<String, Map<Integer, String>> texts = new LinkedHashMap<>();
    if (fields.contains(Filters.TEXT)) {
        int[] words = index.wordCounts(shown);
        texts.put(Filters.TEXT, shown.stream().boxed().collect(Collectors.toMap(doc -> doc, doc -> words[doc] + " words")));
    }
    for (String text : filters.texts()) {
        texts.put(Filters.TEXT + "=" + text, index.hits(shown, text));
    }
    Set<String> columns = new LinkedHashSet<>(List.of("id"));
    columns.addAll(fields);
    columns.addAll(filters.fields());
    columns.addAll(texts.keySet());
    columns.remove("path");
    columns.add("path");
    IO.println(String.join("\t", columns));
    shown.stream().forEach(doc -> {
        Map<String, List<String>> all = index.fields(doc);
        IO.println(columns.stream().map(column -> texts.containsKey(column) ? texts.get(column).get(doc)
                : line(String.join(" | ", all.getOrDefault(column, List.of())), MAX_LENGTH)).collect(Collectors.joining("\t")));
    });
}

void show(CaseIndex index, int id) throws IOException {
    BitSet items = index.withId(id);
    if (items.isEmpty()) {
        IO.println("No item has the id " + id);
    }
    int[] counts = index.wordCounts(items);
    index.words(items, max).forEach((doc, words) -> {
        index.fields(doc).forEach((name, values) -> values.forEach(value -> IO.println(line(name + ": " + value, 10 * MAX_LENGTH))));
        IO.println(Filters.TEXT + ": " + counts[doc] + " words" + (counts[doc] > max ? ", the first " + max : ""));
        IO.println(String.join(" ", words));
    });
}

void print(String header, List<String> lines) {
    IO.println(header);
    lines.stream().limit(max).forEach(IO::println);
    if (lines.size() > max) {
        IO.println("... and " + (lines.size() - max) + " more");
    }
}

/** The text in one line, without control characters. */
String line(String text, int length) {
    text = text.replaceAll("[\\s\\p{Cc}]+", " ");
    return text.length() <= length ? text : text.substring(0, length) + "... (" + text.length() + " characters)";
}
