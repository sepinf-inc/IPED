package iped.engine.task;

import static org.junit.Assert.assertEquals;

import java.io.File;

import org.apache.tika.mime.MediaType;
import org.junit.Test;

import iped.engine.data.Item;
import iped.utils.tika.SyncMetadata;

public class RefineCategoryTaskTest {

    private static final File SCRIPT = new File("../iped-app/resources/scripts/tasks/RefineCategoryTask.js");

    @Test
    public void testExtentsOfVmdkDisks() throws Exception {
        ScriptTask task = new ScriptTask(SCRIPT);
        String[] data = { "disk-delta.vmdk", "disk-flat.vmdk", "disk-f001.vmdk", "disk-s010.vmdk", "DISK-FLAT.VMDK",
                "disk-S001.Vmdk", "a\nb-flat.vmdk" };
        String[] others = { "disk.vmdk", "disk-flat.vmdk.txt", "disk-s01.vmdk", "disk-flat", "vmdk", "report.pdf", "" };
        for (String name : data) {
            assertEquals(name, "application/x-vmdk-data", process(task, name));
        }
        for (String name : others) {
            assertEquals(name, "application/octet-stream", process(task, name));
        }
    }

    private static String process(ScriptTask task, String name) throws Exception {
        Item item = new Item();
        item.setName(name);
        item.setPath("folder/" + name);
        item.setLength(1L);
        item.setMediaType(MediaType.OCTET_STREAM);
        item.setMetadata(new SyncMetadata());
        task.process(item);
        return item.getMediaType().toString();
    }
}
