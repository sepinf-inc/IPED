package iped.engine.graph;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * A path of the graph, detached from the database. It has one node more than
 * relationships: the relationship i connects the nodes i and i + 1, in any
 * direction.
 */
public final class GraphPath implements Iterable<Object> {

    private final List<GraphNode> nodes;
    private final List<GraphRelationship> relationships;

    public GraphPath(List<GraphNode> nodes, List<GraphRelationship> relationships) {
        if (nodes.size() != relationships.size() + 1) {
            throw new IllegalArgumentException(
                    "Path with " + nodes.size() + " nodes and " + relationships.size() + " relationships");
        }
        this.nodes = List.copyOf(nodes);
        this.relationships = List.copyOf(relationships);
    }

    public GraphNode startNode() {
        return nodes.get(0);
    }

    public GraphNode endNode() {
        return nodes.get(nodes.size() - 1);
    }

    public List<GraphNode> nodes() {
        return nodes;
    }

    public List<GraphRelationship> relationships() {
        return relationships;
    }

    /**
     * @return the number of relationships of the path
     */
    public int length() {
        return relationships.size();
    }

    /**
     * Iterates the path from its start node to its end node, alternating
     * {@link GraphNode} and {@link GraphRelationship}.
     */
    @Override
    public Iterator<Object> iterator() {
        List<Object> elements = new ArrayList<>(nodes.size() + relationships.size());
        for (int i = 0; i < relationships.size(); i++) {
            elements.add(nodes.get(i));
            elements.add(relationships.get(i));
        }
        elements.add(endNode());
        return elements.iterator();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < relationships.size(); i++) {
            GraphRelationship rel = relationships.get(i);
            boolean forward = rel.getStartNodeId().equals(nodes.get(i).getId());
            sb.append('(').append(nodes.get(i).getId()).append(')');
            sb.append(forward ? "-[" : "<-[").append(rel.getType()).append(',').append(rel.getId());
            sb.append(forward ? "]->" : "]-");
        }
        return sb.append('(').append(endNode().getId()).append(')').toString();
    }
}
