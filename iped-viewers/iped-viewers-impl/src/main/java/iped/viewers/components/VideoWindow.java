package iped.viewers.components;

import java.awt.Rectangle;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.RECT;
import com.sun.jna.platform.win32.WinUser;

/**
 * A native window that is given to the player to draw the video, inside the one
 * of the component where it is shown (Windows). Swing destroys the window of a
 * component when it goes to another place, as the full screen, and creates
 * another one there. This one is taken out before, and put in the new one, so
 * the player, which is another process, does not notice it.
 */
final class VideoWindow {

    private static final Logger LOGGER = LoggerFactory.getLogger(VideoWindow.class);

    // Of the system: it paints nothing but black
    private static final String CLASS = "STATIC";
    private static final int SS_BLACKRECT = 4;
    // The events of the mouse go to the component
    private static final int WS_DISABLED = 0x08000000;
    private static final int WS_CLIPCHILDREN = 0x02000000;
    // Else this thread would wait for the one of the component when it is destroyed
    private static final int WS_EX_NOPARENTNOTIFY = 4;

    private static final int WM_TASK = WinUser.WM_USER + 1;

    /**
     * Most time to wait for the windows to be changed, in milliseconds.
     */
    private static final long TIMEOUT = 2000;

    /**
     * The thread that creates the windows, which must be the one that changes them
     * and that handles their messages.
     */
    private static final class Worker extends Thread {

        private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        private final CountDownLatch ready = new CountDownLatch(1);
        private volatile int id;
        // Never shown: where the windows are while they are in no component
        private HWND outside;

        Worker() {
            super("VideoWindow");
            setDaemon(true);
        }

        @Override
        public void run() {
            id = Kernel32.INSTANCE.GetCurrentThreadId();
            // Creates the queue of messages of the thread
            User32.INSTANCE.PeekMessage(new WinUser.MSG(), null, WM_TASK, WM_TASK, 0);
            outside = create(null, WinUser.WS_POPUP);
            ready.countDown();
            WinUser.MSG message = new WinUser.MSG();
            while (User32.INSTANCE.GetMessage(message, null, 0, 0) > 0) {
                if (message.hWnd == null && message.message == WM_TASK) {
                    Runnable task;
                    while ((task = tasks.poll()) != null) {
                        task.run();
                    }
                } else {
                    User32.INSTANCE.TranslateMessage(message);
                    User32.INSTANCE.DispatchMessage(message);
                }
            }
        }

        void post(Runnable task) {
            tasks.add(task);
            User32.INSTANCE.PostThreadMessage(id, WM_TASK, null, null);
        }

        /**
         * @return if it was done, and in time.
         */
        boolean call(BooleanSupplier task) {
            boolean[] result = { false };
            CountDownLatch done = new CountDownLatch(1);
            post(() -> {
                try {
                    result[0] = task.getAsBoolean();
                } finally {
                    done.countDown();
                }
            });
            try {
                return done.await(TIMEOUT, TimeUnit.MILLISECONDS) && result[0];
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private static Worker worker;

    private final Worker thread;
    private HWND window;

    private VideoWindow(Worker thread) {
        this.thread = thread;
    }

    private static HWND create(HWND parent, int style) {
        return User32.INSTANCE.CreateWindowEx(WS_EX_NOPARENTNOTIFY, CLASS, "",
                style | WS_DISABLED | WS_CLIPCHILDREN | SS_BLACKRECT, 0, 0, 16, 16, parent, null, null, null);
    }

    /**
     * @return a window that is in no component yet, or null if the system can't move
     *         them.
     */
    static VideoWindow create() {
        if (!Platform.isWindows()) {
            return null;
        }
        try {
            Worker thread = getWorker();
            VideoWindow result = new VideoWindow(thread);
            if (thread.ready.await(TIMEOUT, TimeUnit.MILLISECONDS) && thread.call(() -> {
                result.window = thread.outside == null ? null : create(thread.outside, WinUser.WS_CHILD);
                return result.window != null;
            })) {
                return result;
            }
            LOGGER.warn("The window of the video was not created");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            LOGGER.warn("The window of the video was not created", e);
        }
        return null;
    }

    private static synchronized Worker getWorker() {
        if (worker == null) {
            worker = new Worker();
            worker.start();
        }
        return worker;
    }

    long getId() {
        return Pointer.nativeValue(window.getPointer());
    }

    /**
     * @return its place in the pixels of the screens, or null if it is not known.
     */
    Rectangle getBounds() {
        RECT place = new RECT();
        return User32.INSTANCE.GetWindowRect(window, place) ? place.toRectangle() : null;
    }

    /**
     * Puts it in the window of a component, as big as it.
     *
     * @return false if it could not be.
     */
    boolean enter(long component) {
        HWND parent = new HWND(new Pointer(component));
        return thread.call(() -> User32.INSTANCE.SetParent(window, parent) != null && fit(parent));
    }

    /**
     * Takes it out of the window of a component, which will be destroyed.
     *
     * @return false if it could not be: it is destroyed too.
     */
    boolean leave() {
        return thread.call(() -> User32.INSTANCE.SetParent(window, thread.outside) != null);
    }

    /**
     * The size of the component changed.
     */
    void resize(long component) {
        HWND parent = new HWND(new Pointer(component));
        thread.post(() -> fit(parent));
    }

    private boolean fit(HWND parent) {
        // The size of the component in Swing is another one if the screen is scaled
        RECT size = new RECT();
        return User32.INSTANCE.GetClientRect(parent, size)
                && User32.INSTANCE.SetWindowPos(window, null, 0, 0, size.right, size.bottom,
                        WinUser.SWP_NOZORDER | WinUser.SWP_NOACTIVATE);
    }

    /**
     * Shows it, or what the component paints under it.
     */
    void setVisible(boolean visible) {
        thread.post(() -> User32.INSTANCE.ShowWindow(window, visible ? WinUser.SW_SHOWNA : WinUser.SW_HIDE));
    }

    /**
     * Destroys it.
     */
    void dispose() {
        thread.post(() -> User32.INSTANCE.DestroyWindow(window));
    }
}
