package iped.app.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexReader;

import iped.engine.data.IPEDSource;
import iped.properties.BasicProps;
import iped.utils.RtlPath;

final class PathRenderer {
    private static final Set<String> FIELDS = Set.of(BasicProps.NAME, BasicProps.PATH);
    private static final Map<IndexReader, Map<Integer, Parent>> parents = new WeakHashMap<>();

    record Parent(String name, String path) {
    }

    private PathRenderer() {
    }

    // IDs are local to a case. Do not retain closed readers or reuse names after a refresh.
    private static synchronized Parent parent(IPEDSource source, int id) throws IOException {
        Map<Integer, Parent> cache = parents.computeIfAbsent(source.getReader(), reader -> new LinkedHashMap<>());
        Parent parent = cache.get(id);
        if (parent == null) {
            int docId = source.getLuceneId(id);
            if (docId < 0) {
                return null;
            }
            Document doc = source.storedFields().document(docId, FIELDS);
            parent = new Parent(doc.get(BasicProps.NAME), doc.get(BasicProps.PATH));
            if (cache.size() >= 4096) {
                cache.remove(cache.keySet().iterator().next());
            }
            cache.put(id, parent);
        }
        return parent;
    }

    static RtlPath resolve(IPEDSource source, Document doc) {
        String ids = doc.get(BasicProps.PARENTIDs);
        String path = doc.get(BasicProps.PATH);
        String name = doc.get(BasicProps.NAME);
        List<Parent> ancestors = new ArrayList<>();
        if (ids != null && !ids.isBlank()) {
            try {
                for (String id : ids.strip().split("\\s+")) {
                    Parent parent = parent(source, Integer.parseInt(id));
                    if (parent == null) {
                        break;
                    }
                    ancestors.add(parent);
                }
            } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException e) {
                // A partial case may not contain all the parents. Keep unresolved text intact.
            }
        }
        return assemble(path, name, ancestors);
    }

    static RtlPath withCaseDirectory(Path directory, RtlPath item, String separator) {
        List<String> parts = new ArrayList<>();
        parts.add(directory.getRoot().toString().replace('\\', '/'));
        for (Path folder : directory) {
            if (parts.size() > 1) {
                parts.add("/");
            }
            parts.add(folder.toString());
        }
        if (!separator.isEmpty() && parts.size() > 1) {
            parts.add(separator);
        }
        parts.addAll(item.parts());
        return new RtlPath(parts);
    }

    static RtlPath assemble(String path, String name, List<Parent> ancestors) {
        List<String> parts = new ArrayList<>();
        int offset = 0;
        for (Parent parent : ancestors) {
            if (parent.path() == null || !path.startsWith(parent.path())) {
                break;
            }
            offset = append(parts, offset, parent.path(), parent.name());
        }
        append(parts, offset, path, name);
        return new RtlPath(parts);
    }

    // Only the gap between a known parent path and the full child name is a separator.
    // Never tokenize the path: a subject may itself contain /, backslashes or >>.
    private static int append(List<String> parts, int offset, String path, String name) {
        if (path.length() <= offset) {
            return offset;
        }
        if (name == null || name.isEmpty() || !path.endsWith(name) || path.length() - name.length() < offset) {
            parts.add(path.substring(offset));
        } else {
            int start = path.length() - name.length();
            if (start > offset) {
                String separator = path.substring(offset, start);
                parts.add(offset > 0 && ">>".equals(separator) ? "<<" : separator);
            }
            parts.add(name);
        }
        return path.length();
    }
}
