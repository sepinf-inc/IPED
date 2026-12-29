// Compares the item lists of two cases made from the same evidence.
// Usage: java CompareItems.java <FileList.csv of master> <FileList.csv of the change>

// Columns of ExportCSVTask. The link and the track ID are left out: they can change between two runs.
static final String[] NAMES = { "name", null, "size", "extension", "bookmark", "category", "MD5", "SHA-1", "deleted",
        "carved", "accessed", "modified", "created", "path", null };
static final int PATH = 13;
static final int SHOWN = 20;

void main(String[] args) throws IOException {
    if (args.length != 2) {
        IO.println("Usage: java CompareItems.java <FileList.csv of master> <FileList.csv of the change>");
        System.exit(2);
    }
    Map<String, List<List<String>>> master = read(Path.of(args[0]));
    Map<String, List<List<String>>> change = read(Path.of(args[1]));
    IO.println("Items: " + count(master) + " in master, " + count(change) + " with the change");

    List<String> onlyMaster = new ArrayList<>();
    List<String> onlyChange = new ArrayList<>();
    List<String> different = new ArrayList<>();
    Map<String, Integer> perColumn = new TreeMap<>();
    Set<String> paths = new TreeSet<>(master.keySet());
    paths.addAll(change.keySet());
    for (String path : paths) {
        // Several items can have the same path: first take out the equal ones, then pair the others in order.
        List<List<String>> a = new ArrayList<>(master.getOrDefault(path, List.of()));
        List<List<String>> b = new ArrayList<>(change.getOrDefault(path, List.of()));
        a.removeIf(b::remove);
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            if (i >= b.size()) {
                onlyMaster.add(path);
            } else if (i >= a.size()) {
                onlyChange.add(path);
            } else {
                StringBuilder text = new StringBuilder(path);
                for (int c = 0; c < NAMES.length; c++) {
                    String old = a.get(i).get(c);
                    String now = b.get(i).get(c);
                    if (!old.equals(now)) {
                        perColumn.merge(NAMES[c], 1, Integer::sum);
                        text.append("\n      ").append(NAMES[c]).append(": ").append(old).append(" -> ").append(now);
                    }
                }
                different.add(text.toString());
            }
        }
    }
    print("Only in master", onlyMaster);
    print("Only with the change", onlyChange);
    print("Different " + perColumn, different);
    System.exit(onlyMaster.isEmpty() && onlyChange.isEmpty() && different.isEmpty() ? 0 : 1);
}

long count(Map<String, List<List<String>>> items) {
    return items.values().stream().mapToLong(List::size).sum();
}

void print(String title, List<String> lines) {
    IO.println(title + ": " + lines.size());
    lines.stream().limit(SHOWN).forEach(line -> IO.println("    " + line));
    if (lines.size() > SHOWN) {
        IO.println("    ... and " + (lines.size() - SHOWN) + " more");
    }
}

/** Reads the items by path. The separator is a comma or a semicolon, depending on the language of IPED. */
Map<String, List<List<String>>> read(Path csv) throws IOException {
    Map<String, List<List<String>>> items = new HashMap<>();
    try (BufferedReader reader = Files.newBufferedReader(csv)) {
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean header = true;
        int ch;
        while ((ch = reader.read()) != -1) {
            if (quoted) {
                reader.mark(1);
                if (ch != '"') {
                    field.append((char) ch);
                } else if (reader.read() == '"') {
                    field.append('"');
                } else {
                    reader.reset();
                    quoted = false;
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',' || ch == ';' || ch == '\n') {
                row.add(field.toString());
                field.setLength(0);
                if (ch == '\n') {
                    if (!header) {
                        for (int c = 0; c < NAMES.length; c++) {
                            if (NAMES[c] == null) {
                                row.set(c, "");
                            }
                        }
                        items.computeIfAbsent(row.get(PATH), k -> new ArrayList<>()).add(row);
                    }
                    header = false;
                    row = new ArrayList<>();
                }
            }
        }
    }
    return items;
}
