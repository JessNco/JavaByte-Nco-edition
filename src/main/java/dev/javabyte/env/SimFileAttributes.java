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

    private final boolean directory;
    private final long size;
    private final long modified;
    private final boolean windows;
    private final String owner;
    private final String group;
    private final long created;
    private final long accessed;
    private final boolean hidden;
    private final boolean readOnly;
    private final boolean system;
    private final boolean archive;
    private final String permissions;

    /**
     * @param node  the file or folder; its size and time are copied now
     * @param owner the simulated user's name, who owns everything on the disk
     */
    public SimFileAttributes(VirtualFileSystem fs, VirtualFileSystem.Node node, String owner) {
        this.directory = node.directory;
        this.size = node.directory ? 0 : node.data.length;
        this.modified = node.modified;
        this.windows = fs.isWindows();
        this.owner = node.owner != null ? node.owner : owner;
        this.group = node.group != null ? node.group : owner;
        this.created = node.created != null ? node.created : node.modified;
        this.accessed = node.accessed != null ? node.accessed : node.modified;
        this.hidden = fs.isHidden(node.path);
        this.readOnly = node.readOnly;
        this.system = node.system;
        this.archive = node.archive != null ? node.archive : !node.directory;
        this.permissions = node.permissions != null ? node.permissions : node.directory ? "rwxr-xr-x" : "rw-r--r--";
    }

    @Override public FileTime lastModifiedTime() { return FileTime.fromMillis(modified); }
    @Override public FileTime lastAccessTime() { return FileTime.fromMillis(accessed); }
    @Override public FileTime creationTime() { return FileTime.fromMillis(created); }
    @Override public boolean isRegularFile() { return !directory; }
    @Override public boolean isDirectory() { return directory; }
    @Override public boolean isSymbolicLink() { return false; }
    @Override public boolean isOther() { return false; }
    @Override public long size() { return size; }
    @Override public Object fileKey() { return null; }

    @Override public boolean isReadOnly() { return readOnly; }
    /** As {@code File.isHidden} answers here: the hidden flag, or on a POSIX system a leading dot. */
    @Override public boolean isHidden() { return hidden; }
    @Override public boolean isArchive() { return archive; }
    @Override public boolean isSystem() { return system; }

    @Override public UserPrincipal owner() { return new SimPrincipal(owner); }
    @Override public GroupPrincipal group() { return new SimPrincipal(group); }

    @Override
    public Set<PosixFilePermission> permissions() {
        return PosixFilePermissions.fromString(permissions);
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
            all.put("readonly", readOnly);
            all.put("hidden", isHidden());
            all.put("system", system);
            all.put("archive", isArchive());
        } else if (view.equals("posix")) {
            all.put("permissions", permissions());
            all.put("group", group());
        }
        return all;
    }
}
