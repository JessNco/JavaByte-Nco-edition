package dev.javabyte.env;

import dev.javabyte.model.ClassRepository;
import dev.javabyte.shell.ShellInstance;
import dev.javabyte.vm.VirtualMachine;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.function.Predicate;

/**
 * What the simulated class loaders share: the answers they give JDK code that calls them
 * directly, and the text they show.
 *
 * <p>Guest calls on a loader are answered by the class-loader stubs. JDK code is another
 * matter: an allow-listed method that is handed a loader calls the loader's own methods, from
 * inside host code where no stub sees the call. Whatever such code asks, the answer must come
 * from the guest's virtual world, never from the analysis JVM's class path or disk. Resources
 * are therefore read from the sample's own archive, and the URLs handed out cannot be opened:
 * they are built on {@link SimURLStreamHandler}, which refuses every connection.
 *
 * <p>These methods may run on a thread that is not an emulator thread (a JDK worker, say), so
 * they only read the class repository and never write to the event log, which only emulator
 * threads may touch. A refused attempt to open a URL is reported only when it happens on the
 * emulator thread of the same run.
 */
public final class SimLoaderSupport {

    private SimLoaderSupport() {}

    /** A resource name as a loader takes it: never with a leading slash. */
    private static String strip(String name) {
        return name != null && name.startsWith("/") ? name.substring(1) : name;
    }

    /**
     * The URL of a resource: the first place that has it, the sample before the class path, as
     * a real loader's {@code getResource} answers. Null if there is none. The URL has the form
     * a real loader would give ({@code jar:file:...!/name}), but opening it is refused; see
     * {@link #resourceUrls}.
     *
     * @param vm the run the loader belongs to; null answers nothing
     */
    public static URL resource(VirtualMachine vm, String name) {
        List<URL> all = resourceUrls(vm, strip(name));
        return all.isEmpty() ? null : all.get(0);
    }

    /** Every URL for a resource, as an enumeration; see {@link #resourceUrls}. */
    public static Enumeration<URL> resources(VirtualMachine vm, String name) {
        return Collections.enumeration(resourceUrls(vm, strip(name)));
    }

    /**
     * Every URL for a resource, one for each place that has a file at that path: the sample's
     * first, then the class path's in order, then archives a loader fetched, as a real
     * loader's {@code getResources} lists them. Each jar brings its own service files and
     * manifest under the same path, and libraries that enumerate them must see them all.
     *
     * <p>Every URL is built on a handler that refuses to open it, so JDK code that is handed
     * one (a {@code HashMap} hashing it, a parser asked to read it) can neither resolve its host
     * nor read whatever is really at that path. The sample's own reads go through the stubs,
     * which answer from {@link #resourceAt}.
     *
     * @param path the resource's path without a leading slash; null answers nothing
     */
    public static List<URL> resourceUrls(VirtualMachine vm, String path) {
        return resourceUrls(vm, path, anywhere -> true);
    }

    /**
     * Every URL for a resource among some of the places, as {@link #resourceUrls(VirtualMachine,
     * String)}: what one loader finds by itself, which is only what its own search path holds.
     *
     * <p>A directory is a resource too, where the place really has it: a jar that holds an
     * entry for the directory, a directory of classes that holds the directory. Its URL is
     * written as the name was asked for, with or without the closing slash, as a real loader
     * writes it.
     *
     * @param places which places to look in
     */
    public static List<URL> resourceUrls(VirtualMachine vm, String path, Predicate<ClassRepository.Source> places) {
        if (vm == null || path == null) {
            return List.of();
        }
        List<ClassRepository.Source> directories = vm.classes.directoryPlaces(path);
        List<ClassRepository.ResourceCopy> files = path.endsWith("/") ? List.of() : vm.classes.resourceCopies(path);
        List<URL> urls = new ArrayList<>();
        if (directories.isEmpty()) {
            for (ClassRepository.ResourceCopy copy : files) {
                if (places.test(copy.source())) {
                    addUrl(vm, copy.source(), path, urls);
                }
            }
            return urls;
        }
        // Rare: the path is a directory somewhere. Places are gone through in class-path
        // order, so that a file in one and a directory in another come out in that order.
        for (ClassRepository.Source source : vm.classes.sources()) {
            if (places.test(source) && (directories.contains(source) || files.stream().anyMatch(copy -> copy.source().equals(source)))) {
                addUrl(vm, source, path, urls);
            }
        }
        return urls;
    }

    private static void addUrl(VirtualMachine vm, ClassRepository.Source source, String path, List<URL> urls) {
        try {
            boolean directory = vm.classes.isDirectory(source);
            String text = directory ? locationUrl(vm, source) + '/' + path : "jar:" + locationUrl(vm, source) + "!/" + path;
            urls.add(new URL(null, text, new SimURLStreamHandler(directory ? "file" : "jar", refused -> {
                if (VirtualMachine.current() == vm) {
                    vm.events.addOnce("url-open:" + refused.toExternalForm(), "policy", "blocked",
                            "kind", "url-open-by-jdk", "member", refused.toExternalForm());
                }
            })));
        } catch (MalformedURLException e) {
            // A place whose URL cannot be written down names nothing the sample could open.
        }
    }

    /**
     * The URL of a place resources come from, as the sample sees it: the sample's own path on
     * the virtual disk; a class-path archive or directory as a file or directory beside the
     * sample (where it really is on the analysis machine is never shown); or the URL a loader
     * fetched an archive from.
     */
    public static String locationUrl(VirtualMachine vm, ClassRepository.Source source) throws MalformedURLException {
        switch (source.kind()) {
            case SAMPLE: {
                String text = fileUrl(vm, vm.env.samplePath()).toExternalForm();
                // A directory of classes: without the closing slash, as below.
                return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
            }
            case URL:
                return source.name();
            default: {
                String beside = vm.env.files.parent(vm.env.files.absolute(vm.env.samplePath()));
                String text = fileUrl(vm, vm.env.files.join(beside, source.name())).toExternalForm();
                // A directory's URL is written without the closing slash, so that a path can follow.
                return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
            }
        }
    }

    /**
     * The bytes behind a resource URL, for the stubs that open one.
     *
     * <ul>
     *   <li>A {@code jar:} URL naming a known place (the sample, a class-path archive, an archive
     *       a loader fetched): that place's file at the entry, or null if it has none there.
     *   <li>A {@code jar:} URL naming an archive on the web that was not fetched: null.
     *   <li>A {@code jar:} URL naming any other archive that is not known: the first copy of the entry,
     *       as for every {@code jar:} URL before places were told apart. Samples write their
     *       own archive's URL in more than one spelling.
     * </ul>
     *
     * <p>An entry that is a directory in the archive reads as nothing, as a jar's directory
     * entry does. A {@code file:} URL into a class-path directory is not answered here: those
     * files are on the virtual disk, where every way of reading a file finds them.
     *
     * @param url a {@code jar:} URL
     * @return null if there is nothing to read at the URL
     */
    public static byte[] resourceAt(VirtualMachine vm, URL url) {
        String spec = url.getPath();
        int bang = spec.indexOf("!/");
        if (bang < 0) {
            return null;
        }
        String archive = spec.substring(0, bang);
        String entry = spec.substring(bang + 2);
        ClassRepository.Source source = archiveAt(vm, archive);
        if (source != null) {
            byte[] file = entry.endsWith("/") ? null : copyFrom(vm, source, entry);
            return file != null || !vm.classes.directoryPlaces(entry).contains(source) ? file : new byte[0];
        }
        if (RemoteArchives.isRemote(archive)) {
            // An archive on the web that was not fetched has nothing to read. Another place's
            // file at the same path is not what the link names.
            return null;
        }
        List<ClassRepository.ResourceCopy> copies = vm.classes.resourceCopies(entry);
        return copies.isEmpty() ? null : copies.get(0).data();
    }

    /**
     * The archive among the known places that a URL names: the sample, a class-path archive or
     * one a loader fetched. Null if the URL names none of them.
     *
     * @param archiveUrl the URL of the archive itself, the part of a {@code jar:} URL before {@code !/}
     */
    public static ClassRepository.Source archiveAt(VirtualMachine vm, String archiveUrl) {
        // An archive read from an address is known by every address it was read from.
        ClassRepository.Source fetched = vm.env.archives.at(archiveUrl);
        if (fetched != null) {
            return fetched;
        }
        for (ClassRepository.Source source : vm.classes.sources()) {
            if (!vm.classes.isDirectory(source) && archiveUrl.equals(locationOrNull(vm, source))) {
                return source;
            }
        }
        return null;
    }

    /**
     * An archive holding the files of one place, for a sample that opens a known archive as a
     * whole after the file it came from is gone from the virtual disk (a dropper that deletes
     * itself, an archive fetched from a URL). The files and their order are the place's; the
     * archive is written anew, so it is not byte for byte the one that was read.
     */
    public static byte[] archiveOf(VirtualMachine vm, ClassRepository.Source source) throws java.io.IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            for (java.util.Map.Entry<String, byte[]> file : vm.classes.filesOf(source).entrySet()) {
                zip.putNextEntry(new java.util.zip.ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /**
     * What reading a directory found as a resource gives: nothing for a directory in an
     * archive, and for one in a directory of classes the names of what it holds now on the
     * virtual disk, one to a line, as a JVM's {@code file:} connection lists a directory.
     * Null if no place has a directory at the path.
     *
     * @param path the directory's path, with or without a closing slash
     */
    public static byte[] directoryContent(VirtualMachine vm, String path) {
        List<ClassRepository.Source> places = vm == null || path == null ? List.of() : vm.classes.directoryPlaces(path);
        if (places.isEmpty()) {
            return null;
        }
        ClassRepository.Source first = places.get(0);
        if (!vm.classes.isDirectory(first)) {
            return new byte[0];
        }
        String at = diskPath(vm, first);
        for (String part : path.split("/")) {
            if (!part.isEmpty()) {
                at = vm.env.files.join(at, part);
            }
        }
        return listing(vm.env.files, at);
    }

    /**
     * The names in a directory of the virtual disk, sorted, each followed by a line feed: what
     * a JVM gives for a {@code file:} URL that names a directory. Null if it is not a directory.
     */
    public static byte[] listing(VirtualFileSystem files, String directory) {
        List<String> names = files.list(directory);
        if (names == null) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        for (String name : names.stream().sorted().toList()) {
            text.append(name).append('\n');
        }
        return text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Where a directory place is on the virtual disk: the sample's path, or beside the sample. */
    private static String diskPath(VirtualMachine vm, ClassRepository.Source source) {
        if (source.kind() == ClassRepository.SourceKind.SAMPLE) {
            return vm.env.samplePath();
        }
        String at = vm.env.files.parent(vm.env.files.absolute(vm.env.samplePath()));
        for (String part : source.name().split("/")) {
            at = vm.env.files.join(at, part);
        }
        return at;
    }

    private static String locationOrNull(VirtualMachine vm, ClassRepository.Source source) {
        try {
            return locationUrl(vm, source);
        } catch (MalformedURLException e) {
            return null;
        }
    }

    private static byte[] copyFrom(VirtualMachine vm, ClassRepository.Source source, String path) {
        for (ClassRepository.ResourceCopy copy : vm.classes.resourceCopies(path)) {
            if (copy.source().equals(source)) {
                return copy.data();
            }
        }
        return null;
    }

    /** The bytes of a resource, from the first place that has it, as a stream; null if there is none. */
    public static InputStream stream(VirtualMachine vm, String name) {
        String path = strip(name);
        byte[] data = vm == null || path == null ? null : vm.classes.resource(path);
        if (data == null && VirtualMachine.current() == vm) {
            // A directory; its listing reads the virtual disk, which only an emulator thread may.
            data = directoryContent(vm, path);
        }
        return data == null ? null : new ByteArrayInputStream(data);
    }

    /**
     * The {@code file:} URL of a path on the virtual disk, built on a handler that refuses to
     * open it, so that JDK code given the URL cannot read the real file at the same path.
     */
    public static URL fileUrl(VirtualMachine vm, String path) throws MalformedURLException {
        URL plain = new SimFile(vm.env.files, path).toURI().toURL();
        return new URL(null, plain.toExternalForm(), new SimURLStreamHandler("file", refused -> {
            if (VirtualMachine.current() == vm) {
                vm.events.addOnce("url-open:" + refused.toExternalForm(), "policy", "blocked",
                        "kind", "url-open-by-jdk", "member", refused.toExternalForm());
            }
        }));
    }

    /**
     * What {@code Object.toString} prints for a loader: the sample's own class name when the
     * loader is the shell of a guest subclass, otherwise the JDK class it stands for, then
     * {@code @} and the hash in hexadecimal.
     *
     * @param jdkName the dotted name of the JDK class the loader stands for
     */
    public static String describe(Object loader, String jdkName) {
        String className = loader instanceof ShellInstance shell && shell.javabyte$state() != null
                ? shell.javabyte$state().type.dottedName() : jdkName;
        return className + '@' + Integer.toHexString(loader.hashCode());
    }

    /**
     * A per-run fixed stand-in for a loader's identity hash (see
     * {@link dev.javabyte.vm.TypeSystem#identityHash}), so the text above is the same in every
     * run. Outside an emulator thread there is nothing to ask, and the real identity hash is used.
     */
    public static int hash(Object loader) {
        VirtualMachine vm = VirtualMachine.current();
        return vm != null ? vm.types.identityHash(loader) : System.identityHashCode(loader);
    }
}
