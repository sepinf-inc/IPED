package iped.engine.graph;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A node of the graph, detached from the database: it can be used after the
 * query that returned it has finished.
 */
public final class GraphNode {

    private final String id;
    private final List<String> labels;
    private final Map<String, Object> properties;
    private final int degree;

    public GraphNode(String id, List<String> labels, Map<String, Object> properties, int degree) {
        this.id = id;
        this.degree = degree;
        this.labels = List.copyOf(labels);
        this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    /**
     * @return the id of the node in its database. It is not stable across
     *         databases: it changes if the graph is created again.
     */
    public String getId() {
        return id;
    }

    public List<String> getLabels() {
        return labels;
    }

    public boolean hasProperty(String key) {
        return properties.containsKey(key);
    }

    /**
     * @return the value of the property, or null if the node does not have it
     */
    public Object getProperty(String key) {
        return properties.get(key);
    }

    public Iterable<String> getPropertyKeys() {
        return properties.keySet();
    }

    public Map<String, Object> getAllProperties() {
        return properties;
    }

    /**
     * @return the number of relationships of the node, in both directions, when it
     *         was read
     */
    public int getDegree() {
        return degree;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof GraphNode && ((GraphNode) obj).id.equals(id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "Node[" + id + "]";
    }
}
