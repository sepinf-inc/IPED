package iped.engine.graph;

/**
 * A query refused by the graph database or that failed while it was running.
 */
public class GraphQueryException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public GraphQueryException(String message, Throwable cause) {
        super(message, cause);
    }
}
