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
 * 
 * The operation and its restrictions (same volume, ranges aligned to the
 * cluster size, same sparse and integrity settings in both files) are
 * described in
 * https://learn.microsoft.com/en-us/windows/win32/fileio/block-cloning
 * 
 * The values of the constants below were taken from the headers of the Windows
 * SDK named in each group. The FSCTL codes are not literals there: they are
 * built with the CTL_CODE(DeviceType, Function, Method, Access) macro of
 * winioctl.h, which is ((DeviceType << 16) | (Access << 14) | (Function << 2) |
 * Method), using FILE_DEVICE_FILE_SYSTEM (9) and METHOD_BUFFERED (0). See
 * https://learn.microsoft.com/en-us/windows-hardware/drivers/kernel/defining-i-o-control-codes
 */
public class WindowsBlockCloner {

    private static final Logger logger = LoggerFactory.getLogger(WindowsBlockCloner.class);

    /**
     * Functions of kernel32.dll used here. Parameters and return values are
     * documented in:
     * <ul>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-createfilew</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/handleapi/nf-handleapi-closehandle</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-deletefilew</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getfilesizeex</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getfileinformationbyhandle</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-setfilepointerex</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-setendoffile</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/ioapiset/nf-ioapiset-deviceiocontrol</li>
     * <li>https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getvolumeinformationw</li>
     * </ul>
     */
    private interface Kernel32 extends StdCallLibrary {

        Pointer CreateFileW(WString fileName, int desiredAccess, int shareMode, Pointer securityAttributes, int creationDisposition, int flagsAndAttributes, Pointer templateFile);

        boolean CloseHandle(Pointer handle);

        boolean DeleteFileW(WString fileName);

        boolean GetFileSizeEx(Pointer handle, LongByReference fileSize);

        boolean GetFileInformationByHandle(Pointer handle, Pointer fileInformation);

        boolean SetFilePointerEx(Pointer handle, long distanceToMove, Pointer newFilePointer, int moveMethod);

        boolean SetEndOfFile(Pointer handle);

        boolean DeviceIoControl(Pointer handle, int ioControlCode, Pointer inBuffer, int inBufferSize, Pointer outBuffer, int outBufferSize, IntByReference bytesReturned, Pointer overlapped);

        boolean GetVolumeInformationW(WString rootPathName, Pointer volumeNameBuffer, int volumeNameSize, IntByReference volumeSerialNumber, IntByReference maximumComponentLength, IntByReference fileSystemFlags,
                Pointer fileSystemNameBuffer, int fileSystemNameSize);
    }

    // Parameters of CreateFileW. Access rights and share modes are from winnt.h,
    // creation dispositions from fileapi.h:
    // https://learn.microsoft.com/en-us/windows/win32/secauthz/generic-access-rights
    private static final int GENERIC_READ = 0x80000000;
    private static final int GENERIC_WRITE = 0x40000000;
    // FILE_SHARE_READ (0x1) | FILE_SHARE_WRITE (0x2) | FILE_SHARE_DELETE (0x4)
    private static final int FILE_SHARE_ALL = 0x7;
    private static final int CREATE_ALWAYS = 2;
    private static final int OPEN_EXISTING = 3;

    // File attributes, from winnt.h:
    // https://learn.microsoft.com/en-us/windows/win32/fileio/file-attribute-constants
    private static final int FILE_ATTRIBUTE_NORMAL = 0x80;
    private static final int FILE_ATTRIBUTE_SPARSE_FILE = 0x200;

    // Move method of SetFilePointerEx, from winbase.h
    private static final int FILE_BEGIN = 0;

    // File system flag returned by GetVolumeInformationW, from winnt.h
    private static final int FILE_SUPPORTS_BLOCK_REFCOUNTING = 0x08000000;

    // Control codes of DeviceIoControl, from winioctl.h (see the class comment).

    // CTL_CODE(FILE_DEVICE_FILE_SYSTEM, 49, METHOD_BUFFERED, FILE_SPECIAL_ACCESS)
    // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ni-winioctl-fsctl_set_sparse
    private static final int FSCTL_SET_SPARSE = 0x000900C4;

    // CTL_CODE(FILE_DEVICE_FILE_SYSTEM, 159, METHOD_BUFFERED, FILE_ANY_ACCESS)
    // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ni-winioctl-fsctl_get_integrity_information
    private static final int FSCTL_GET_INTEGRITY_INFORMATION = 0x0009027C;

    // CTL_CODE(FILE_DEVICE_FILE_SYSTEM, 160, METHOD_BUFFERED, FILE_READ_DATA | FILE_WRITE_DATA)
    // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ni-winioctl-fsctl_set_integrity_information
    private static final int FSCTL_SET_INTEGRITY_INFORMATION = 0x0009C280;

    // CTL_CODE(FILE_DEVICE_FILE_SYSTEM, 209, METHOD_BUFFERED, FILE_WRITE_DATA)
    // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ni-winioctl-fsctl_duplicate_extents_to_file
    private static final int FSCTL_DUPLICATE_EXTENTS_TO_FILE = 0x00098344;

    // Sizes and offsets of the structures, read and written as raw memory.

    // BY_HANDLE_FILE_INFORMATION, dwFileAttributes is the first field:
    // https://learn.microsoft.com/en-us/windows/win32/api/fileapi/ns-fileapi-by_handle_file_information
    private static final int BY_HANDLE_FILE_INFORMATION_SIZE = 52;

    // FSCTL_GET_INTEGRITY_INFORMATION_BUFFER: ChecksumAlgorithm (2 bytes), Reserved
    // (2), Flags (4), ChecksumChunkSizeInBytes (4) and ClusterSizeInBytes (4):
    // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ns-winioctl-fsctl_get_integrity_information_buffer
    private static final int INTEGRITY_INFORMATION_SIZE = 16;
    private static final int INTEGRITY_INFORMATION_CLUSTER_SIZE_OFFSET = 12;

    // FSCTL_SET_INTEGRITY_INFORMATION_BUFFER: the first 3 fields of the one above:
    // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ns-winioctl-fsctl_set_integrity_information_buffer
    private static final int SET_INTEGRITY_INFORMATION_SIZE = 8;

    // a multiple of any cluster size, below the 4 GB limit of one request
    private static final long MAX_CLONE_REQUEST = 1L << 30;

    // Longer paths need the "\\?\" prefix, the limit is lower for folders:
    // https://learn.microsoft.com/en-us/windows/win32/fileio/maximum-file-path-limitation
    private static final int LONG_PATH_THRESHOLD = 248;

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

        } catch (LinkageError e) {
            // JNA or its native library could not be loaded
            unavailable = true;
            logger.warn("Block cloning disabled: {}", e.toString());
            return false;

        } catch (RuntimeException e) {
            logger.debug("Block cloning of {} failed: {}", source, e.toString());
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
        String key = root.toLowerCase();
        Boolean supported = volumeSupport.get(key);
        if (supported == null) {
            IntByReference flags = new IntByReference();
            String rootPath = root.endsWith("\\") ? root : root + "\\";
            if (!getKernel32().GetVolumeInformationW(new WString(rootPath), null, 0, null, null, flags, null, 0)) {
                // e.g. the volume is not ready: asked again in the next copy
                return false;
            }
            supported = (flags.getValue() & FILE_SUPPORTS_BLOCK_REFCOUNTING) != 0;
            volumeSupport.put(key, supported);
        }
        return supported;
    }

    private static WString toWin32Path(Path path) {
        String str = path.toString();
        if (str.length() >= LONG_PATH_THRESHOLD && !str.startsWith("\\\\?\\")) {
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
        boolean cloned = false;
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
            // https://learn.microsoft.com/en-us/windows/win32/api/winioctl/ns-winioctl-duplicate_extents_data
            // the 64 bits offsets are aligned to 8 bytes, whatever the size of the handle
            int offset = Long.BYTES;
            Memory request = new Memory(offset + 3 * Long.BYTES);
            request.clear();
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
            cloned = true;
            return true;

        } finally {
            if (isValid(dst)) {
                k32.CloseHandle(dst);
                if (!cloned) {
                    // do not leave the size, sparse and integrity settings applied above
                    k32.DeleteFileW(dest);
                }
            }
            k32.CloseHandle(src);
        }
    }

}
