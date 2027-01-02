package iped.app.timelinegraph;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Names of the event types of the case and their ordinals. They are loaded by a
 * thread while others may already need them, so who asks for them waits until the
 * list is complete.
 */
class EventNames {

    private boolean loaded = false;
    private String[] names;
    private Map<String, Integer> ords = Collections.emptyMap();

    /**
     * Must be called once the list is complete, or if it can't be loaded.
     * 
     * @param names
     *            the event types in the order of their ordinals, or null if there is
     *            none
     */
    synchronized void setLoaded(String[] names) {
        Map<String, Integer> ords = new HashMap<>();
        if (names != null) {
            for (int ord = 0; ord < names.length; ord++) {
                ords.put(names[ord], ord);
            }
        }
        this.names = names;
        this.ords = ords;
        this.loaded = true;
        notifyAll();
    }

    synchronized String[] getNames() {
        waitLoading();
        return names;
    }

    synchronized String getName(int ord) {
        waitLoading();
        return names[ord];
    }

    synchronized Integer getOrd(String name) {
        waitLoading();
        return ords.get(name);
    }

    private void waitLoading() {
        boolean interrupted = false;
        while (!loaded) {
            try {
                wait();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
