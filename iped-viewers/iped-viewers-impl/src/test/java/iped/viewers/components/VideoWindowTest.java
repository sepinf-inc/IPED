package iped.viewers.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.RECT;
import com.sun.jna.platform.win32.WinUser;

/**
 * Tests the window of the video with windows that are never shown, in the place
 * of those of the components.
 */
public class VideoWindowTest {

    private static final User32 USER = Platform.isWindows() ? User32.INSTANCE : null;

    @Before
    public void check() {
        org.junit.Assume.assumeTrue(Platform.isWindows());
    }

    private static HWND createComponent(int width, int height) {
        return USER.CreateWindowEx(0, "STATIC", "", WinUser.WS_POPUP, 0, 0, width, height, null, null, null, null);
    }

    private static long getId(HWND window) {
        return Pointer.nativeValue(window.getPointer());
    }

    private static String getSize(HWND window) {
        RECT size = new RECT();
        assertTrue(USER.GetClientRect(window, size));
        return size.right + "x" + size.bottom;
    }

    @Test
    public void testMoved() throws Exception {
        HWND first = createComponent(300, 200);
        HWND second = createComponent(500, 100);
        VideoWindow video = VideoWindow.create();
        assertNotNull(video);
        long id = video.getId();
        HWND window = new HWND(new Pointer(id));
        assertTrue(video.enter(getId(first)));
        assertEquals(first, USER.GetParent(window));
        assertEquals("300x200", getSize(window));
        // It survives the component
        assertTrue(video.leave());
        assertNotEquals(first, USER.GetParent(window));
        USER.DestroyWindow(first);
        assertTrue(USER.IsWindow(window));
        assertTrue(video.enter(getId(second)));
        assertEquals(second, USER.GetParent(window));
        assertEquals("500x100", getSize(window));
        assertEquals(id, video.getId());
        // It follows its size
        USER.SetWindowPos(second, null, 0, 0, 640, 360, WinUser.SWP_NOZORDER | WinUser.SWP_NOACTIVATE);
        video.resize(getId(second));
        waitFor(() -> getSize(window).equals("640x360"));
        // The component is gone
        assertFalse(video.enter(getId(first)));
        video.dispose();
        waitFor(() -> !USER.IsWindow(window));
        assertFalse(video.leave());
        USER.DestroyWindow(second);
    }

    /**
     * The mouse is for the component, as it is disabled, and it is just seen when
     * there is a video.
     */
    @Test
    public void testStyle() throws Exception {
        HWND component = createComponent(300, 200);
        VideoWindow video = VideoWindow.create();
        HWND window = new HWND(new Pointer(video.getId()));
        assertTrue(video.enter(getId(component)));
        assertFalse(USER.IsWindowEnabled(window));
        int visible = WinUser.WS_VISIBLE;
        assertEquals(0, USER.GetWindowLong(window, WinUser.GWL_STYLE) & visible);
        video.setVisible(true);
        waitFor(() -> (USER.GetWindowLong(window, WinUser.GWL_STYLE) & visible) != 0);
        video.setVisible(false);
        waitFor(() -> (USER.GetWindowLong(window, WinUser.GWL_STYLE) & visible) == 0);
        video.dispose();
        USER.DestroyWindow(component);
    }

    private interface Condition {
        boolean isTrue();
    }

    private static void waitFor(Condition condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.isTrue()) {
            assertTrue("Timeout", System.currentTimeMillis() < end);
            Thread.sleep(5);
        }
    }
}
