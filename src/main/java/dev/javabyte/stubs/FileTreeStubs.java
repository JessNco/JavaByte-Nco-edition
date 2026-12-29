package dev.javabyte.stubs;

import dev.javabyte.env.SimDirectoryStream;
import dev.javabyte.env.SimFileAttributeView;
import dev.javabyte.env.SimFileAttributes;
import dev.javabyte.env.SimFileChannel;
import dev.javabyte.env.SimFileStore;
import dev.javabyte.env.SimPath;
import dev.javabyte.env.SimPrincipal;
import dev.javabyte.env.SimStreamChannel;
import dev.javabyte.env.VirtualFileSystem;
import dev.javabyte.host.CallContext;
import dev.javabyte.vm.VirtualMachine;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channel;
import java.nio.channels.Channels;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

/**
 * The parts of {@code java.nio.file} that walk folders, read attributes and open channels, all
 * over the {@link VirtualFileSystem}. This is how newer samples collect files to steal or to
 * encrypt and how they write what they download; {@link FileStubs} has the rest of
 * {@code Files} and passes these methods on.
 *
 * <p>A visitor, filter or matcher the sample supplies is its own code. It is called from here
 * on the thread that made the call, in the order a JVM calls it, so what it does is
 * interpreted and recorded like the rest of the sample.
 */
final class FileTreeStubs {

    private FileTreeStubs() {}

    /** Installs the channel stubs; the {@code Files} methods are reached through {@link #files}. */
    static void install(VirtualMachine vm) {
        VirtualFileSystem fs = vm.env.files;
        vm.stubs.on("java/nio/channels/FileChannel", "open", ctx -> {
            if (!(ctx.arg(0) instanceof Path path)) {
                throw ctx.raise(new NullPointerException());
            }
            return openChannel(fs, path.toString(), ctx);
        });
        // A channel over a stream only passes bytes on, so it is as safe as the stream. The
        // JDK's own method is not used: for a real file stream it returns that stream's real
        // channel, and the sample's streams are never real ones.
        vm.stubs.on("java/nio/channels/Channels", "newChannel", ctx -> {
            if (ctx.arg(0) instanceof InputStream in && in.getClass() != java.io.FileInputStream.class) {
                return new SimStreamChannel(in);
            }
            if (ctx.arg(0) instanceof OutputStream out && out.getClass() != java.io.FileOutputStream.class) {
                return new SimStreamChannel(out);
            }
            if (ctx.arg(0) == null) {
                throw ctx.raise(new NullPointerException());
            }
            return vm.router.blocked(ctx.owner, ctx.name, ctx.desc, "method", ctx.args);
        });
        // The reverse: a stream over one of the emulator's channels.
        vm.stubs.on("java/nio/channels/Channels", "newInputStream", ctx -> ownChannel(ctx.arg(0))
                ? Channels.newInputStream((java.nio.channels.ReadableByteChannel) ctx.arg(0))
                : vm.router.blocked(ctx.owner, ctx.name, ctx.desc, "method", ctx.args));
        vm.stubs.on("java/nio/channels/Channels", "newOutputStream", ctx -> ownChannel(ctx.arg(0))
                ? Channels.newOutputStream((java.nio.channels.WritableByteChannel) ctx.arg(0))
                : vm.router.blocked(ctx.owner, ctx.name, ctx.desc, "method", ctx.args));
    }

    private static boolean ownChannel(Object channel) {
        return channel instanceof SimFileChannel || channel instanceof SimStreamChannel
                || channel instanceof dev.javabyte.env.SimSocketChannel;
    }

    /** The {@code Files} methods this class answers. */
    static boolean handles(String name) {
        return switch (name) {
            case "newByteChannel", "walkFileTree", "walk", "find", "newDirectoryStream", "readAttributes", "getAttribute",
                    "getLastModifiedTime", "getOwner", "getFileStore", "getFileAttributeView", "getPosixFilePermissions" -> true;
            default -> false;
        };
    }

    /** One of the methods {@link #handles} names; {@code first} is its path argument as text. */
    static Object files(VirtualMachine vm, VirtualFileSystem fs, CallContext ctx, String first) throws IOException {
        try {
            return answer(vm, fs, ctx, first);
        } catch (UnsupportedOperationException | IllegalArgumentException expected) {
            // What a real file system answers for a view it lacks, an attribute it does not
            // know or a glob it cannot read: the sample's to catch, not a fault of the emulator.
            throw ctx.raise(expected);
        }
    }

    @SuppressWarnings("unchecked")
    private static Object answer(VirtualMachine vm, VirtualFileSystem fs, CallContext ctx, String first) throws IOException {
        String user = vm.env.machine.userName;
        switch (ctx.name) {
            case "newByteChannel":
                return openChannel(fs, first, ctx);
            case "walkFileTree": {
                // (start, visitor) or (start, options, maxDepth, visitor)
                Object visitor = ctx.arg(ctx.argCount() - 1);
                int depth = ctx.argCount() == 4 ? ctx.intArg(2) : Integer.MAX_VALUE;
                if (!(visitor instanceof FileVisitor<?>)) {
                    throw ctx.raise(new NullPointerException());
                }
                if (depth < 0) {
                    throw ctx.raise(new IllegalArgumentException("'maxDepth' is negative"));
                }
                visit(fs, user, first, depth, (FileVisitor<Path>) visitor, true);
                return ctx.arg(0);
            }
            case "walk": {
                // (start, options...) or (start, maxDepth, options...)
                List<Path> found = new ArrayList<>();
                collect(fs, user, first, ctx.arg(1) instanceof Integer ? ctx.intArg(1) : Integer.MAX_VALUE, null, found, true);
                return found.stream();
            }
            case "find": {
                // The matcher is the sample's; every call to it is made now, on this thread,
                // and not later from inside the stream.
                List<Path> found = new ArrayList<>();
                if (!(ctx.arg(2) instanceof BiPredicate<?, ?>)) {
                    throw ctx.raise(new NullPointerException());
                }
                collect(fs, user, first, ctx.intArg(1), (BiPredicate<Path, Object>) ctx.arg(2), found, true);
                return found.stream();
            }
            case "newDirectoryStream":
                return directoryStream(fs, first, ctx.argCount() > 1 ? ctx.arg(1) : null);
            case "readAttributes": {
                SimFileAttributes attributes = attributes(fs, user, first);
                if (ctx.arg(1) instanceof String names) {
                    return byName(attributes, names);
                }
                String type = ctx.arg(1) instanceof Class<?> c ? c.getSimpleName() : String.valueOf(ctx.arg(1));
                viewOrRefuse(fs, type);
                return attributes;
            }
            case "getAttribute": {
                String name = ctx.stringArg(1);
                if (name.contains("*") || name.contains(",")) {
                    throw new IllegalArgumentException(name);
                }
                return byName(attributes(fs, user, first), name).values().iterator().next();
            }
            case "getLastModifiedTime":
                return attributes(fs, user, first).lastModifiedTime();
            case "getOwner":
                return attributes(fs, user, first).owner();
            case "getPosixFilePermissions":
                viewOrRefuse(fs, "Posix");
                return attributes(fs, user, first).permissions();
            case "getFileStore":
                attributes(fs, user, first);
                return new SimFileStore(fs.isWindows());
            case "getFileAttributeView": {
                String type = ctx.arg(1) instanceof Class<?> c ? c.getSimpleName() : String.valueOf(ctx.arg(1));
                String view = viewName(type);
                // As the real method: null for a view this kind of system does not have.
                return view == null || view.equals("posix") && fs.isWindows()
                        ? null : new SimFileAttributeView(fs, first, user, view);
            }
            default:
                throw new IllegalStateException(ctx.name);
        }
    }

    // ------------------------------------------------------------------ channels

    /**
     * {@code FileChannel.open} and {@code Files.newByteChannel}: the options decide whether
     * the file must exist, must not, or is created, as on a real disk.
     */
    private static SimFileChannel openChannel(VirtualFileSystem fs, String path, CallContext ctx) throws IOException {
        List<Object> options = new ArrayList<>();
        for (int i = 1; i < ctx.argCount(); i++) {
            if (ctx.arg(i) instanceof Object[] several) {
                options.addAll(List.of(several));
            } else if (ctx.arg(i) instanceof Collection<?> several) {
                options.addAll(several);
            }
        }
        boolean append = options.contains(StandardOpenOption.APPEND);
        boolean writable = append || options.contains(StandardOpenOption.WRITE);
        boolean readable = !writable || options.contains(StandardOpenOption.READ);
        if (append && options.contains(StandardOpenOption.READ)) {
            throw ctx.raise(new IllegalArgumentException("READ + APPEND not allowed"));
        }
        if (append && options.contains(StandardOpenOption.TRUNCATE_EXISTING)) {
            throw ctx.raise(new IllegalArgumentException("APPEND + TRUNCATE_EXISTING not allowed"));
        }
        if (fs.isDirectory(path)) {
            throw new java.nio.file.FileSystemException(path, null, fs.isWindows() ? "Access is denied" : "Is a directory");
        }
        boolean exists = fs.isFile(path);
        if (writable && exists && options.contains(StandardOpenOption.CREATE_NEW)) {
            throw new FileAlreadyExistsException(path);
        }
        if (!exists) {
            if (!writable || !options.contains(StandardOpenOption.CREATE) && !options.contains(StandardOpenOption.CREATE_NEW)) {
                fs.read(path); // reported as a file the sample looked for
                throw new NoSuchFileException(path);
            }
        } else if (writable && fs.isReadOnly(path)) {
            throw new java.nio.file.AccessDeniedException(path);
        } else if (!writable) {
            fs.read(path); // reported as read, as opening a stream on it is
        }
        return SimFileChannel.open(fs, path, readable, writable, writable && !append && options.contains(StandardOpenOption.TRUNCATE_EXISTING), append);
    }

    // ------------------------------------------------------------------ attributes

    /** The attributes of a path the sample asked about by name: the question is recorded, as a {@code file.check}. */
    private static SimFileAttributes attributes(VirtualFileSystem fs, String user, String path) throws NoSuchFileException {
        fs.exists(path);
        return found(fs, user, path);
    }

    /** The attributes of an entry met during a walk, which the folder's {@code file.list} already accounts for. */
    private static SimFileAttributes found(VirtualFileSystem fs, String user, String path) throws NoSuchFileException {
        VirtualFileSystem.Node node = fs.node(path);
        if (node == null) {
            throw new NoSuchFileException(path);
        }
        return new SimFileAttributes(fs, node, user);
    }

    /** "basic", "dos", "posix" or "owner" for an attribute class or view class, by its simple name; null for another. */
    private static String viewName(String simpleName) {
        return simpleName.startsWith("Basic") ? "basic" : simpleName.startsWith("Dos") ? "dos"
                : simpleName.startsWith("Posix") ? "posix" : simpleName.startsWith("FileOwner") ? "owner" : null;
    }

    /** Refuses, as a real file system does, a view the simulated system lacks: POSIX on Windows, or an unknown one. */
    private static void viewOrRefuse(VirtualFileSystem fs, String simpleName) {
        String view = viewName(simpleName);
        if (view == null || view.equals("posix") && fs.isWindows()) {
            throw new UnsupportedOperationException();
        }
    }

    /** {@code "size,isDirectory"}, {@code "dos:hidden"} or {@code "posix:*"}: the named attributes of one view. */
    private static Map<String, Object> byName(SimFileAttributes attributes, String names) {
        int colon = names.indexOf(':');
        String view = colon < 0 ? "basic" : names.substring(0, colon);
        Map<String, Object> all = attributes.byName(view);
        Map<String, Object> chosen = new LinkedHashMap<>();
        for (String name : names.substring(colon + 1).split(",")) {
            if (name.equals("*")) {
                return all;
            }
            if (!all.containsKey(name)) {
                throw new IllegalArgumentException("'" + name + "' not recognized");
            }
            chosen.put(name, all.get(name));
        }
        return chosen;
    }

    // ------------------------------------------------------------------ folders

    /** {@code Files.newDirectoryStream}: all entries, those matching a glob, or those a filter accepts. */
    @SuppressWarnings("unchecked")
    private static SimDirectoryStream directoryStream(VirtualFileSystem fs, String directory, Object choice) throws IOException {
        List<String> names = fs.isDirectory(directory) ? fs.list(directory) : null;
        if (names == null) {
            throw fs.exists(directory) ? new NotDirectoryException(directory) : new NoSuchFileException(directory);
        }
        Pattern glob = choice instanceof String text ? glob(text, fs.isWindows()) : null;
        List<Path> entries = new ArrayList<>();
        for (String name : names) {
            Path entry = new SimPath(fs, fs.join(directory, name));
            if (glob != null ? glob.matcher(name).matches()
                    : !(choice instanceof DirectoryStream.Filter<?> filter) || ((DirectoryStream.Filter<Path>) filter).accept(entry)) {
                entries.add(entry);
            }
        }
        return new SimDirectoryStream(entries);
    }

    /**
     * A glob as {@code newDirectoryStream} takes it, as a pattern for one file name:
     * {@code *}, {@code ?}, {@code [a-z]}, {@code {a,b}} and {@code \} to escape. Names on a
     * Windows disk match without regard to case.
     */
    static Pattern glob(String glob, boolean ignoreCase) {
        StringBuilder regex = new StringBuilder();
        int braces = 0;
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                case '{' -> {
                    regex.append("(?:");
                    braces++;
                }
                case '}' -> {
                    regex.append(braces > 0 ? ")" : "\\}");
                    braces = Math.max(0, braces - 1);
                }
                case ',' -> regex.append(braces > 0 ? "|" : ",");
                case '[' -> {
                    int end = glob.indexOf(']', i + 1);
                    if (end < 0) {
                        regex.append("\\[");
                    } else {
                        String body = glob.substring(i + 1, end);
                        regex.append('[').append(body.startsWith("!") ? "^" + Pattern.quote(body.substring(1)).replace("-", "\\E-\\Q")
                                : Pattern.quote(body).replace("-", "\\E-\\Q")).append(']');
                        i = end;
                    }
                }
                case '\\' -> regex.append(Pattern.quote(String.valueOf(i + 1 < glob.length() ? glob.charAt(++i) : c)));
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        while (braces-- > 0) {
            regex.append(')');
        }
        return Pattern.compile(regex.toString(), ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
    }

    /**
     * {@code Files.walk} and {@code Files.find}: the start and everything under it down to
     * {@code maxDepth} levels, parents before children; with a matcher, only what it accepts.
     */
    private static void collect(VirtualFileSystem fs, String user, String path, int maxDepth,
            BiPredicate<Path, Object> matcher, List<Path> found, boolean start) throws NoSuchFileException {
        if (maxDepth < 0) {
            throw VirtualMachine.current().raise(new IllegalArgumentException("'maxDepth' is negative"));
        }
        SimFileAttributes attributes = start ? attributes(fs, user, path) : found(fs, user, path);
        Path entry = new SimPath(fs, path);
        if (matcher == null || matcher.test(entry, attributes)) {
            found.add(entry);
        }
        List<String> children = attributes.isDirectory() && maxDepth > 0 ? fs.list(path) : null;
        if (children != null) {
            for (String child : children) {
                collect(fs, user, fs.join(path, child), maxDepth - 1, matcher, found, false);
            }
        }
    }

    /**
     * {@code Files.walkFileTree}, calling the visitor as the JDK's walker does: a folder
     * deeper than {@code maxDepth} is visited as a file; a folder the visitor skips gets no
     * {@code postVisitDirectory}; {@code SKIP_SIBLINGS} ends the folder being listed.
     *
     * @return what the visitor last answered, so that the caller can stop on {@code TERMINATE}
     */
    private static FileVisitResult visit(VirtualFileSystem fs, String user, String path, int depthLeft,
            FileVisitor<Path> visitor, boolean start) throws IOException {
        Path entry = new SimPath(fs, path);
        SimFileAttributes attributes;
        try {
            attributes = start ? attributes(fs, user, path) : found(fs, user, path);
        } catch (NoSuchFileException missing) {
            return answered(visitor.visitFileFailed(entry, missing));
        }
        if (!attributes.isDirectory() || depthLeft <= 0) {
            return answered(visitor.visitFile(entry, attributes));
        }
        FileVisitResult result = answered(visitor.preVisitDirectory(entry, attributes));
        if (result != FileVisitResult.CONTINUE) {
            return result;
        }
        // Listed only now: a folder the visitor skips is never opened, and so not reported as listed.
        List<String> children = fs.list(path);
        for (String child : children == null ? List.<String>of() : children) {
            result = visit(fs, user, fs.join(path, child), depthLeft - 1, visitor, false);
            if (result == FileVisitResult.TERMINATE) {
                return result;
            }
            if (result == FileVisitResult.SKIP_SIBLINGS) {
                break;
            }
        }
        result = answered(visitor.postVisitDirectory(entry, null));
        // Skipping applies to the folder it was said in; only TERMINATE travels upwards.
        return result == FileVisitResult.TERMINATE ? result : FileVisitResult.CONTINUE;
    }

    /** A visitor must answer; null is the sample's error, and a JVM throws for it. */
    private static FileVisitResult answered(FileVisitResult result) {
        if (result == null) {
            throw VirtualMachine.current().raise(new NullPointerException());
        }
        return result;
    }
}
