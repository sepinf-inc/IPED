package iped.engine.task.video;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;

/**
 * Limits the memory of a helper process: a few bytes of a damaged or crafted
 * video can make the FFmpeg libraries ask for more memory than the computer
 * has, which the other processes would lack. From the limit on their
 * allocations fail, so just that video is lost.
 */
final class MemoryLimit {

    /**
     * System property with the limit of a helper, in bytes, given by the process
     * that starts it.
     */
    static final String PROPERTY = "iped.ffmpeg.maxMemory";

    private MemoryLimit() {
    }

    /**
     * Limits the memory of this process, if a limit was given to it.
     */
    static void apply() {
        long bytes = Long.getLong(PROPERTY, 0);
        if (bytes <= 0) {
            return;
        }
        try {
            if (System.getProperty("os.name", "").startsWith("Windows")) {
                limitWindows(bytes);
            } else {
                limitLinux(bytes);
            }
        } catch (Throwable e) {
            // It works without it
            FFmpegLibs.log("Memory not limited", e);
        }
    }

    /**
     * Puts this process in a job object with a limit of the memory committed. It may
     * be in another one already, e.g. that of who started it: both limits apply.
     */
    private static void limitWindows(long bytes) throws Throwable {
        // JOBOBJECT_EXTENDED_LIMIT_INFORMATION
        final int size = 144;
        final int limitFlags = 16;
        final int processMemoryLimit = 112;
        final int JobObjectExtendedLimitInformation = 9;
        final int JOB_OBJECT_LIMIT_PROCESS_MEMORY = 0x100;

        SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global());
        Linker linker = Linker.nativeLinker();
        try (Arena arena = Arena.ofConfined()) {
            // Not closed: it lasts as long as the process
            MemorySegment job = (MemorySegment) linker.downcallHandle(kernel32.find("CreateJobObjectW").get(),
                    FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS))
                    .invokeExact(MemorySegment.NULL, MemorySegment.NULL);
            MemorySegment info = arena.allocate(size, 8);
            info.set(JAVA_INT, limitFlags, JOB_OBJECT_LIMIT_PROCESS_MEMORY);
            info.set(JAVA_LONG, processMemoryLimit, bytes);
            int ok = (int) linker.downcallHandle(kernel32.find("SetInformationJobObject").get(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT))
                    .invokeExact(job, JobObjectExtendedLimitInformation, info, size);
            if (ok != 0) {
                MemorySegment self = (MemorySegment) linker.downcallHandle(kernel32.find("GetCurrentProcess").get(),
                        FunctionDescriptor.of(ADDRESS)).invokeExact();
                ok = (int) linker.downcallHandle(kernel32.find("AssignProcessToJobObject").get(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)).invokeExact(job, self);
            }
            if (ok == 0) {
                throw new IOException("The job object could not be set");
            }
        }
    }

    /**
     * Limits the writable private memory, which what the JVM just reserves is not.
     */
    private static void limitLinux(long bytes) throws Throwable {
        final int RLIMIT_DATA = 2;
        Linker linker = Linker.nativeLinker();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment limit = arena.allocate(16, 8);
            limit.set(JAVA_LONG, 0, bytes);
            limit.set(JAVA_LONG, 8, bytes);
            int ret = (int) linker.downcallHandle(linker.defaultLookup().find("setrlimit").get(),
                    FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)).invokeExact(RLIMIT_DATA, limit);
            if (ret != 0) {
                throw new IOException("setrlimit failed");
            }
        }
    }
}
