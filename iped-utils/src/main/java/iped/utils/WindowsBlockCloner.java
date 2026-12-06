package iped.utils;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.win32.StdCallLibrary;

/**
 * Copies files on Windows by block cloning, supported by ReFS volumes (e.g. a
 * Dev Drive): the destination shares the clusters of the source, so no data is
 * read or written.
 *
 * Only the data of the unnamed stream is cloned. Differently from CopyFileEx,
 * used by Files.copy(Path, Path), the attributes and the alternate data streams
 * of the source are not copied.
 */
public class WindowsBlockCloner {

    private static final Logger logger = LoggerFactory.getLogger(WindowsBlockCloner.class);

    private interface Kernel32 extends StdCallLibrary {

        Pointer CreateFileW(WString fileName, int desiredAccess, int shareMode, Pointer securityAttributes, int creationDisposition, int flagsAndAttributes, Pointer templateFile);

        boolean CloseHandle(Pointer handle);

        boolean GetFileSizeEx(Pointer handle, LongByReference fileSize);

        boolean GetFileInformationByHandle(Pointer handle, Pointer fileInformation);

        boolean SetFilePointerEx(Pointer handle, long distanceToMove, Pointer newFilePointer, int moveMethod);

        boolean SetEndOfFile(Pointer handle);

        boolean DeviceIoControl(Pointer handle, int ioControlCode, Pointer inBuffer, int inBufferSize, Pointer outBuffer, int outBufferSize, IntByReference bytesReturned, Pointer overlapped);

        boolean GetVolumeInformationW(WString rootPathName, Pointer volumeNameBuffer, int volumeNameSize, IntByReference volumeSerialNumber, IntByReference maximumComponentLength, IntByReference fileSystemFlags,
                Pointer fileSystemNameBuffer, int fileSystemNameSize);
    }

    private static final int GENERIC_READ = 0x80000000;
    private static final int GENERIC_WRITE = 0x40000000;
    private static final int FILE_SHARE_ALL = 0x7;
    private static final int CREATE_ALWAYS = 2;
    private static final int OPEN_EXISTING = 3;
    private static final int FILE_ATTRIBUTE_NORMAL = 0x80;
    private static final int FILE_ATTRIBUTE_SPARSE_FILE = 0x200;
    private static final int FILE_BEGIN = 0;
    private static final int FILE_SUPPORTS_BLOCK_REFCOUNTING = 0x08000000;

    private static final int FSCTL_SET_SPARSE = 0x000900C4;
    private static final int FSCTL_GET_INTEGRITY_INFORMATION = 0x0009027C;
    private static final int FSCTL_SET_INTEGRITY_INFORMATION = 0x0009C280;
    private static final int FSCTL_DUPLICATE_EXTENTS_TO_FILE = 0x00098344;

    private static final int BY_HANDLE_FILE_INFORMATION_SIZE = 52;
    private static final int INTEGRITY_INFORMATION_SIZE = 16;
    private static final int INTEGRITY_INFORMATION_CLUSTER_SIZE_OFFSET = 12;
    private static final int SET_INTEGRITY_INFORMATION_SIZE = 8;

    // a multiple of any cluster size, below the 4 GB limit of one request
    private static final long MAX_CLONE_REQUEST = 1L << 30;

    private static final int MAX_PATH = 248;

    private static final ConcurrentHashMap<String, Boolean> volumeSupport = new ConcurrentHashMap<>();

    private static volatile Kernel32 kernel32;

    private static volatile boolean unavailable = false;

    /**
     * Tries to clone the content of a file into the destination, replacing it if it
     * exists.
     *
     * @return true if the destination was completely cloned. If false, the
     *         destination must be written in another way: it may not exist or may
     *         be incomplete.
     */
    public static boolean clone(Path source, Path dest) {
        if (unavailable) {
            return false;
        }
        try {
            Path src = source.toAbsolutePath();
            Path dst = dest.toAbsolutePath();
            Path root = src.getRoot();
            // blocks can only be shared inside the same volume
            if (root == null || !root.equals(dst.getRoot()) || !supportsBlockCloning(root.toString())) {
                return false;
            }
            return clone(toWin32Path(src), toWin32Path(dst));

        } catch (Throwable t) {
            // e.g. JNA could not be loaded
            unavailable = true;
            logger.warn("Block cloning disabled: {}", t.toString());
            return false;
        }
    }

    private static Kernel32 getKernel32() {
        if (kernel32 == null) {
            synchronized (WindowsBlockCloner.class) {
                if (kernel32 == null) {
                    kernel32 = Native.load("kernel32", Kernel32.class);
                }
            }
        }
        return kernel32;
    }

    private static boolean supportsBlockCloning(String root) {
        return volumeSupport.computeIfAbsent(root.toLowerCase(), k -> {
            IntByReference flags = new IntByReference();
            String rootPath = root.endsWith("\\") ? root : root + "\\";
            boolean ok = getKernel32().GetVolumeInformationW(new WString(rootPath), null, 0, null, null, flags, null, 0);
            return ok && (flags.getValue() & FILE_SUPPORTS_BLOCK_REFCOUNTING) != 0;
        });
    }

    private static WString toWin32Path(Path path) {
        String str = path.toString();
        if (str.length() >= MAX_PATH && !str.startsWith("\\\\?\\")) {
            str = str.startsWith("\\\\") ? "\\\\?\\UNC\\" + str.substring(2) : "\\\\?\\" + str;
        }
        return new WString(str);
    }

    private static boolean isValid(Pointer handle) {
        return handle != null && Pointer.nativeValue(handle) != -1;
    }

    private static boolean clone(WString source, WString dest) {
        Kernel32 k32 = getKernel32();
        Pointer src = k32.CreateFileW(source, GENERIC_READ, FILE_SHARE_ALL, null, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, null);
        if (!isValid(src)) {
            return false;
        }
        Pointer dst = null;
        try {
            LongByReference sizeRef = new LongByReference();
            Memory fileInfo = new Memory(BY_HANDLE_FILE_INFORMATION_SIZE);
            Memory srcIntegrity = new Memory(INTEGRITY_INFORMATION_SIZE);
            IntByReference returned = new IntByReference();
            if (!k32.GetFileSizeEx(src, sizeRef) || !k32.GetFileInformationByHandle(src, fileInfo)
                    || !k32.DeviceIoControl(src, FSCTL_GET_INTEGRITY_INFORMATION, null, 0, srcIntegrity, INTEGRITY_INFORMATION_SIZE, returned, null)) {
                return false;
            }
            long size = sizeRef.getValue();
            long clusterSize = srcIntegrity.getInt(INTEGRITY_INFORMATION_CLUSTER_SIZE_OFFSET) & 0xFFFFFFFFL;
            if (size == 0 || clusterSize == 0) {
                return false;
            }

            dst = k32.CreateFileW(dest, GENERIC_READ | GENERIC_WRITE, 0, null, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, null);
            if (!isValid(dst)) {
                return false;
            }

            // source and destination must have the same sparse and integrity settings
            boolean sparse = (fileInfo.getInt(0) & FILE_ATTRIBUTE_SPARSE_FILE) != 0;
            if (sparse && !k32.DeviceIoControl(dst, FSCTL_SET_SPARSE, null, 0, null, 0, returned, null)) {
                return false;
            }
            Memory dstIntegrity = new Memory(INTEGRITY_INFORMATION_SIZE);
            if (!k32.DeviceIoControl(dst, FSCTL_GET_INTEGRITY_INFORMATION, null, 0, dstIntegrity, INTEGRITY_INFORMATION_SIZE, returned, null)) {
                return false;
            }
            // checksum algorithm (2 bytes), reserved (2 bytes) and flags (4 bytes)
            if (srcIntegrity.getLong(0) != dstIntegrity.getLong(0) && !k32.DeviceIoControl(dst, FSCTL_SET_INTEGRITY_INFORMATION, srcIntegrity, SET_INTEGRITY_INFORMATION_SIZE, null, 0, returned, null)) {
                return false;
            }

            if (!k32.SetFilePointerEx(dst, size, null, FILE_BEGIN) || !k32.SetEndOfFile(dst)) {
                return false;
            }

            // DUPLICATE_EXTENTS_DATA: source handle, source offset, target offset, byte count
            int offset = Native.POINTER_SIZE;
            Memory request = new Memory(offset + 3 * Long.BYTES);
            for (long position = 0; position < size; position += MAX_CLONE_REQUEST) {
                // ranges must end at a cluster boundary, the last one may go beyond the end of the file
                long count = Math.min(MAX_CLONE_REQUEST, size - position);
                count = (count + clusterSize - 1) / clusterSize * clusterSize;
                request.setPointer(0, src);
                request.setLong(offset, position);
                request.setLong(offset + Long.BYTES, position);
                request.setLong(offset + 2 * Long.BYTES, count);
                if (!k32.DeviceIoControl(dst, FSCTL_DUPLICATE_EXTENTS_TO_FILE, request, (int) request.size(), null, 0, returned, null)) {
                    logger.debug("Block cloning failed with error {}", Native.getLastError());
                    return false;
                }
            }
            return true;

        } finally {
            if (isValid(dst)) {
                k32.CloseHandle(dst);
            }
            k32.CloseHandle(src);
        }
    }

}
