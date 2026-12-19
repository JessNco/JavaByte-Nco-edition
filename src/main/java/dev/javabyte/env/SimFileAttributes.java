package dev.javabyte.env;

import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The attributes of one file or folder on the virtual disk, as read at one moment: what
 * {@code Files.readAttributes} returns and what a {@code FileVisitor} is handed. One object
 * answers for the basic, DOS and POSIX views; which of them a sample may ask for on the
 * simulated system is decided where it is created.
 */
public final class SimFileAttributes implements DosFileAttributes, PosixFileAttributes {

    private final String name;
    private final boolean directory;
    private final long size;
    private final long modified;
    private final boolean windows;
    private final String owner;

    /**
     * @param node  the file or folder; its size and time are copied now
     * @param owner the simulated user's name, who owns everything on the disk
     */
    public SimFileAttributes(VirtualFileSystem fs, VirtualFileSystem.Node node, String owner) {
        this.name = fs.name(node.path);
        this.directory = node.directory;
        this.size = node.directory ? 0 : node.data.length;
        this.modified = node.modified;
        this.windows = fs.isWindows();
        this.owner = owner;
    }

    @Override public FileTime lastModifiedTime() { return FileTime.fromMillis(modified); }
    @Override public FileTime lastAccessTime() { return FileTime.fromMillis(modified); }
    @Override public FileTime creationTime() { return FileTime.fromMillis(modified); }
    @Override public boolean isRegularFile() { return !directory; }
    @Override public boolean isDirectory() { return directory; }
    @Override public boolean isSymbolicLink() { return false; }
    @Override public boolean isOther() { return false; }
    @Override public long size() { return size; }
    @Override public Object fileKey() { return null; }

    @Override public boolean isReadOnly() { return false; }
    /** As {@code File.isHidden} answers here: a leading dot hides a name. */
    @Override public boolean isHidden() { return name.startsWith("."); }
    @Override public boolean isArchive() { return !directory; }
    @Override public boolean isSystem() { return false; }

    @Override public UserPrincipal owner() { return new SimPrincipal(owner); }
    @Override public GroupPrincipal group() { return new SimPrincipal(owner); }

    @Override
    public Set<PosixFilePermission> permissions() {
        return PosixFilePermissions.fromString(directory ? "rwxr-xr-x" : "rw-r--r--");
    }

    /**
     * The attributes by name, as {@code Files.readAttributes(path, "view:names")} and
     * {@code Files.getAttribute} give them.
     *
     * @param view "basic", "dos", "posix" or "owner"
     * @return every attribute of the view, in the order the JDK documents them
     * @throws UnsupportedOperationException if the simulated system has no such view
     */
    public Map<String, Object> byName(String view) {
        Map<String, Object> all = new LinkedHashMap<>();
        if (view.equals("owner") || view.equals("posix") && !windows) {
            all.put("owner", owner());
        }
        if (view.equals("owner")) {
            return all;
        }
        if (!view.equals("basic") && !view.equals("dos") && !(view.equals("posix") && !windows)) {
            throw new UnsupportedOperationException("View '" + view + "' not available");
        }
        all.put("lastModifiedTime", lastModifiedTime());
        all.put("lastAccessTime", lastAccessTime());
        all.put("creationTime", creationTime());
        all.put("size", size);
        all.put("isRegularFile", !directory);
        all.put("isDirectory", directory);
        all.put("isSymbolicLink", false);
        all.put("isOther", false);
        all.put("fileKey", null);
        if (view.equals("dos")) {
            all.put("readonly", false);
            all.put("hidden", isHidden());
            all.put("system", false);
            all.put("archive", isArchive());
        } else if (view.equals("posix")) {
            all.put("permissions", permissions());
            all.put("group", group());
        }
        return all;
    }
}
