package iped.viewers.components;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.apache.tika.mime.MediaType;
import org.junit.Test;

import iped.data.IItem;

public class MediaPlayerWindowTest {

    @Test
    public void testIsMedia() {
        assertTrue(MediaPlayerWindow.isMedia(MediaType.audio("mpeg")));
        assertTrue(MediaPlayerWindow.isMedia(MediaType.video("mp4")));
        // A type of video that is not video/*
        assertTrue(MediaPlayerWindow.isMedia(MediaType.application("vnd.rn-realmedia")));
        assertFalse(MediaPlayerWindow.isMedia(MediaType.image("png")));
        // Items without a type in the index, and those not found
        assertFalse(MediaPlayerWindow.isMedia((MediaType) null));
        assertFalse(MediaPlayerWindow.isMedia((IItem) null));
    }
}
