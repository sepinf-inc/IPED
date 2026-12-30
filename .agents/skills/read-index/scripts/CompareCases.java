// Compares two cases made from the same evidence: the items, all their stored fields and the words of their text.
// It only reads the indexes: it doesn't change the cases and doesn't open the evidence.

static final String USAGE = """
        Usage: java -cp "<release>/lib/*" CompareCases.java <case> <other case> [fields] [filters] [--max=<n>]

        Without fields, all stored fields and the text (content) are compared. With filters, only the items that pass them
        in at least one of the cases.

        """ + Filters.USAGE + """

        --max is the number of items to list that are only in one of the cases, and of items with differences. Without it: 20.
        The exit code is 0 if the cases are the same, 1 if they are different and 2 if they can't be compared.""";

/** Each run gives new values to these fields. The parent is compared by its parentTrackId. */
static final List<String> IDS_OF_THE_RUN = List.of("id", "parentId", "evidenceUUID", "globalId", "isBackupFrom");
/** The items above an item, up to the evidence. Their ids are new too, but their paths can be compared. */
static final String ANCESTORS = "parentIds";
/** Longer texts are compared, but their first difference isn't shown. */
static final int MAX_WORDS = 1_000_000;
static final int MAX_LENGTH = 150;
/** Larger than all characters: with 31, as in String.hashCode(), "0P" and "11" would be the same. */
static final long HASH_FACTOR = 0x100000001B3L;

record Item(int doc, String path, String hash, String trackId, long fields, long text) {
}

record Pair(Item a, Item b) {
}

record Difference(Pair pair, Set<String> fields) {
}

class Case {
    final String name;
    final CaseIndex index;
    final BitSet passed;
    /** The names of the compared fields as they are written in this case, with the number of items. */
    final Map<String, LongAdder> names = new ConcurrentHashMap<>();
    final long[] pathNumbers;
    final int[] words;
    List<Item> items = new ArrayList<>();

    /** Reads these items of the case. Those that didn't pass the filters are only partners for items of the other case. */
    Case(String name, CaseIndex index, BitSet passed, BitSet items) throws IOException {
        this.name = name;
        this.index = index;
        this.passed = passed;
        pathNumbers = isCompared(ANCESTORS) ? index.pathNumbers() : new long[0];
        words = new int[index.maxDoc()];
        long[] text = new long[index.maxDoc()];
        if (isCompared(Filters.TEXT)) {
            index.forEachWord(items.equals(index.items()) ? null : items, (item, part, word, position) -> {
                words[item]++;
                text[item] += mix((long) word.hashCode() << 32 | position);
            });
        }
        index.forEachItem(items, namesToRead(), (doc, fields) -> {
            Item item = new Item(doc, first(fields, "path"), first(fields, "hash"), first(fields, "trackId"), hash(comparable(fields)), text[doc]);
            fields.keySet().forEach(field -> names.computeIfAbsent(field, f -> new LongAdder()).increment());
            synchronized (this) {
                this.items.add(item);
            }
        });
        this.items.sort(Comparator.comparingInt(Item::doc));
    }

    /** The fields to compare, without the values that are different in each run. */
    Map<String, List<String>> comparable(Map<String, List<String>> fields) {
        String evidence = first(fields, "evidenceUUID");
        IDS_OF_THE_RUN.forEach(fields::remove);
        // the Sleuthkit numbers the files of disk images inside the evidence in the order in which it gets the images
        if (first(fields, "subitem").equals("true") && first(fields, "dataSourceDecoder").endsWith(".SleuthkitInputStreamFactory")) {
            fields.remove("idInDataSource");
            fields.remove("fileSystemId");
        }
        fields.keySet().removeIf(field -> !isCompared(field));
        // other ids can contain the one of the evidence
        fields.replaceAll((name, values) -> values.stream().map(value -> evidence.isEmpty() ? value : value.replace(evidence, "<evidenceUUID>")).toList());
        fields.computeIfPresent(ANCESTORS, (name, ids) -> ids(ids.get(0)).mapToObj(id -> id < pathNumbers.length ? Long.toHexString(pathNumbers[id]) : "0").toList());
        return fields;
    }

    /** The paths of the items above this one. */
    List<String> ancestors(int doc) {
        return ids(first(index.fields(doc), ANCESTORS)).mapToObj(id -> {
            try {
                BitSet item = index.withId(id);
                return item.isEmpty() ? "(no item)" : first(index.fields(item.nextSetBit(0)), "path");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).toList();
    }

    private static IntStream ids(String ids) {
        return Pattern.compile(" ").splitAsStream(ids).filter(id -> !id.isEmpty()).mapToInt(Integer::parseInt);
    }
}

int maxExamples = 20;
/** Only these fields are compared, or all if it is empty. */
final Set<String> chosen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

void main(String[] args) {
    System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
    int exitCode = 2;
    try {
        exitCode = run(args);
    } catch (Throwable e) {
        // the exit code of Java would mean differences
        e.printStackTrace();
    }
    System.exit(exitCode);
}

int run(String[] args) throws IOException {
    List<String> rest = new ArrayList<>();
    Filters filters = new Filters();
    for (String arg : args) {
        if (arg.startsWith("--max=")) {
            maxExamples = Integer.parseInt(arg.substring(6));
        } else if (rest.size() < 2) {
            rest.add(arg);
        } else if (!filters.add(arg)) {
            chosen.add(arg);
        }
    }
    if (rest.size() < 2) {
        IO.println(USAGE);
        return 2;
    }
    for (String field : IDS_OF_THE_RUN) {
        if (chosen.contains(field)) {
            throw new IllegalArgumentException("Every run gives new values to " + field + ": it can't be compared.");
        }
    }
    return compare(Path.of(rest.get(0)), Path.of(rest.get(1)), filters) ? 0 : 1;
}

boolean compare(Path folderA, Path folderB, Filters filters) throws IOException {
    for (Path folder : List.of(folderA, folderB)) {
        List<String> unfinished = CaseIndex.unfinishedEvidences(folder);
        if (!unfinished.isEmpty()) {
            throw new IOException("The processing of " + unfinished + " in " + folder + " didn't finish: items can be missing.");
        }
    }
    boolean sameName = folderA.getFileName().equals(folderB.getFileName());
    try (CaseIndex indexA = new CaseIndex(folderA); CaseIndex indexB = new CaseIndex(folderB)) {
        filters.print();
        Set<String> names = new TreeSet<>(chosen);
        names.addAll(filters.fields());
        for (String name : names) {
            if (!name.equalsIgnoreCase(Filters.TEXT) && indexA.spellings(List.of(name)).isEmpty() && indexB.spellings(List.of(name)).isEmpty()) {
                throw new IllegalArgumentException("No item has the field " + name);
            }
        }
        BitSet passedA = filters.find(indexA);
        BitSet passedB = filters.find(indexB);
        if (passedA.isEmpty() && passedB.isEmpty()) {
            throw new IllegalArgumentException("No item passes the filters, so nothing was compared.");
        }
        BitSet itemsA = indexA.items();
        BitSet itemsB = indexB.items();
        if (!filters.isEmpty()) {
            // an item can pass in one case and not in the other one: all items with its path are needed to find its partner
            Set<String> paths = indexA.paths(passedA);
            paths.addAll(indexB.paths(passedB));
            itemsA = indexA.withPaths(paths);
            itemsB = indexB.withPaths(paths);
        }
        Case a = new Case((sameName ? folderA : folderA.getFileName()).toString(), indexA, passedA, itemsA);
        Case b = new Case((sameName ? folderB : folderB.getFileName()).toString(), indexB, passedB, itemsB);

        List<Pair> pairs = pair(a, b);
        pairs.removeIf(pair -> !a.passed.get(pair.a.doc) && !b.passed.get(pair.b.doc));
        a.items.removeIf(item -> !a.passed.get(item.doc));
        b.items.removeIf(item -> !b.passed.get(item.doc));
        IO.println("Items: " + (pairs.size() + a.items.size()) + " in " + a.name + ", " + (pairs.size() + b.items.size()) + " in " + b.name);
        printRest(a);
        printRest(b);
        boolean sameNames = printOtherSpellings(a, b);

        List<Difference> differences = pairs.parallelStream()
                .filter(pair -> pair.a.fields != pair.b.fields || pair.a.text != pair.b.text)
                .map(pair -> new Difference(pair, differentFields(pair, a, b)))
                .filter(difference -> !difference.fields.isEmpty())
                .sorted(Comparator.comparing(difference -> difference.pair.a.path))
                .toList();
        printDifferences(differences, a, b);
        if (!filters.isEmpty() || !chosen.isEmpty()) {
            IO.println("Only a part of the cases was compared. Other items and fields can be different too.");
        }
        return a.items.isEmpty() && b.items.isEmpty() && sameNames && differences.isEmpty();
    }
}

boolean isCompared(String field) {
    return chosen.isEmpty() || chosen.contains(field);
}

/** The fields that have to be read, or null for all. Some of them are needed to find the items that belong together. */
Set<String> namesToRead() {
    if (chosen.isEmpty()) {
        return null;
    }
    Set<String> names = new TreeSet<>(chosen);
    names.addAll(List.of("path", "hash", "trackId", "evidenceUUID", "subitem", "dataSourceDecoder"));
    return names;
}

/**
 * Takes the items that belong together out of both cases. Many items can have the same path: the content (hash) says more
 * than the position in the parent (trackId), which changes if the parent has a new item before it.
 */
List<Pair> pair(Case a, Case b) {
    List<Function<Item, List<?>>> keys = List.of(
            item -> List.of(item.path, item.hash, item.trackId, item.fields, item.text),
            item -> List.of(item.path, item.hash, item.trackId),
            item -> List.of(item.path, item.hash),
            item -> List.of(item.path, item.trackId),
            item -> List.of(item.path),
            item -> List.of(CaseIndex.withoutSleuthkitNumber(item.path), item.hash),
            item -> List.of(CaseIndex.withoutSleuthkitNumber(item.path)));
    List<Pair> pairs = new ArrayList<>();
    for (Function<Item, List<?>> key : keys) {
        Map<List<?>, Deque<Item>> candidates = new HashMap<>();
        b.items.forEach(item -> candidates.computeIfAbsent(key.apply(item), k -> new ArrayDeque<>()).add(item));
        List<Item> rest = new ArrayList<>();
        for (Item item : a.items) {
            Deque<Item> found = candidates.get(key.apply(item));
            if (found == null || found.isEmpty()) {
                rest.add(item);
            } else {
                pairs.add(new Pair(item, found.poll()));
            }
        }
        a.items = rest;
        b.items = new ArrayList<>(candidates.values().stream().flatMap(Deque::stream).sorted(Comparator.comparingInt(Item::doc)).toList());
    }
    return pairs;
}

Set<String> differentFields(Pair pair, Case a, Case b) {
    Map<String, List<String>> fieldsA = a.comparable(a.index.fields(pair.a.doc));
    Map<String, List<String>> fieldsB = b.comparable(b.index.fields(pair.b.doc));
    Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    names.addAll(fieldsA.keySet());
    names.addAll(fieldsB.keySet());
    names.removeIf(name -> Objects.equals(fieldsA.get(name), fieldsB.get(name)));
    if (!pair.a.path.equals(pair.b.path)) {
        // the same unallocated area with another number in its name, which is part of these fields
        List.of("path", "name", "trackId", "parentTrackId", "containerTrackId").forEach(names::remove);
    }
    if (pair.a.text != pair.b.text) {
        names.add(Filters.TEXT);
    }
    return names;
}

static String first(Map<String, List<String>> fields, String name) {
    return fields.containsKey(name) ? fields.get(name).get(0) : "";
}

static long hash(Map<String, List<String>> fields) {
    long hash = 0;
    for (Map.Entry<String, List<String>> field : fields.entrySet()) {
        for (char c : field.getKey().toCharArray()) {
            // like the map, which ignores the case of the names
            hash = hash * HASH_FACTOR + Character.toLowerCase(Character.toUpperCase(c));
        }
        hash = mix(hash);
        for (String value : field.getValue()) {
            for (int i = 0; i < value.length(); i++) {
                hash = hash * HASH_FACTOR + value.charAt(i);
            }
            hash = mix(hash + 1);
        }
    }
    return hash;
}

/** Spreads the bits, so that a sum depends on which word is at which position. */
static long mix(long bits) {
    bits = (bits ^ bits >>> 30) * 0xBF58476D1CE4E5B9L;
    bits = (bits ^ bits >>> 27) * 0x94D049BB133111EBL;
    return bits ^ bits >>> 31;
}

/** IPED keeps the first spelling of a name that it sees, so it can change by chance. But searches need the right one. */
boolean printOtherSpellings(Case a, Case b) {
    Map<String, Set<String>> spellingsA = spellings(a);
    Map<String, Set<String>> spellingsB = spellings(b);
    List<String> lines = new ArrayList<>();
    spellingsA.forEach((name, spellings) -> {
        Set<String> others = spellingsB.getOrDefault(name, spellings);
        if (!others.equals(spellings)) {
            lines.add("    " + withCounts(a, spellings) + " -> " + withCounts(b, others));
        }
    });
    if (!lines.isEmpty()) {
        IO.println("Fields with another spelling: " + lines.size());
        lines.forEach(IO::println);
    }
    return lines.isEmpty();
}

Map<String, Set<String>> spellings(Case where) {
    Map<String, Set<String>> spellings = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    where.names.keySet().forEach(name -> spellings.computeIfAbsent(name, n -> new TreeSet<>()).add(name));
    return spellings;
}

String withCounts(Case where, Set<String> names) {
    return names.stream().map(name -> visible(name) + " (" + where.names.get(name) + ")").collect(Collectors.joining(", "));
}

/** Prints the items that aren't in the other case. */
void printRest(Case where) {
    Map<String, Integer> types = new TreeMap<>();
    List<String> lines = new ArrayList<>();
    for (Item item : where.items) {
        String type = first(where.index.fields(item.doc), "contentType");
        types.merge(type, 1, Integer::sum);
        lines.add("    " + visible(item.path) + " (" + type + ")");
    }
    lines.sort(null);
    print("Only in " + where.name, lines.size(), types);
    lines.stream().limit(maxExamples).forEach(IO::println);
    printMore(lines.size() - maxExamples);
}

void print(String title, int items, Map<String, Integer> counts) {
    IO.println(title + ": " + items + (counts.isEmpty() ? "" : " " + counts));
}

void printMore(int items) {
    if (items > 0) {
        IO.println("    ... and " + items + " more");
    }
}

void printDifferences(List<Difference> differences, Case a, Case b) {
    Map<String, Integer> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    differences.forEach(difference -> difference.fields.forEach(field -> counts.merge(field, 1, Integer::sum)));
    print("Different", differences.size(), counts);

    List<Difference> examples = examples(differences);
    // as many texts at a time as the memory allows: a word needs about 100 bytes in each case
    long maxWords = Runtime.getRuntime().maxMemory() / 1000;
    for (int from = 0, to = 0; from < examples.size(); from = to) {
        BitSet textsA = new BitSet();
        BitSet textsB = new BitSet();
        for (long words = 0; to < examples.size() && words < maxWords; to++) {
            Pair pair = examples.get(to).pair;
            int most = Math.max(a.words[pair.a.doc], b.words[pair.b.doc]);
            if (examples.get(to).fields.contains(Filters.TEXT) && most <= MAX_WORDS) {
                textsA.set(pair.a.doc);
                textsB.set(pair.b.doc);
                words += most;
            }
        }
        Map<Integer, List<String>> wordsA = a.index.words(textsA, Integer.MAX_VALUE);
        Map<Integer, List<String>> wordsB = b.index.words(textsB, Integer.MAX_VALUE);
        for (Difference difference : examples.subList(from, to)) {
            Pair pair = difference.pair;
            Map<String, List<String>> fieldsA = a.comparable(a.index.fields(pair.a.doc));
            Map<String, List<String>> fieldsB = b.comparable(b.index.fields(pair.b.doc));
            IO.println("    " + visible(pair.a.path));
            for (String field : difference.fields) {
                String change = field.equals(Filters.TEXT) ? a.words[pair.a.doc] + " -> " + b.words[pair.b.doc] + " words"
                        + firstDifference(wordsA.get(pair.a.doc), wordsB.get(pair.b.doc))
                        : field.equals(ANCESTORS) ? change(a.ancestors(pair.a.doc), b.ancestors(pair.b.doc))
                        : change(fieldsA.get(field), fieldsB.get(field));
                IO.println("        " + visible(field) + ": " + change);
            }
        }
    }
    printMore(differences.size() - examples.size());
}

/** Takes turns between the fields, so that there are examples of each one, not only of the most common differences. */
List<Difference> examples(List<Difference> differences) {
    Map<String, Integer> seen = new HashMap<>();
    Map<Difference, Integer> turns = new IdentityHashMap<>();
    for (Difference difference : differences) {
        turns.put(difference, difference.fields.stream().mapToInt(field -> seen.merge(field, 1, Integer::sum)).min().getAsInt());
    }
    return differences.stream().sorted(Comparator.comparing(turns::get)).limit(maxExamples).toList();
}

String firstDifference(List<String> a, List<String> b) {
    if (a == null || b == null) {
        return ", too many to show the first difference";
    }
    if (a.equals(b)) {
        return ", the same ones with other distances";
    }
    int same = 0;
    while (same < a.size() && same < b.size() && a.get(same).equals(b.get(same))) {
        same++;
    }
    boolean sameWords = a.stream().sorted().toList().equals(b.stream().sorted().toList());
    return (sameWords ? " in another order" : "") + ", from word " + (same + 1) + ": " + some(a, same) + " -> " + some(b, same);
}

String some(List<String> words, int from) {
    return words.subList(from, Math.min(from + 8, words.size())).toString();
}

/** Shows the values that only one of the items has, and the number of the others. */
String change(List<String> a, List<String> b) {
    if (a == null || b == null) {
        return text(a, 0) + " -> " + text(b, 0);
    }
    List<String> onlyA = new ArrayList<>(a);
    b.forEach(onlyA::remove);
    List<String> onlyB = new ArrayList<>(b);
    a.forEach(onlyB::remove);
    boolean sameValues = onlyA.isEmpty() && onlyB.isEmpty();
    List<String> shownA = sameValues ? a : onlyA;
    List<String> shownB = sameValues ? b : onlyB;
    int common = a.size() - onlyA.size();

    // of long values, the part with the first difference
    String textA = String.join(" | ", shownA);
    String textB = String.join(" | ", shownB);
    int same = 0;
    while (same < textA.length() && same < textB.length() && textA.charAt(same) == textB.charAt(same)) {
        same++;
    }
    int from = same < MAX_LENGTH - 50 ? 0 : same - 50;
    return text(shownA, from) + " -> " + text(shownB, from)
            + (sameValues ? " in another order" : common > 0 ? ", " + common + " unchanged" : "");
}

String text(List<String> values, int from) {
    if (values == null) {
        return "(none)";
    }
    String text = String.join(" | ", values);
    int to = Math.min(from + MAX_LENGTH, text.length());
    return (from > 0 ? "[..." : "[") + visible(text.substring(from, to)) + (to < text.length() ? "...]" : "]");
}

/** Without line breaks and other invisible characters: they could look like another line of this output or like no difference. */
String visible(String text) {
    StringBuilder visible = new StringBuilder();
    for (char c : text.toCharArray()) {
        visible.append(switch (c) {
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> c != ' ' && (Character.isSpaceChar(c) || Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)
                    ? String.format("\\u%04x", (int) c) : String.valueOf(c);
        });
    }
    return visible.toString();
}
