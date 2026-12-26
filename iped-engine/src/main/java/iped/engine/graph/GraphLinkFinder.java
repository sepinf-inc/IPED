package iped.engine.graph;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.arcadedb.database.RID;
import com.arcadedb.graph.Vertex;

/**
 * Finds the nodes linked to a node by a path with an exact number of
 * relationships, in any direction, that does not repeat a relationship. It
 * gives the end nodes of the Cypher pattern (a)-[*N]-(b).
 * <p>
 * The pattern returns one row for each path, and they are too many when nodes
 * are linked by several relationships, like the messages between two people:
 * the paths that only differ in the relationship taken between the same two
 * nodes lead to the same end node. Here the relationships between two nodes
 * are counted instead of followed one by one, and a node already explored with
 * the same number of relationships left is not explored again.
 */
final class GraphLinkFinder {

    /** The node was explored with all its neighbours. */
    private static final int COMPLETE = -1;

    private static final int NONE = -2;

    private final Map<RID, Integer> indexes = new HashMap<>();
    private final List<RID> rids = new ArrayList<>();
    /** Distinct neighbours of each node, loaded when the node is first explored. */
    private final List<int[]> neighbours = new ArrayList<>();
    /** Number of relationships to each neighbour, in both directions. */
    private final List<int[]> multiplicities = new ArrayList<>();

    private int distance;
    /** Nodes of the path being explored. */
    private int[] path;
    /** If the exploration of the node at each position was limited by the path before it. */
    private boolean[] limited;
    /**
     * For each number of relationships left, the nodes already explored with
     * it: {@link #COMPLETE} or the only neighbour not explored.
     */
    private Map<Integer, Integer>[] explored;
    private BitSet ends;

    /**
     * @return the ids of the nodes at the end of a path with the given number of
     *         relationships that starts at the node
     */
    @SuppressWarnings("unchecked")
    List<RID> find(Vertex start, int distance) {
        this.distance = distance;
        path = new int[distance + 1];
        limited = new boolean[distance + 1];
        explored = new Map[distance + 1];
        for (int i = 0; i <= distance; i++) {
            explored[i] = new HashMap<>();
        }
        ends = new BitSet();

        path[0] = getIndex(start.getIdentity());
        explore(0);

        List<RID> result = new ArrayList<>(ends.cardinality());
        for (int i = ends.nextSetBit(0); i >= 0; i = ends.nextSetBit(i + 1)) {
            result.add(rids.get(i));
        }
        return result;
    }

    /**
     * Explores the paths that continue the current one, which has the given
     * number of relationships.
     * <p>
     * What can be reached from a node only depends on the path before it by the
     * relationships that path has already taken. So, if no neighbour was skipped
     * because of them, all that can be reached from the node with the
     * relationships left was already found, and the node does not need to be
     * explored again when another path gets to it. The step back to the previous
     * node, when just one relationship links them, is the usual case of a skipped
     * neighbour: it is recorded, to be the only one explored if the node is
     * reached again from another neighbour.
     */
    private void explore(int length) {
        int node = path[length];
        int left = distance - length;
        if (left == 0) {
            ends.set(node);
            return;
        }
        int previous = length == 0 ? NONE : path[length - 1];
        int only = NONE;
        Integer state = explored[left].get(node);
        if (state != null) {
            if (state == COMPLETE || state == previous) {
                return;
            }
            only = state;
        }

        limited[length] = false;
        int skipped = NONE;
        int[] nodeNeighbours = getNeighbours(node);
        int[] nodeMultiplicities = multiplicities.get(node);
        for (int i = 0; i < nodeNeighbours.length; i++) {
            int neighbour = nodeNeighbours[i];
            if (only != NONE && neighbour != only) {
                continue;
            }
            int taken = countTaken(node, neighbour, length);
            if (taken < nodeMultiplicities[i]) {
                path[length + 1] = neighbour;
                explore(length + 1);
            } else if (taken == 1 && neighbour == previous) {
                // just the relationship that led to this node: nothing before it limits the others
                skipped = neighbour;
            } else {
                // limits every node of the path after the first of these relationships was taken
                for (int position = length; position > 0 && countTaken(node, neighbour, position) > 0; position--) {
                    limited[position] = true;
                }
            }
        }

        if (!limited[length]) {
            explored[left].put(node, only != NONE || skipped == NONE ? COMPLETE : skipped);
        }
    }

    /**
     * @return how many relationships between the two nodes were taken by the
     *         first relationships of the current path
     */
    private int countTaken(int node1, int node2, int length) {
        int count = 0;
        for (int i = 0; i < length; i++) {
            if ((path[i] == node1 && path[i + 1] == node2) || (path[i] == node2 && path[i + 1] == node1)) {
                count++;
            }
        }
        return count;
    }

    private int getIndex(RID rid) {
        Integer index = indexes.get(rid);
        if (index == null) {
            index = rids.size();
            indexes.put(rid, index);
            rids.add(rid);
            neighbours.add(null);
            multiplicities.add(null);
        }
        return index;
    }

    private int[] getNeighbours(int node) {
        int[] result = neighbours.get(node);
        if (result == null) {
            RID rid = rids.get(node);
            Vertex vertex = rid.asVertex();
            Map<Integer, Integer> counts = new LinkedHashMap<>();
            for (RID neighbour : vertex.getConnectedVertexRIDs(Vertex.DIRECTION.OUT)) {
                counts.merge(getIndex(neighbour), 1, Integer::sum);
            }
            for (RID neighbour : vertex.getConnectedVertexRIDs(Vertex.DIRECTION.IN)) {
                // a relationship from the node to itself was already counted
                if (!rid.equals(neighbour)) {
                    counts.merge(getIndex(neighbour), 1, Integer::sum);
                }
            }
            result = new int[counts.size()];
            int[] nodeMultiplicities = new int[counts.size()];
            int i = 0;
            for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
                result[i] = entry.getKey();
                nodeMultiplicities[i++] = entry.getValue();
            }
            neighbours.set(node, result);
            multiplicities.set(node, nodeMultiplicities);
        }
        return result;
    }

}
