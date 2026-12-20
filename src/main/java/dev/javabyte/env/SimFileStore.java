package dev.javabyte.env;

import java.nio.file.FileStore;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileStoreAttributeView;

/** The one volume of the simulated machine, with the sizes {@code File.getTotalSpace} reports. */
public final class SimFileStore extends FileStore {

    private final boolean windows;

    public SimFileStore(boolean windows) {
        this.windows = windows;
    }

    @Override public String name() { return windows ? "" : "/dev/sda1"; }
    @Override public String type() { return windows ? "NTFS" : "ext4"; }
    @Override public boolean isReadOnly() { return false; }
    @Override public long getTotalSpace() { return MachineProfile.VOLUME_BYTES; }
    @Override public long getUsableSpace() { return MachineProfile.VOLUME_FREE_BYTES; }
    @Override public long getUnallocatedSpace() { return MachineProfile.VOLUME_FREE_BYTES; }
    @Override public long getBlockSize() { return 4096; }

    @Override
    public boolean supportsFileAttributeView(Class<? extends FileAttributeView> type) {
        String name = type.getSimpleName();
        return supportsFileAttributeView(name.startsWith("FileOwner") ? "owner"
                : name.replace("FileAttributeView", "").toLowerCase(java.util.Locale.ROOT));
    }

    @Override
    public boolean supportsFileAttributeView(String name) {
        return name.equals("basic") || name.equals("owner") || name.equals("dos") || name.equals("posix") && !windows;
    }

    @Override
    public <V extends FileStoreAttributeView> V getFileStoreAttributeView(Class<V> type) {
        return null;
    }

    @Override
    public Object getAttribute(String attribute) {
        return switch (attribute) {
            case "totalSpace" -> getTotalSpace();
            case "usableSpace" -> getUsableSpace();
            case "unallocatedSpace" -> getUnallocatedSpace();
            default -> throw new UnsupportedOperationException("'" + attribute + "' not recognized");
        };
    }

    @Override
    public String toString() {
        return windows ? "(C:)" : "/ (/dev/sda1)";
    }
}
