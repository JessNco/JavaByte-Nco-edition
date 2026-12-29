package dev.javabyte.stubs;

import dev.javabyte.env.SimFile;
import dev.javabyte.env.SimFileInputStream;
import dev.javabyte.env.SimFileOutputStream;
import dev.javabyte.env.SimLoaderSupport;
import dev.javabyte.env.SimPath;
import dev.javabyte.env.SimRandomAccessFile;
import dev.javabyte.env.VirtualFileSystem;
import dev.javabyte.host.CallContext;
import dev.javabyte.host.StubRegistry;
import dev.javabyte.vm.VirtualMachine;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

/**
 * File access. Every constructor or static method that would open, create, list or delete
 * something on disk is redirected to the {@link VirtualFileSystem}.
 *
 * <p>The approach is to intercept the points where a path becomes a handle (constructors and
 * {@code Files} statics) and return simulated objects from the {@code env} package. From then
 * on ordinary virtual dispatch keeps the guest inside the simulation, so the instance methods
 * need no stubs of their own.
 */
final class FileStubs {

    private FileStubs() {}

    /** Installs this class's stubs on the machine; called once per run from {@code BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        StubRegistry stubs = vm.stubs;
        VirtualFileSystem fs = vm.env.files;

        stubs.on("java/io/File", "<init>", ctx -> new SimFile(fs, filePath(fs, ctx.args)));
        stubs.on("java/io/File", "createTempFile", ctx -> {
            String directory = ctx.argCount() > 2 && ctx.arg(2) != null
                    ? ctx.arg(2).toString() : vm.env.properties.getProperty("java.io.tmpdir");
            String suffix = ctx.arg(1) == null ? ".tmp" : ctx.stringArg(1);
            String path = fs.join(directory, ctx.stringArg(0) + Long.toString(vm.env.clock.nanoTime(), 36) + suffix);
            fs.createFile(path);
            return new SimFile(fs, path);
        });
        stubs.on("java/io/File", "listRoots", ctx -> new File[] {new SimFile(fs, fs.isWindows() ? "C:\\" : "/")});
        stubs.staticField("java/io/File", "separator", () -> String.valueOf(fs.separator()));
        stubs.staticField("java/io/File", "separatorChar", () -> (int) fs.separator());
        stubs.staticField("java/io/File", "pathSeparator", () -> fs.isWindows() ? ";" : ":");
        stubs.staticField("java/io/File", "pathSeparatorChar", () -> (int) (fs.isWindows() ? ';' : ':'));

        stubs.on("java/io/FileInputStream", "<init>", ctx -> openInput(fs, path(ctx.arg(0))));
        stubs.on("java/io/FileOutputStream", "<init>", ctx ->
                openOutput(fs, path(ctx.arg(0)), ctx.argCount() > 1 && ctx.boolArg(1)));
        stubs.on("java/io/FileReader", "<init>", ctx ->
                new InputStreamReader(openInput(fs, path(ctx.arg(0))), charsetArg(ctx, 1, vm.env.defaultCharset())));
        stubs.on("java/io/FileWriter", "<init>", ctx -> {
            boolean append = false;
            for (Object arg : ctx.args) {
                append |= arg instanceof Integer flag && flag != 0;
            }
            return new OutputStreamWriter(openOutput(fs, path(ctx.arg(0)), append), charsetArg(ctx, 1, vm.env.defaultCharset()));
        });
        stubs.on("java/io/RandomAccessFile", "<init>", ctx -> {
            String path = path(ctx.arg(0));
            boolean writable = ctx.stringArg(1).contains("w");
            byte[] existing = fs.isFile(path) ? fs.read(path) : null;
            if (existing == null && !writable) {
                throw notFound(fs, path);
            }
            if (writable && (fs.isDirectory(path) || fs.isReadOnly(path))) {
                throw denied(fs, path);
            }
            return new SimRandomAccessFile(fs, path, existing == null ? new byte[0] : existing.clone(), writable);
        });

        // Only the overloads whose first argument names a file are redirected.
        stubs.on("java/io/PrintStream", "<init>", ctx -> isPathArg(ctx.arg(0))
                ? new PrintStream(openOutput(fs, path(ctx.arg(0)), false), false, charsetArg(ctx, 1, vm.env.defaultCharset())) : ctx.proceed());
        stubs.on("java/io/PrintWriter", "<init>", ctx -> isPathArg(ctx.arg(0))
                ? new PrintWriter(new OutputStreamWriter(openOutput(fs, path(ctx.arg(0)), false), charsetArg(ctx, 1, vm.env.defaultCharset())))
                : ctx.proceed());
        stubs.on("java/util/Formatter", "<init>", ctx -> ctx.argCount() > 0 && isPathArg(ctx.arg(0))
                ? new java.util.Formatter(new PrintStream(openOutput(fs, path(ctx.arg(0)), false), false, charsetArg(ctx, 1, vm.env.defaultCharset())))
                : ctx.proceed());
        stubs.on("java/util/Scanner", "<init>", ctx -> ctx.arg(0) instanceof File || ctx.arg(0) instanceof Path
                ? new Scanner(openInput(fs, path(ctx.arg(0))), charsetArg(ctx, 1, vm.env.defaultCharset())) : ctx.proceed());

        // Archive classes need a real file. A private temporary copy of the virtual file's bytes
        // is used; it holds only data the emulator already has in memory.
        // The copy's path is the analysis machine's, so the guest is told the path it asked for.
        java.util.Map<java.util.zip.ZipFile, String> archiveNames = ARCHIVE_NAMES;
        stubs.on("java/util/zip/ZipFile", "<init>", ctx -> openArchive(fs, path(ctx.arg(0)), java.util.zip.ZipFile::new, archiveNames));
        stubs.on("java/util/jar/JarFile", "<init>", ctx -> openArchive(fs, path(ctx.arg(0)), java.util.jar.JarFile::new, archiveNames));
        stubs.on("java/util/zip/ZipFile", "getName", ctx -> {
            String name = ctx.receiver instanceof java.util.zip.ZipFile archive ? archiveNames.get(archive) : null;
            return name != null ? name : "archive.zip";
        });

        stubs.on("java/nio/file/Paths", "get", ctx -> newPath(fs, ctx.args));
        stubs.on("java/nio/file/Path", "of", ctx -> newPath(fs, ctx.args));
        stubs.onClass("java/nio/file/Files", ctx -> files(vm, fs, ctx));
        FileTreeStubs.install(vm);
    }

    // ------------------------------------------------------------------ helpers

    private static boolean isPathArg(Object arg) {
        return arg instanceof String || arg instanceof File;
    }

    /** Text of a path argument, whether given as a String, File or Path. */
    private static String path(Object arg) {
        if (arg == null) {
            // new File((String) null) is a guest programming error, reported to the guest.
            throw VirtualMachine.current().raise(new NullPointerException());
        }
        return arg instanceof File file ? file.getPath() : arg.toString();
    }

    /**
     * Turns the path of a {@code file:} URL or URI into a path on the virtual disk. Every stub
     * that accepts a file URL uses this, so they all agree on what a URL names.
     *
     * <p>Escapes such as {@code %20} and {@code %3A} are decoded the way {@code URI} decodes
     * them: a {@code +} stays a plus sign (only form encoding turns it into a space), and an
     * incomplete escape is kept as written. On Windows, the slash before a drive letter is then
     * dropped, so {@code /C:/x} and {@code /C%3A/x} both become {@code C:/x}.
     *
     * @param rawPath the path as it appears in the URL, escapes and all
     * @param windows true when the guest's disk uses Windows paths
     */
    static String pathFromFileUrl(String rawPath, boolean windows) {
        String path = decodePercent(rawPath);
        return windows && path.matches("/[A-Za-z]:.*") ? path.substring(1) : path;
    }

    /** Decodes {@code %XX} escapes as UTF-8, leaving everything else, including {@code +}, as it is. */
    private static String decodePercent(String text) {
        if (text.indexOf('%') < 0) {
            return text;
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int high = c == '%' && i + 2 < text.length() ? Character.digit(text.charAt(i + 1), 16) : -1;
            int low = high >= 0 ? Character.digit(text.charAt(i + 2), 16) : -1;
            if (low >= 0) {
                bytes.write(high << 4 | low);
                i += 2;
            } else {
                byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                if (Character.isHighSurrogate(c) && i + 1 < text.length()) {
                    encoded = text.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                    i++;
                }
                bytes.write(encoded, 0, encoded.length);
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    /** Resolves the {@code File} constructor overloads to one path. */
    private static String filePath(VirtualFileSystem fs, Object[] args) {
        if (args.length == 1) {
            if (args[0] instanceof URI uri) {
                return pathFromFileUrl(uri.getRawPath(), fs.isWindows());
            }
            return path(args[0]);
        }
        return args[0] == null ? path(args[1]) : fs.join(path(args[0]), path(args[1]));
    }

    private static Path newPath(VirtualFileSystem fs, Object[] args) {
        if (args[0] instanceof URI uri) {
            return new SimPath(fs, filePath(fs, new Object[] {uri}));
        }
        String path = (String) args[0];
        if (args.length > 1 && args[1] instanceof Object[] more) {
            for (Object part : more) {
                path = fs.join(path, String.valueOf(part));
            }
        }
        return new SimPath(fs, path);
    }

    /** The charset argument at that position; UTF-8 without one, which is what {@code java.nio.file.Files} uses. */
    private static Charset charsetArg(CallContext ctx, int index) {
        return charsetArg(ctx, index, StandardCharsets.UTF_8);
    }

    /**
     * The charset argument at that position, or else the given one. The {@code java.io}
     * classes that open a file by name use the JVM's default charset when given none, and for
     * the guest that is {@code GuestEnvironment.defaultCharset()}.
     */
    private static Charset charsetArg(CallContext ctx, int index, Charset otherwise) {
        if (ctx.argCount() > index) {
            if (ctx.arg(index) instanceof Charset charset) {
                return charset;
            }
            if (ctx.arg(index) instanceof String name) {
                return Charset.forName(name);
            }
        }
        return otherwise;
    }

    private static FileNotFoundException notFound(VirtualFileSystem fs, String path) {
        return new FileNotFoundException(path + (fs.isWindows()
                ? " (The system cannot find the file specified)" : " (No such file or directory)"));
    }

    private static SimFileInputStream openInput(VirtualFileSystem fs, String path) throws FileNotFoundException {
        byte[] data = fs.read(path);
        if (data == null) {
            throw notFound(fs, path);
        }
        return new SimFileInputStream(data);
    }

    /** What {@code java.io} says when a file may not be opened for writing: it is a folder, or write-protected. */
    private static FileNotFoundException denied(VirtualFileSystem fs, String path) {
        return new FileNotFoundException(path + (fs.isWindows() ? " (Access is denied)"
                : fs.isDirectory(path) ? " (Is a directory)" : " (Permission denied)"));
    }

    private static SimFileOutputStream openOutput(VirtualFileSystem fs, String path, boolean append) throws FileNotFoundException {
        if (fs.isDirectory(path) || fs.isReadOnly(path)) {
            throw denied(fs, path);
        }
        return new SimFileOutputStream(fs, path, append);
    }

    /**
     * Opens a file for writing as {@code Files.newOutputStream}, {@code Files.write} and
     * {@code Files.newBufferedWriter} do, by the open options given: none means create or
     * empty the file. With options, a file that is missing is created only for {@code CREATE}
     * or {@code CREATE_NEW}, one that exists is refused for {@code CREATE_NEW} (how a sample
     * tells a first run from a later one) and is emptied only for {@code TRUNCATE_EXISTING};
     * otherwise the new bytes overwrite the old from the start, or follow them for {@code APPEND}.
     */
    private static OutputStream openByOptions(VirtualFileSystem fs, CallContext ctx, String path) throws IOException {
        List<Object> options = new ArrayList<>();
        for (Object arg : ctx.args) {
            if (arg instanceof java.nio.file.OpenOption[] several) {
                options.addAll(java.util.Arrays.asList(several));
            }
        }
        if (options.contains(StandardOpenOption.READ)) {
            throw ctx.raise(new IllegalArgumentException("READ not allowed"));
        }
        boolean append = options.contains(StandardOpenOption.APPEND);
        boolean truncate = options.isEmpty() || options.contains(StandardOpenOption.TRUNCATE_EXISTING);
        if (append && truncate) {
            throw ctx.raise(new IllegalArgumentException("APPEND + TRUNCATE_EXISTING not allowed"));
        }
        if (fs.isDirectory(path)) {
            throw new java.nio.file.FileSystemException(path, null, fs.isWindows() ? "Access is denied" : "Is a directory");
        }
        boolean exists = fs.isFile(path);
        if (exists && options.contains(StandardOpenOption.CREATE_NEW)) {
            fs.exists(path); // the marker the sample looked for is reported as a check
            throw new FileAlreadyExistsException(path);
        }
        if (!exists && !options.isEmpty() && !options.contains(StandardOpenOption.CREATE)
                && !options.contains(StandardOpenOption.CREATE_NEW)) {
            fs.read(path); // reported as a file the sample looked for
            throw new NoSuchFileException(path);
        }
        if (fs.isReadOnly(path)) {
            throw new java.nio.file.AccessDeniedException(path);
        }
        if (!exists || append || truncate) {
            return new SimFileOutputStream(fs, path, append);
        }
        return java.nio.channels.Channels.newOutputStream(
                dev.javabyte.env.SimFileChannel.open(fs, path, false, true, false, false));
    }

    /**
     * {@code Files.setAttribute} by the attribute's name, {@code [view:]name}; the other
     * {@code Files} setters come here too. The value is stored and reported by the view.
     */
    @SuppressWarnings("unchecked")
    private static void setAttribute(VirtualMachine vm, VirtualFileSystem fs, CallContext ctx, String path, String attribute,
            Object value) throws IOException {
        int colon = attribute.indexOf(':');
        String viewName = colon < 0 ? "basic" : attribute.substring(0, colon);
        String name = attribute.substring(colon + 1);
        try {
            if (!List.of("basic", "dos", "posix", "owner").contains(viewName) || viewName.equals("posix") && fs.isWindows()) {
                throw new UnsupportedOperationException("View '" + viewName + "' not available");
            }
            dev.javabyte.env.SimFileAttributeView view =
                    new dev.javabyte.env.SimFileAttributeView(fs, path, vm.env.machine.userName, viewName);
            boolean dos = viewName.equals("dos");
            boolean posix = viewName.equals("posix");
            switch (name) {
                case "lastModifiedTime" -> view.setTimes((java.nio.file.attribute.FileTime) value, null, null);
                case "lastAccessTime" -> view.setTimes(null, (java.nio.file.attribute.FileTime) value, null);
                case "creationTime" -> view.setTimes(null, null, (java.nio.file.attribute.FileTime) value);
                case "readonly" -> view.setReadOnly((Boolean) requireView(dos, name, value));
                case "hidden" -> view.setHidden((Boolean) requireView(dos, name, value));
                case "system" -> view.setSystem((Boolean) requireView(dos, name, value));
                case "archive" -> view.setArchive((Boolean) requireView(dos, name, value));
                case "permissions" -> view.setPermissions(
                        (java.util.Set<java.nio.file.attribute.PosixFilePermission>) requireView(posix, name, value));
                case "group" -> view.setGroup((java.nio.file.attribute.GroupPrincipal) requireView(posix, name, value));
                case "owner" -> view.setOwner((java.nio.file.attribute.UserPrincipal)
                        requireView(posix || viewName.equals("owner"), name, value));
                default -> throw new IllegalArgumentException("'" + name + "' not recognized");
            }
        } catch (UnsupportedOperationException | IllegalArgumentException | ClassCastException | NullPointerException expected) {
            // What a real file system answers for a view or attribute it does not have or a
            // value of the wrong kind: the sample's to catch.
            throw ctx.raise(expected);
        }
    }

    private static Object requireView(boolean viewHasIt, String name, Object value) {
        if (!viewHasIt) {
            throw new IllegalArgumentException("'" + name + "' not recognized");
        }
        return java.util.Objects.requireNonNull(value);
    }

    /**
     * The path the guest knows each open archive by. An archive object belongs to one run, and
     * an entry goes when its archive does, so one table serves every run.
     */
    private static final java.util.Map<java.util.zip.ZipFile, String> ARCHIVE_NAMES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * The archive behind a {@code jar:} URL, for {@code JarURLConnection.getJarFile}: the file
     * the URL names on the virtual disk or, when no file is there any more but the archive is
     * one of the places the sample's classes and resources came from, an archive of that
     * place's files. Opened as {@code new JarFile(path)} is, through a private temporary copy.
     *
     * @param archiveUrl the URL of the archive itself, the part of a {@code jar:} URL before {@code !/}
     */
    static java.util.jar.JarFile jarBehind(VirtualMachine vm, String archiveUrl) throws IOException {
        VirtualFileSystem fs = vm.env.files;
        String path = null;
        byte[] data = null;
        if (archiveUrl.startsWith("file:")) {
            path = pathFromFileUrl(new java.net.URL(archiveUrl).getPath(), fs.isWindows());
            data = fs.isFile(path) ? fs.read(path) : null;
        }
        dev.javabyte.model.ClassRepository.Source place = data == null ? SimLoaderSupport.archiveAt(vm, archiveUrl) : null;
        if (place != null) {
            data = SimLoaderSupport.archiveOf(vm, place);
        }
        if (data == null) {
            throw path != null ? notFound(fs, path) : new FileNotFoundException(archiveUrl);
        }
        // A fetched archive has no path of its own; a JVM keeps it in a temporary file named for it.
        String name = path != null ? path : archiveUrl.substring(archiveUrl.lastIndexOf('/') + 1);
        File copy = materialise(data);
        try {
            java.util.jar.JarFile archive = new java.util.jar.JarFile(copy);
            ARCHIVE_NAMES.put(archive, name);
            return archive;
        } finally {
            discard(copy);
        }
    }

    private static File materialise(VirtualFileSystem fs, String path) throws IOException {
        byte[] data = fs.read(path);
        if (data == null) {
            throw notFound(fs, path);
        }
        return materialise(data);
    }

    private static File materialise(byte[] data) throws IOException {
        File copy = File.createTempFile("javabyte-archive", ".zip");
        copy.deleteOnExit();
        java.nio.file.Files.write(copy.toPath(), data);
        return copy;
    }

    /** How {@code ZipFile} and {@code JarFile} are opened from a real file. */
    @FunctionalInterface
    private interface ArchiveOpener<T extends java.util.zip.ZipFile> {
        T open(File file) throws IOException;
    }

    /**
     * Opens the archive at a virtual path through a temporary real copy, removes the copy, and
     * remembers the path the guest asked for, which is what {@code getName()} answers.
     */
    private static <T extends java.util.zip.ZipFile> T openArchive(VirtualFileSystem fs, String guestPath,
            ArchiveOpener<T> opener, java.util.Map<java.util.zip.ZipFile, String> names) throws IOException {
        File copy = materialise(fs, guestPath);
        try {
            T archive = opener.open(copy);
            names.put(archive, guestPath);
            return archive;
        } finally {
            discard(copy);
        }
    }

    /**
     * Removes a materialised archive as soon as it has been opened. Where the system allows an
     * open file to be deleted (everywhere but Windows) the sample's bytes then no longer sit
     * in the temporary folder under any name; on Windows the delete fails and the file goes
     * when the tool exits.
     */
    private static void discard(File copy) {
        try {
            java.nio.file.Files.deleteIfExists(copy.toPath());
        } catch (IOException | RuntimeException stillOpen) {
            // deleteOnExit() is already registered.
        }
    }

    // ------------------------------------------------------------------ java.nio.file.Files

    private static boolean hasOption(CallContext ctx, Object option) {
        for (Object arg : ctx.args) {
            if (arg instanceof Object[] options && List.of(options).contains(option)) {
                return true;
            }
        }
        return false;
    }

    private static Object files(VirtualMachine vm, VirtualFileSystem fs, CallContext ctx) throws IOException {
        String first = ctx.argCount() > 0 && ctx.arg(0) instanceof Path p ? p.toString() : null;
        boolean pathFree = ctx.name.startsWith("createTemp") || ctx.name.equals("copy");
        if (first == null && !pathFree) {
            // Every other Files method takes a path first; null (or a path object the emulator
            // could not provide) fails the way the real method would.
            throw ctx.raise(new NullPointerException("path"));
        }
        if (FileTreeStubs.handles(ctx.name)) {
            return FileTreeStubs.files(vm, fs, ctx, first);
        }
        switch (ctx.name) {
            case "exists", "isReadable", "isExecutable":
                return fs.exists(first) ? 1 : 0;
            case "notExists":
                return fs.exists(first) ? 0 : 1;
            case "isDirectory":
                return fs.isDirectory(first) ? 1 : 0;
            case "isRegularFile":
                return fs.isFile(first) ? 1 : 0;
            case "isWritable":
                return fs.isReadOnly(first) ? 0 : 1;
            case "isHidden":
                return fs.isHidden(first) ? 1 : 0;
            case "isSymbolicLink":
                return 0;
            case "isSameFile":
                return fs.absolute(first).equalsIgnoreCase(fs.absolute(ctx.arg(1).toString())) ? 1 : 0;
            case "size":
                return (long) required(fs, first).length;
            case "readAllBytes":
                return required(fs, first).clone();
            case "readString":
                return new String(required(fs, first), charsetArg(ctx, 1));
            case "readAllLines":
                return new ArrayList<>(new String(required(fs, first), charsetArg(ctx, 1)).lines().toList());
            case "lines":
                return new String(required(fs, first), charsetArg(ctx, 1)).lines();
            case "newInputStream":
                return new SimFileInputStream(required(fs, first));
            case "newOutputStream":
                return openByOptions(fs, ctx, first);
            case "newBufferedReader":
                return new BufferedReader(new InputStreamReader(new SimFileInputStream(required(fs, first)), charsetArg(ctx, 1)));
            case "newBufferedWriter":
                return new BufferedWriter(new OutputStreamWriter(openByOptions(fs, ctx, first), charsetArg(ctx, 1)));
            case "write", "writeString": {
                byte[] data;
                if (ctx.arg(1) instanceof byte[] bytes) {
                    data = bytes;
                } else if (ctx.arg(1) instanceof CharSequence text) {
                    data = text.toString().getBytes(charsetArg(ctx, 2));
                } else {
                    StringBuilder lines = new StringBuilder();
                    for (Object line : (Iterable<?>) ctx.arg(1)) {
                        lines.append(line).append(vm.env.lineSeparator());
                    }
                    data = lines.toString().getBytes(charsetArg(ctx, 2));
                }
                try (OutputStream out = openByOptions(fs, ctx, first)) {
                    out.write(data);
                }
                return ctx.arg(0);
            }
            case "copy":
                return copy(fs, ctx, first);
            case "move": {
                String target = ctx.arg(1).toString();
                if (!fs.isDirectory(first)) {
                    required(fs, first);
                }
                replaceable(fs, ctx, target);
                // A folder takes its contents along, as on a real disk.
                fs.rename(first, target);
                return ctx.arg(1);
            }
            case "delete", "deleteIfExists": {
                if (fs.delete(first)) {
                    return ctx.name.equals("delete") ? null : 1;
                }
                if (fs.isDirectory(first)) {
                    // Refused because it has contents; cleanup code relies on this.
                    throw new java.nio.file.DirectoryNotEmptyException(first);
                }
                if (ctx.name.equals("delete")) {
                    throw new NoSuchFileException(first);
                }
                return 0;
            }
            case "createFile":
                if (!fs.createFile(first)) {
                    throw new FileAlreadyExistsException(first);
                }
                return ctx.arg(0);
            case "createDirectory": {
                // Fails on a folder that is already there: samples use it as a "first run" test.
                if (fs.exists(first)) {
                    throw new FileAlreadyExistsException(first);
                }
                String parent = fs.parent(fs.absolute(first));
                if (parent != null && !fs.isDirectory(parent)) {
                    throw new NoSuchFileException(first);
                }
                fs.mkdirs(first);
                return ctx.arg(0);
            }
            case "createDirectories":
                if (fs.isFile(first)) {
                    throw new FileAlreadyExistsException(first);
                }
                fs.mkdirs(first);
                return ctx.arg(0);
            case "createTempFile", "createTempDirectory": {
                // Overloads: ([dir,] prefix[, suffix], attrs...). A leading Path is the directory.
                int offset = first == null ? 0 : 1;
                String directory = first != null ? first : vm.env.properties.getProperty("java.io.tmpdir");
                String prefix = ctx.arg(offset) == null ? "" : ctx.stringArg(offset);
                boolean isFile = ctx.name.equals("createTempFile");
                String suffix = isFile && ctx.arg(offset + 1) instanceof String s ? s : isFile ? ".tmp" : "";
                String path = fs.join(directory, prefix + Long.toString(vm.env.clock.nanoTime(), 36) + suffix);
                if (isFile) {
                    fs.createFile(path);
                } else {
                    fs.mkdirs(path);
                }
                return new SimPath(fs, path);
            }
            case "list": {
                List<String> names = fs.list(first);
                if (names == null) {
                    throw new NoSuchFileException(first);
                }
                return names.stream().<Path>map(name -> new SimPath(fs, fs.join(first, name)));
            }
            case "probeContentType":
                return null;
            case "setAttribute":
                setAttribute(vm, fs, ctx, first, ctx.stringArg(1), ctx.arg(2));
                return ctx.arg(0);
            case "setLastModifiedTime":
                setAttribute(vm, fs, ctx, first, "lastModifiedTime", ctx.arg(1));
                return ctx.arg(0);
            case "setPosixFilePermissions":
                setAttribute(vm, fs, ctx, first, "posix:permissions", ctx.arg(1));
                return ctx.arg(0);
            case "setOwner":
                setAttribute(vm, fs, ctx, first, "owner:owner", ctx.arg(1));
                return ctx.arg(0);
            default:
                return vm.router.gap("java.nio.file.Files." + ctx.name + ctx.desc, ctx.desc);
        }
    }

    private static byte[] required(VirtualFileSystem fs, String path) throws NoSuchFileException {
        byte[] data = fs.read(path);
        if (data == null) {
            throw new NoSuchFileException(path);
        }
        return data;
    }

    /** {@code Files.copy} in its three shapes: path to path, stream to path, path to stream. */
    private static Object copy(VirtualFileSystem fs, CallContext ctx, String first) throws IOException {
        if (ctx.arg(0) instanceof InputStream in) {
            String target = ctx.arg(1).toString();
            replaceable(fs, ctx, target);
            byte[] data = in.readAllBytes();
            fs.write(target, data);
            return (long) data.length;
        }
        if (fs.isDirectory(first) && !(ctx.arg(1) instanceof OutputStream)) {
            // Copying a folder makes an empty folder: its contents are not copied.
            String target = ctx.arg(1).toString();
            replaceable(fs, ctx, target);
            fs.delete(target);
            fs.mkdirs(target);
            return ctx.arg(1);
        }
        byte[] data = required(fs, first);
        if (ctx.arg(1) instanceof OutputStream out) {
            out.write(data);
            return (long) data.length;
        }
        String target = ctx.arg(1).toString();
        replaceable(fs, ctx, target);
        if (fs.isDirectory(target)) {
            fs.delete(target);
        }
        fs.write(target, data.clone());
        return ctx.arg(1);
    }

    /**
     * Refuses a copy or move onto something that is there, as a real disk does: always
     * without {@code REPLACE_EXISTING}, and with it when the target is a folder with contents.
     */
    private static void replaceable(VirtualFileSystem fs, CallContext ctx, String target) throws IOException {
        if (!fs.exists(target)) {
            return;
        }
        if (!hasOption(ctx, StandardCopyOption.REPLACE_EXISTING)) {
            throw new FileAlreadyExistsException(target);
        }
        if (fs.isDirectory(target) && fs.hasChildren(target)) {
            throw new java.nio.file.DirectoryNotEmptyException(target);
        }
    }
}
