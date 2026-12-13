package iped.engine.graph;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A relationship of the graph with its two nodes, detached from the database:
 * it can be used after the query that returned it has finished.
 */
public final class GraphRelationship {

    private final String id;
    private final String type;
    private final GraphNode startNode;
    private final GraphNode endNode;
    private final Map<String, Object> properties;

    public GraphRelationship(String id, String type, GraphNode startNode, GraphNode endNode,
            Map<String, Object> properties) {
        this.id = id;
        this.type = type;
        this.startNode = startNode;
        this.endNode = endNode;
        this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    /**
     * @return the id of the relationship in its database. It is not stable across
     *         databases: it changes if the graph is created again.
     */
    public String getId() {
        return id;
    }

    public String getType() {
        return type;
    }

    public GraphNode getStartNode() {
        return startNode;
    }

    public GraphNode getEndNode() {
        return endNode;
    }

    public String getStartNodeId() {
        return startNode.getId();
    }

    public String getEndNodeId() {
        return endNode.getId();
    }

    /**
     * @return the value of the property, or null if the relationship does not have
     *         it
     */
    public Object getProperty(String key) {
        return properties.get(key);
    }

    public Map<String, Object> getAllProperties() {
        return properties;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof GraphRelationship && ((GraphRelationship) obj).id.equals(id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "(" + startNode.getId() + ")-[" + type + "," + id + "]->(" + endNode.getId() + ")";
    }
}
