package dev.javabyte.env;

import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.NoSuchFileException;
import java.util.Set;

/**
 * What {@code Files.getFileAttributeView} returns: a way to read the attributes of one path of
 * the virtual disk, each time as they then are, and to change them. A change is kept on the
 * file, so later questions about it agree, and is reported as {@code file.attribute}: hiding,
 * write-protecting or back-dating a dropped file is something an analyst wants to see.
 * {@code Files.setAttribute} and its relatives go through the same setters.
 */
public final class SimFileAttributeView implements DosFileAttributeView, PosixFileAttributeView, FileOwnerAttributeView {

    private final VirtualFileSystem fs;
    private final String path;
    private final String owner;
    private final String name;

    /** @param name the view's name: "basic", "dos", "posix" or "owner" */
    public SimFileAttributeView(VirtualFileSystem fs, String path, String owner, String name) {
        this.fs = fs;
        this.path = path;
        this.owner = owner;
        this.name = name;
    }

    @Override public String name() { return name; }

    @Override
    public SimFileAttributes readAttributes() throws NoSuchFileException {
        VirtualFileSystem.Node node = fs.node(path);
        if (node == null) {
            throw new NoSuchFileException(path);
        }
        return new SimFileAttributes(fs, node, owner);
    }

    @Override
    public UserPrincipal getOwner() throws NoSuchFileException {
        return readAttributes().owner();
    }

    private VirtualFileSystem.Node node() throws NoSuchFileException {
        VirtualFileSystem.Node node = fs.node(path);
        if (node == null) {
            throw new NoSuchFileException(path);
        }
        return node;
    }

    @Override
    public void setTimes(FileTime lastModifiedTime, FileTime lastAccessTime, FileTime createTime) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        if (lastModifiedTime != null) {
            node.modified = lastModifiedTime.toMillis();
            fs.attributeChanged(node, "lastModifiedTime", lastModifiedTime);
        }
        if (lastAccessTime != null) {
            node.accessed = lastAccessTime.toMillis();
            fs.attributeChanged(node, "lastAccessTime", lastAccessTime);
        }
        if (createTime != null) {
            node.created = createTime.toMillis();
            fs.attributeChanged(node, "creationTime", createTime);
        }
    }

    @Override
    public void setReadOnly(boolean value) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.readOnly = value;
        fs.attributeChanged(node, "dos:readonly", value);
    }

    @Override
    public void setHidden(boolean value) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.hidden = value;
        fs.attributeChanged(node, "dos:hidden", value);
    }

    @Override
    public void setSystem(boolean value) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.system = value;
        fs.attributeChanged(node, "dos:system", value);
    }

    @Override
    public void setArchive(boolean value) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.archive = value;
        fs.attributeChanged(node, "dos:archive", value);
    }

    @Override
    public void setPermissions(Set<PosixFilePermission> permissions) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.permissions = java.nio.file.attribute.PosixFilePermissions.toString(permissions);
        fs.attributeChanged(node, "posix:permissions", node.permissions);
    }

    @Override
    public void setGroup(GroupPrincipal group) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.group = group.getName();
        fs.attributeChanged(node, "posix:group", node.group);
    }

    @Override
    public void setOwner(UserPrincipal newOwner) throws NoSuchFileException {
        VirtualFileSystem.Node node = node();
        node.owner = newOwner.getName();
        fs.attributeChanged(node, "owner:owner", node.owner);
    }
}
