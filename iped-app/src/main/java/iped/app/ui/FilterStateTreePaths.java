package iped.app.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JTree;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreePath;

import org.apache.lucene.document.Document;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

import iped.engine.data.Category;
import iped.engine.data.SimpleFilterNode;

/** Stable tree paths used by filter-state codecs and their owning filterers. */
public final class FilterStateTreePaths {
    private FilterStateTreePaths() {
    }

    public static JsonArray selectedPaths(JTree tree) {
        JsonArray paths = new JsonArray();
        if (tree != null && tree.getSelectionPaths() != null) {
            for (TreePath path : tree.getSelectionPaths()) {
                JsonArray components = new JsonArray();
                Object[] values = path.getPath();
                for (int i = 0; i < values.length; i++)
                    components.add(i == 0 ? "@root" : pathKey(values[i]));
                paths.add(components);
            }
        }
        return paths;
    }

    private static String pathKey(Object value) {
        if (value == BookmarksTreeModel.NO_BOOKMARKS)
            return "@none";
        if (value instanceof String)
            return "string:" + value;
        if (value instanceof Category)
            return "category:" + ((Category) value).getName();
        if (value instanceof SimpleFilterNode) {
            SimpleFilterNode node = (SimpleFilterNode) value;
            return "ai:" + node.getFullName() + ":" + node.getProperty() + ":" + node.getValue();
        }
        if (value instanceof TreeViewModel.Node) {
            Document doc = ((TreeViewModel.Node) value).getDoc();
            if (doc != null)
                return "evidence:" + doc.get(iped.engine.task.index.IndexItem.EVIDENCE_UUID)
                        + ":" + doc.get(iped.engine.task.index.IndexItem.ID);
        }
        return value.toString();
    }

    public static void restorePaths(JTree tree, JsonArray saved) throws IOException {
        List<TreePath> paths = resolvePaths(tree, saved);
        tree.clearSelection();
        tree.setSelectionPaths(paths.toArray(new TreePath[0]));
    }

    public static List<TreePath> resolvePaths(JTree tree, JsonArray saved) throws IOException {
        if (saved == null)
            throw new IOException("Missing tree selection paths");
        List<TreePath> paths = new ArrayList<>();
        TreeModel model = tree.getModel();
        for (JsonElement path : saved) {
            JsonArray components = path.getAsJsonArray();
            Object node = model.getRoot();
            if (components.size() == 0 || !"@root".equals(components.get(0).getAsString()))
                throw new IOException("Cannot restore filter tree selection");
            List<Object> nodes = new ArrayList<>();
            nodes.add(node);
            for (int i = 1; i < components.size(); i++) {
                String name = components.get(i).getAsString();
                Object found = null;
                for (int j = 0; j < model.getChildCount(node); j++) {
                    Object child = model.getChild(node, j);
                    if (name.equals(pathKey(child))) {
                        found = child;
                        break;
                    }
                }
                if (found == null)
                    throw new IOException("Filter tree value not found: " + name);
                node = found;
                nodes.add(node);
            }
            paths.add(new TreePath(nodes.toArray()));
        }
        return paths;
    }
}
