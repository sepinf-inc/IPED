package iped.engine.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.arcadedb.database.RID;
import com.arcadedb.graph.Vertex;

/**
 * Finds the nodes linked by a path with an exact number of relationships, in
 * any direction, that does not repeat a relationship. It gives the distinct
 * nodes of the Cypher pattern (a)-[*N]-(b), or of a chain of them, like
 * (a)-[*N]-(b)-[*M]-(c), where each node must belong to a group of nodes.
 * <p>
 * The pattern returns one row for each path, and they are too many when nodes
 * are linked by several relationships, like the messages between two people:
 * the paths that only differ in the relationship taken between the same two
 * nodes lead to the same nodes. Here the relationships between two nodes are
 * counted instead of followed one by one, and a node already explored with the
 * same number of relationships left is not explored again.
 */
final class GraphLinkFinder {

    /**
     * Receives the links between a node of a group and a node of the next group
     * of the chain, each one once.
     */
    interface LinkListener {

        /**
         * @param segment
         *            position of the group of the first node
         */
        void linkFound(int segment, RID node1, RID node2);
    }

    /** The node was explored with all its neighbours. */
    private static final int COMPLETE = -1;

    private static final int NONE = -2;

    private static final int[] EMPTY = new int[0];

    /** What was found from a node with a number of relationships left. */
    private static final class Explored {

        /** {@link #COMPLETE} or the only neighbour not explored. */
        final int state;
        final int[] found;

        Explored(int state, int[] found) {
            this.state = state;
            this.found = found;
        }
    }

    private final Map<RID, Integer> indexes = new HashMap<>();
    private final List<RID> rids = new ArrayList<>();
    /** Distinct neighbours of each node, loaded when the node is first explored. */
    private final List<int[]> neighbours = new ArrayList<>();
    /** Number of relationships to each neighbour, in both directions. */
    private final List<int[]> multiplicities = new ArrayList<>();

    private final List<? extends Set<RID>> groups;
    private final LinkListener listener;
    /** Number of relationships of the whole chain. */
    private final int distance;
    /** Position, in the path, of the node of each group. */
    private final int[] groupPositions;
    /** Group of the node at each position of the path, or {@link #NONE}. */
    private final int[] groupAt;
    /** Nodes of the path being explored. */
    private final int[] path;
    /** If the exploration of the node at each position was limited by the path before it. */
    private final boolean[] limited;
    /** For each number of relationships left, the nodes already explored with it. */
    private final Map<Integer, Explored>[] explored;
    /** Links already given to the listener, of the groups that can find them again. */
    private final Set<Long>[] given;
    /** For each position of the path, what its node found, without repetitions. */
    private final int[][] found;
    private final int[] foundSizes;
    private final int[][] marks;
    private final int[] stamps;

    /**
     * @param distances
     *            number of relationships between each group and the next one
     * @param groups
     *            ids of the nodes of each group: one more than the distances
     */
    @SuppressWarnings("unchecked")
    GraphLinkFinder(int[] distances, List<? extends Set<RID>> groups, LinkListener listener) {
        this.groups = groups;
        this.listener = listener;
        groupPositions = new int[distances.length + 1];
        for (int i = 0; i < distances.length; i++) {
            groupPositions[i + 1] = groupPositions[i] + distances[i];
        }
        distance = groupPositions[distances.length];
        groupAt = new int[distance + 1];
        Arrays.fill(groupAt, NONE);
        for (int i = 0; i < groupPositions.length; i++) {
            groupAt[groupPositions[i]] = i;
        }
        path = new int[distance + 1];
        limited = new boolean[distance + 1];
        explored = new Map[distance + 1];
        found = new int[distance + 1][16];
        foundSizes = new int[distance + 1];
        marks = new int[distance + 1][16];
        stamps = new int[distance + 1];
        for (int i = 0; i <= distance; i++) {
            explored[i] = new HashMap<>();
        }
        given = new Set[groupPositions.length];
        for (int i = 1; i < given.length; i++) {
            given[i] = new HashSet<>();
        }
    }

    /**
     * Finds the chains that start at the node, which must be of the first group,
     * and gives their links to the listener.
     */
    void find(Vertex start) {
        forget(0, distance);
        path[0] = getIndex(start.getIdentity());
        explore(0);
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
     * <p>
     * What was found before may not be reachable by the current path, if it
     * repeats a relationship of it. It is still right for the last node of a
     * group in the path, as it was found by another path from it, but not for
     * the nodes of the groups before, if they were others. So what was found
     * from the nodes after a node of a group is only used while the path up to
     * that node is the same.
     *
     * @return the nodes of the next group, or the node itself if it is of a
     *         group, from which the chain was completed
     */
    private int[] explore(int length) {
        int node = path[length];
        int group = groupAt[length];
        if (group > 0 && !groups.get(group).contains(rids.get(node))) {
            return EMPTY;
        }
        int left = distance - length;
        if (left == 0) {
            return new int[] { node };
        }
        int previous = length == 0 ? NONE : path[length - 1];
        int only = NONE;
        int[] foundBefore = EMPTY;
        Explored state = explored[left].get(node);
        if (state != null) {
            if (state.state == COMPLETE || state.state == previous) {
                return state.found;
            }
            only = state.state;
            foundBefore = state.found;
        }
        if (group > 0) {
            // found by a path that may be different up to this node
            forget(distance - groupPositions[group + 1], left - 1);
        }

        limited[length] = false;
        int skipped = NONE;
        foundSizes[length] = 0;
        if (stamps[length] == Integer.MAX_VALUE) {
            Arrays.fill(marks[length], 0);
            stamps[length] = 0;
        }
        stamps[length]++;
        if (group == NONE) {
            addFound(length, foundBefore);
        }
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
                addFound(length, explore(length + 1));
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

        int[] result;
        if (group == NONE) {
            result = foundSizes[length] == 0 ? EMPTY : Arrays.copyOf(found[length], foundSizes[length]);
        } else {
            for (int i = 0; i < foundSizes[length]; i++) {
                give(group, node, found[length][i]);
            }
            result = foundSizes[length] > 0 || foundBefore.length > 0 ? new int[] { node } : EMPTY;
        }
        if (!limited[length]) {
            explored[left].put(node, new Explored(only != NONE || skipped == NONE ? COMPLETE : skipped, result));
        }
        return result;
    }

    /**
     * Adds the nodes not yet found by the node at the position of the path.
     */
    private void addFound(int position, int[] nodes) {
        int stamp = stamps[position];
        for (int node : nodes) {
            if (node >= marks[position].length) {
                marks[position] = Arrays.copyOf(marks[position], Math.max(rids.size(), 2 * marks[position].length));
            }
            if (marks[position][node] != stamp) {
                marks[position][node] = stamp;
                if (foundSizes[position] == found[position].length) {
                    found[position] = Arrays.copyOf(found[position], 2 * found[position].length);
                }
                found[position][foundSizes[position]++] = node;
            }
        }
    }

    /**
     * Forgets what was found with the given numbers of relationships left.
     */
    private void forget(int minLeft, int maxLeft) {
        for (int i = minLeft; i <= maxLeft; i++) {
            if (!explored[i].isEmpty()) {
                // not cleared: that takes the time of the largest size it had
                explored[i] = new HashMap<>();
            }
        }
    }

    private void give(int group, int node1, int node2) {
        // a node of the first group is explored once, the others once for each path that gets to them
        if (group == 0 || given[group].add(((long) node1 << 32) | node2)) {
            listener.linkFound(group, rids.get(node1), rids.get(node2));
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
