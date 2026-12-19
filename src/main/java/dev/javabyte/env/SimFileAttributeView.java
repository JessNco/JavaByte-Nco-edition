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
 * the virtual disk, each time as they then are. The setters accept what they are given and
 * change nothing, as {@code Files.setAttribute} does here: the virtual disk keeps no
 * permissions, owners or flags.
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

    @Override public UserPrincipal getOwner() { return new SimPrincipal(owner); }

    @Override public void setTimes(FileTime lastModifiedTime, FileTime lastAccessTime, FileTime createTime) { }
    @Override public void setReadOnly(boolean value) { }
    @Override public void setHidden(boolean value) { }
    @Override public void setSystem(boolean value) { }
    @Override public void setArchive(boolean value) { }
    @Override public void setPermissions(Set<PosixFilePermission> permissions) { }
    @Override public void setGroup(GroupPrincipal group) { }
    @Override public void setOwner(UserPrincipal newOwner) { }
}
