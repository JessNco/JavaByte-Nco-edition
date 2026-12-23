package dev.javabyte.env;

import dev.javabyte.report.EventLog;
import dev.javabyte.vm.VirtualMachine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * An in-memory file system that the guest program sees instead of the real disk.
 *
 * <p>It speaks the path syntax of the emulated operating system (Windows by default, because
 * that is what most Java malware targets) regardless of the system the emulator runs on. Path
 * handling is therefore implemented here rather than delegated to {@code java.io.File}, whose
 * behaviour follows the host.
 *
 * <p>Reads of files that do not exist fail truthfully and are reported, which tells the analyst
 * exactly which fixtures a sample is looking for.
 */
public final class VirtualFileSystem {

    /** One file or directory. */
    public static final class Node {
        public final String path;
        public final boolean directory;
        public byte[] data;
        public long modified;
        /** True if the guest created or changed it; such files are saved as dropped artifacts. */
        public boolean touchedByGuest;
        /** True for a file from {@code environment.files}, an override the report has to name when it is used. */
        boolean fromConfig;

        Node(String path, boolean directory, byte[] data, long modified) {
            this.path = path;
            this.directory = directory;
            this.data = data;
            this.modified = modified;
        }
    }

    private final boolean windows;
    private final char separator;
    private final EventLog events;
    private final long maxWrittenBytes;
    private final Map<String, Node> nodes = new LinkedHashMap<>();
    /** A sample can register paths in a loop; past this many the rest are not remembered. */
    private static final int MAX_DELETE_ON_EXIT = 10_000;
    /** Absolute paths given to {@code File.deleteOnExit}, in registration order, each once. */
    private final java.util.Set<String> deleteOnExit = new java.util.LinkedHashSet<>();
    private final List<SimFileOutputStream> openOutputs = new ArrayList<>();
    /** Files the sample wrote that {@link #deleteMarkedOnExit} removed; at most {@link #MAX_DELETE_ON_EXIT}. */
    private final List<Node> removedOnExit = new ArrayList<>();
    /** Commit actions of the channels that own a file and are still open ({@link SimFileChannel#open}). */
    private final List<Runnable> openChannels = new ArrayList<>();
    private String workingDirectory;
    private long writtenBytes;
    /** The time new files and folders are stamped with: the moment the run started. */
    private final long now;

    /**
     * @param windows whether paths follow Windows rules (drive letters, backslashes, no case)
     * @param maxWrittenBytes the most the guest may write in all
     * @param now the time new files are stamped with
     */
    public VirtualFileSystem(boolean windows, EventLog events, long maxWrittenBytes, long now) {
        this.windows = windows;
        this.separator = windows ? '\\' : '/';
        this.events = events;
        this.maxWrittenBytes = maxWrittenBytes;
        this.now = now;
        this.workingDirectory = windows ? "C:\\" : "/";
    }

    // ------------------------------------------------------------------ path syntax

    public char separator() {
        return separator;
    }

    public boolean isWindows() {
        return windows;
    }

    public void setWorkingDirectory(String directory) {
        this.workingDirectory = normalise(directory);
    }

    /** Applies the emulated OS's separator and removes duplicate and trailing separators. */
    public String normalise(String path) {
        String p = windows ? path.replace('/', '\\') : path;
        if (windows && p.length() >= 3 && p.charAt(0) == separator && p.charAt(2) == ':' && Character.isLetter(p.charAt(1))) {
            // "/C:/dir", the form a file: URL's path takes, is accepted by Windows as "C:\dir".
            p = p.substring(1);
        }
        StringBuilder out = new StringBuilder(p.length());
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            // Keep a leading double separator: on Windows it starts a UNC path.
            boolean duplicate = c == separator && out.length() > (windows ? 1 : 0)
                    && out.charAt(out.length() - 1) == separator;
            if (!duplicate) {
                out.append(c);
            }
        }
        int rootLength = rootLength(out.toString());
        while (out.length() > Math.max(rootLength, 1) && out.charAt(out.length() - 1) == separator) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    /** Length of the root prefix: {@code C:\} is 3, {@code /} is 1, a relative path is 0. */
    private int rootLength(String path) {
        if (windows) {
            if (path.length() >= 2 && path.charAt(1) == ':' && Character.isLetter(path.charAt(0))) {
                return path.length() >= 3 && path.charAt(2) == separator ? 3 : 2;
            }
            return path.startsWith("\\\\") ? 2 : path.startsWith("\\") ? 1 : 0;
        }
        return path.startsWith("/") ? 1 : 0;
    }

    public boolean isAbsolute(String path) {
        String p = normalise(path);
        return windows ? rootLength(p) >= 3 || p.startsWith("\\\\") : p.startsWith("/");
    }

    /** Absolute form with {@code .} and {@code ..} resolved; this is the canonical path too. */
    public String absolute(String path) {
        String p = normalise(path);
        if (!isAbsolute(p)) {
            if (windows && p.startsWith("\\")) {
                p = workingDirectory.substring(0, 2) + p; // rooted on the current drive
            } else {
                p = p.isEmpty() ? workingDirectory : join(workingDirectory, p);
            }
        }
        int rootLength = rootLength(p);
        String root = p.substring(0, rootLength);
        List<String> parts = new ArrayList<>();
        for (String part : p.substring(rootLength).split(windows ? "\\\\" : "/")) {
            if (part.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.add(part);
            }
        }
        return root + String.join(String.valueOf(separator), parts);
    }

    /**
     * A child path under a parent, with exactly one separator between them. Leading separators
     * of the child are dropped, so the result is always under the parent; an empty parent gives
     * the child alone.
     */
    public String join(String parent, String child) {
        if (parent.isEmpty()) {
            return normalise(child);
        }
        String p = normalise(parent);
        String c = normalise(child);
        while (c.startsWith(String.valueOf(separator))) {
            c = c.substring(1);
        }
        return p.endsWith(String.valueOf(separator)) ? p + c : p + separator + c;
    }

    /** Last path element, as {@code File.getName()} defines it. */
    public String name(String path) {
        String p = normalise(path);
        int cut = Math.max(p.lastIndexOf(separator), rootLength(p) - 1);
        return p.substring(cut + 1);
    }

    /** Parent path, or null if there is none, as {@code File.getParent()} defines it. */
    public String parent(String path) {
        String p = normalise(path);
        int rootLength = rootLength(p);
        int cut = p.lastIndexOf(separator);
        if (cut < rootLength) {
            return rootLength > 0 && p.length() > rootLength ? p.substring(0, rootLength) : null;
        }
        return p.substring(0, cut);
    }

    private String key(String path) {
        String absolute = absolute(path);
        // Windows file names are case-insensitive; samples rely on that (e.g. %APPDATA% casing).
        return windows ? absolute.toLowerCase(Locale.ROOT) : absolute;
    }

    // ------------------------------------------------------------------ fixtures (no events)

    /** Adds a pre-existing file, creating parent directories. */
    public void addFile(String path, byte[] data) {
        addDirectory(parent(absolute(path)));
        nodes.put(key(path), new Node(absolute(path), false, data, now));
    }

    /** Marks a file as one the config supplied ({@code environment.files}). */
    public void markFromConfig(String path) {
        node(path).fromConfig = true;
    }

    private void countIfFromConfig(Node node) {
        if (node.fromConfig && !node.touchedByGuest) {
            events.steering().took("environment.files", node.path);
        }
    }

    /** Adds a folder and its parents as part of the machine, not as something the guest made. */
    public void addDirectory(String path) {
        for (String current = path == null ? null : absolute(path); current != null; current = parent(current)) {
            nodes.putIfAbsent(key(current), new Node(current, true, null, now));
        }
    }

    // ------------------------------------------------------------------ guest operations

    public Node node(String path) {
        return nodes.get(key(path));
    }

    /**
     * Whether a file or folder is there; each question the guest asks is recorded once as {@code
     * file.check}.
     */
    public boolean exists(String path) {
        boolean exists = nodes.containsKey(key(path));
        if (exists) {
            countIfFromConfig(nodes.get(key(path)));
        } else {
            events.steering().fileMissing(absolute(path));
        }
        events.addOnce("exists:" + key(path), "file", "check", "path", absolute(path), "exists", exists);
        return exists;
    }

    public boolean isDirectory(String path) {
        Node node = node(path);
        return node != null && node.directory;
    }

    public boolean isFile(String path) {
        Node node = node(path);
        return node != null && !node.directory;
    }

    /** @return the file's bytes, or null if it does not exist or is a directory */
    public byte[] read(String path) {
        Node node = node(path);
        if (node == null || node.directory) {
            events.addOnce("miss:" + key(path), "file", "read-missing", "path", absolute(path));
            events.steering().fileMissing(absolute(path));
            return null;
        }
        countIfFromConfig(node);
        events.addOnce("read:" + key(path), "file", "read", "path", node.path, "size", node.data.length);
        return node.data;
    }

    /**
     * Ends the run if an open file has grown past what the sample may still write.
     *
     * <p>Open files buffer in memory and are only counted by {@link #write} when committed, so
     * without this check a loop that writes to one stream for ever would exhaust the emulator's
     * heap long before the limit was consulted.
     *
     * @param bufferedSize the size the open file has, or is about to have
     */
    public void checkBuffered(long bufferedSize) {
        if (bufferedSize < 0 || writtenBytes + bufferedSize > maxWrittenBytes) {
            throw writeLimitReached();
        }
    }

    private static dev.javabyte.vm.EmulationAbort writeLimitReached() {
        return new dev.javabyte.vm.EmulationAbort(dev.javabyte.vm.EmulationAbort.Reason.POLICY,
                "sample wrote more than limits.maxWrittenBytes to the virtual file system");
    }

    /** Creates or replaces a file. Parent directories are created implicitly. */
    public void write(String path, byte[] data) {
        writtenBytes += data.length;
        if (writtenBytes > maxWrittenBytes) {
            throw writeLimitReached();
        }
        addDirectory(parent(absolute(path)));
        Node node = new Node(absolute(path), false, data, now);
        node.touchedByGuest = true;
        nodes.put(key(path), node);
        events.add("file", "write", "path", node.path, "size", data.length,
                "sha256", VirtualMachine.sha256(data), "preview", dev.javabyte.vm.Values.preview(data, 96));
    }

    /** Creates an empty file; false if something is already there, as {@code File.createNewFile} answers. */
    public boolean createFile(String path) {
        if (nodes.containsKey(key(path))) {
            return false;
        }
        write(path, new byte[0]);
        return true;
    }

    /** Creates a folder and any missing parents; false if it already exists. */
    public boolean mkdirs(String path) {
        if (nodes.containsKey(key(path))) {
            return false;
        }
        addDirectory(absolute(path));
        nodes.get(key(path)).touchedByGuest = true;
        events.add("file", "mkdir", "path", absolute(path));
        return true;
    }

    /** Deletes a file or an empty folder; false if nothing is there or the folder has contents. */
    public boolean delete(String path) {
        Node target = nodes.get(key(path));
        if (target != null && target.directory && hasChildren(path)) {
            // As on a real disk: wipers and cleanup code delete contents first and rely on
            // this failing otherwise.
            events.add("file", "delete", "path", absolute(path), "existed", true, "result", "refused: directory not empty");
            return false;
        }
        Node removed = nodes.remove(key(path));
        events.add("file", "delete", "path", absolute(path), "existed", removed != null);
        return removed != null;
    }

    /** Remembers a {@code File.deleteOnExit} request; the file goes when the run ends as a JVM exit would. */
    public void deleteOnExit(String path) {
        if (deleteOnExit.size() < MAX_DELETE_ON_EXIT) {
            deleteOnExit.add(absolute(path));
        }
    }

    /**
     * Deletes what {@link #deleteOnExit} collected, last registered first as a JVM does, each
     * with a {@code file.delete} event. A file the sample wrote is still listed by
     * {@link #guestFiles}, so that its bytes are saved with the report.
     */
    public void deleteMarkedOnExit() {
        List<String> paths = new ArrayList<>(deleteOnExit);
        deleteOnExit.clear();
        for (int i = paths.size() - 1; i >= 0; i--) {
            String path = paths.get(i);
            Node target = nodes.get(key(path));
            if (target != null && target.directory && hasChildren(path)) {
                events.add("file", "delete", "path", path, "existed", true, "result", "refused: directory not empty",
                        "via", "deleteOnExit");
                continue;
            }
            Node removed = nodes.remove(key(path));
            if (removed != null && removed.touchedByGuest && !removed.directory) {
                // A dropper marks its payload for deletion as it starts it. The payload is the
                // finding, so its bytes stay available to the report after the file has gone.
                removedOnExit.add(removed);
            }
            events.add("file", "delete", "path", path, "existed", removed != null, "via", "deleteOnExit");
        }
    }

    private boolean hasChildren(String directory) {
        String base = key(directory);
        String prefix = base.endsWith(String.valueOf(separator)) ? base : base + separator;
        return nodes.keySet().stream().anyMatch(candidate -> candidate.startsWith(prefix) && candidate.length() > prefix.length());
    }

    /**
     * Moves a file or directory, as {@code File.renameTo} and {@code Files.move} do on a real
     * disk. A directory takes everything under it along: droppers often build a staging folder
     * and then rename it into place, and expect its files to be there afterwards.
     *
     * <p>A directory cannot be moved inside itself; that fails, as it does on a real disk.
     *
     * @return true if something was moved
     */
    public boolean rename(String from, String to) {
        String fromKey = key(from);
        String toKey = key(to);
        Node source = nodes.get(fromKey);
        if (source == null) {
            return false;
        }
        String fromPrefix = fromKey.endsWith(String.valueOf(separator)) ? fromKey : fromKey + separator;
        if (source.directory && toKey.startsWith(fromPrefix)) {
            events.add("file", "rename", "from", source.path, "to", absolute(to), "result", "refused: target is inside the source");
            return false;
        }
        // Collected before anything changes, so that a rename onto the same key (a change of
        // letter case on Windows) does not move entries it has just moved.
        List<Map.Entry<String, Node>> children = new ArrayList<>();
        if (source.directory && !toKey.equals(fromKey)) {
            for (Map.Entry<String, Node> entry : nodes.entrySet()) {
                if (entry.getKey().startsWith(fromPrefix) && entry.getKey().length() > fromPrefix.length()) {
                    children.add(entry);
                }
            }
        }
        nodes.remove(fromKey);
        Node moved = new Node(absolute(to), source.directory, source.data, now);
        moved.touchedByGuest = true;
        addDirectory(parent(absolute(to)));
        nodes.put(toKey, moved);
        // Each child keeps its own modification time, as a real move does; only its path changes.
        int sourceLength = source.path.length();
        for (Map.Entry<String, Node> entry : children) {
            Node child = entry.getValue();
            Node relocated = new Node(moved.path + child.path.substring(sourceLength), child.directory, child.data, child.modified);
            relocated.touchedByGuest = true;
            nodes.remove(entry.getKey());
            nodes.put(key(relocated.path), relocated);
        }
        events.add("file", "rename", "from", source.path, "to", moved.path,
                "entriesMoved", children.isEmpty() ? null : children.size());
        return true;
    }

    /** Names of the direct children of a directory, or null if it is not a directory. */
    public List<String> list(String path) {
        if (!isDirectory(path)) {
            return null;
        }
        String prefix = key(path);
        if (!prefix.endsWith(String.valueOf(separator))) {
            prefix += separator;
        }
        List<String> children = new ArrayList<>();
        for (Map.Entry<String, Node> entry : nodes.entrySet()) {
            String candidate = entry.getKey();
            if (candidate.startsWith(prefix) && candidate.length() > prefix.length()
                    && candidate.indexOf(separator, prefix.length()) < 0) {
                children.add(name(entry.getValue().path));
            }
        }
        events.addOnce("list:" + prefix, "file", "list", "path", absolute(path), "entries", children.size());
        return children;
    }

    // ------------------------------------------------------------------ bookkeeping

    void track(SimFileOutputStream stream) {
        openOutputs.add(stream);
    }

    /** As {@link #track}, for a channel that owns its file: {@code commit} writes what it holds. */
    void trackOpen(Runnable commit) {
        openChannels.add(commit);
    }

    void untrackOpen(Runnable commit) {
        openChannels.remove(commit);
    }

    /** Commits streams and channels the guest never closed, so their content still appears in the report. */
    public void commitOpenStreams() {
        new ArrayList<>(openOutputs).forEach(SimFileOutputStream::commit);
        openOutputs.clear();
        new ArrayList<>(openChannels).forEach(Runnable::run);
        openChannels.clear();
    }

    void untrack(SimFileOutputStream stream) {
        openOutputs.remove(stream);
    }

    /** Files the guest created or modified, including those deleted only by {@code deleteOnExit}. */
    public List<Node> guestFiles() {
        return java.util.stream.Stream.concat(nodes.values().stream().filter(node -> node.touchedByGuest && !node.directory),
                removedOnExit.stream()).toList();
    }
}
