package dev.javabyte.model;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/**
 * Every class and resource the guest program can see.
 *
 * <p>There is deliberately one flat namespace instead of a tree of class loaders. Malware uses
 * custom loaders to hide code, not to isolate it; putting everything in one place means a class
 * defined at run time is immediately reachable however the sample later asks for it.
 */
public final class ClassRepository {

    /** Largest archive entry that is read. Real classes and payloads are far smaller. */
    static final int MAX_ENTRY_BYTES = 256 * 1024 * 1024;

    /**
     * The most bytes kept from one archive in all. Many entries that each pass the per-entry
     * limit can still unpack to far more than memory holds; what is past this total is left
     * out and said so, instead of the tool dying of memory.
     */
    static final long MAX_ARCHIVE_BYTES = 1024L * 1024 * 1024;

    /** Raw class files by internal name, parsed on first use so huge bundled libraries cost nothing. */
    private final Map<String, byte[]> classBytes = new LinkedHashMap<>();
    private final Map<String, String> classOrigins = new LinkedHashMap<>();
    private final Map<String, GuestClass> loaded = new LinkedHashMap<>();
    private final Map<String, byte[]> resources = new LinkedHashMap<>();
    /**
     * Every copy of each resource, in class-path order, with the place it came from.
     * {@link #resources} keeps the first file at a path, as a class loader's
     * {@code getResource} does; {@code getResources} and service lookups see them all, since
     * each jar has its own files under the same path (a service file, a manifest). One place
     * contributes one copy of a path, as one jar does to a real loader, however often an
     * archive repeats an entry name.
     */
    private final Map<String, List<ResourceCopy>> copies = new LinkedHashMap<>();
    /**
     * The places that have a directory at a path (written without a closing slash), in
     * class-path order. A loader finds a directory as a resource where the place really has
     * one: an archive only if it holds an entry for the directory itself, which archives may
     * leave out, a directory of classes for every directory in it.
     */
    private final Map<String, List<Source>> directories = new LinkedHashMap<>();
    /** True if the sample is a directory of classes, so that its files have {@code file:} URLs. */
    private boolean sampleIsDirectory;
    /** Every place resources were added from, the sample first. */
    private final List<Source> sources = new ArrayList<>(List.of(Source.SAMPLE));
    private final List<String> unparseable = new ArrayList<>();
    private int classesAdded;
    private BiConsumer<GuestClass, String> onLoad = (cls, origin) -> {};
    private java.util.function.Predicate<String> missingClassResolver = name -> false;

    /** Called whenever a class is parsed; the VM uses it to attach hooks and trace flags. */
    public void setLoadListener(BiConsumer<GuestClass, String> listener) {
        this.onLoad = listener;
    }

    /**
     * Sets the callback tried when a class is not known. It may define the class (by asking the
     * sample's own class loaders) and returns true if the class now exists.
     */
    public void setMissingClassResolver(java.util.function.Predicate<String> resolver) {
        this.missingClassResolver = resolver;
    }

    /**
     * Adds every entry of a jar or zip held in memory.
     *
     * <p>The archive is read as data by a stream reader; it is never handed to a class loader.
     * Entries are keyed by path because that is how the JVM locates classes, whatever name the
     * class file claims internally.
     *
     * @return the archive's manifest, or null if it has none
     */
    public Manifest addArchive(byte[] archive, String origin) throws IOException {
        return addArchive(archive, origin, Source.SAMPLE);
    }

    /**
     * Adds every entry of a jar or zip held in memory, as {@link #addArchive(byte[], String)}.
     *
     * @param source the place the archive is at, as the sample is to see it
     */
    public Manifest addArchive(byte[] archive, String origin, Source source) throws IOException {
        remember(source);
        Manifest manifest = null;
        int entriesRead = 0;
        long kept = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                // Some protectors store classes as "Foo.class/" so that zip tools show a directory.
                if (name.endsWith(".class/")) {
                    name = name.substring(0, name.length() - 1);
                } else if (entry.isDirectory()) {
                    putDirectory(name, source);
                    continue;
                }
                // Read one byte past the limit to tell "exactly at the limit" from "over it".
                byte[] data = zip.readNBytes(MAX_ENTRY_BYTES + 1);
                if (data.length > MAX_ENTRY_BYTES) {
                    // A decompression bomb. Skipping the entry costs one resource; reading it
                    // could cost the whole analysis.
                    unparseable.add(name + ": entry larger than " + MAX_ENTRY_BYTES + " bytes, skipped");
                    continue;
                }
                kept += data.length;
                if (kept > MAX_ARCHIVE_BYTES) {
                    unparseable.add("(archive from " + origin + ") unpacks to more than " + MAX_ARCHIVE_BYTES
                            + " bytes: entries after the first " + entriesRead + " were left out");
                    break;
                }
                // Requiring the class-file magic keeps decoy entries (obfuscators add thousands of
                // one-byte ".class" files to confuse tools) from being reported as broken classes.
                if (name.endsWith(".class") && !name.startsWith("META-INF/versions/") && hasClassMagic(data)) {
                    addClassBytes(name.substring(0, name.length() - ".class".length()), data, origin);
                }
                // Classes are also kept as resources: loaders read their own .class files as data.
                putResource(name, data, source);
                entriesRead++;
                if (name.equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                    manifest = readManifest(data);
                }
            }
        } catch (IOException | IllegalArgumentException damaged) {
            // Truncated downloads and deliberately broken archives are common. Whatever was
            // readable before the damage is still worth analysing, so keep it and say where
            // reading stopped. (ZipInputStream reports bad entry names as IllegalArgumentException.)
            unparseable.add("(archive from " + origin + ") damaged after " + entriesRead + " entries: " + damaged);
        }
        return manifest;
    }

    /** A manifest that cannot be parsed is treated as absent; the entry stays readable as a resource. */
    private Manifest readManifest(byte[] data) {
        try {
            return new Manifest(new ByteArrayInputStream(data));
        } catch (IOException malformed) {
            unparseable.add("META-INF/MANIFEST.MF: " + malformed);
            return null;
        }
    }

    private static boolean hasClassMagic(byte[] data) {
        return data.length > 8 && (data[0] & 0xFF) == 0xCA && (data[1] & 0xFF) == 0xFE
                && (data[2] & 0xFF) == 0xBA && (data[3] & 0xFF) == 0xBE;
    }

    /** Registers one class file under an explicit internal name. First definition wins. */
    public void addClassBytes(String internalName, byte[] data, String origin) {
        if (classBytes.putIfAbsent(internalName, data) == null) {
            classOrigins.put(internalName, origin);
            classesAdded++;
        }
    }

    /**
     * How many classes have been added so far. A lookup that found no class need not be
     * repeated while this has not changed: nothing new can be found.
     */
    public int classesAdded() {
        return classesAdded;
    }

    /** Registers a single class file, using the name recorded inside it. */
    public String addClassFile(byte[] data, String origin) {
        String name = new ClassReader(data).getClassName();
        addClassBytes(name, data, origin);
        return name;
    }

    /** Adds one resource of the sample itself; the first file at a path wins. */
    public void addResource(String path, byte[] data) {
        addResource(path, data, Source.SAMPLE);
    }

    /** Adds one resource from {@code source}, such as a file of a class-path directory. */
    public void addResource(String path, byte[] data, Source source) {
        remember(source);
        putResource(path, data, source);
    }

    /**
     * Records that a place has a directory at a path, which makes the directory a resource
     * there. For an archive this is an entry of its own; see {@link #directories}.
     *
     * @param path the directory's path in the place, with or without a closing slash
     */
    public void addDirectory(String path, Source source) {
        remember(source);
        putDirectory(path, source);
    }

    private void putDirectory(String path, Source source) {
        String bare = bare(path);
        if (bare.isEmpty()) {
            return;
        }
        List<Source> places = directories.computeIfAbsent(bare, unused -> new ArrayList<>(1));
        if (!places.contains(source)) {
            places.add(source);
        }
    }

    private static String bare(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(0, end);
    }

    /**
     * The places that have a directory at a path, in class-path order; empty if none has.
     *
     * @param path the directory's path, with or without a closing slash; empty for the root
     */
    public List<Source> directoryPlaces(String path) {
        String bare = bare(path);
        if (bare.isEmpty()) {
            // The root: a directory of classes is one itself; an archive has no entry for it.
            return sources.stream().filter(this::isDirectory).toList();
        }
        return directories.getOrDefault(bare, List.of());
    }

    /** Says that the sample is a directory of classes, not an archive. */
    public void sampleIsDirectory() {
        sampleIsDirectory = true;
    }

    /**
     * True if a place is a directory, whose files a loader names with {@code file:} URLs:
     * a class-path directory, or the sample when it was given as a directory of classes.
     */
    public boolean isDirectory(Source source) {
        return source.kind() == SourceKind.DIRECTORY || (source.kind() == SourceKind.SAMPLE && sampleIsDirectory);
    }

    /**
     * Every file a place has, by path, in the order they were added. Walks all resources, so
     * it is for the rare caller that needs a place as a whole, not for a lookup.
     */
    public Map<String, byte[]> filesOf(Source source) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (Map.Entry<String, List<ResourceCopy>> entry : copies.entrySet()) {
            for (ResourceCopy copy : entry.getValue()) {
                if (copy.source().equals(source)) {
                    files.put(entry.getKey(), copy.data());
                    break;
                }
            }
        }
        return files;
    }

    private void remember(Source source) {
        if (!sources.contains(source)) {
            sources.add(source);
        }
    }

    private void putResource(String path, byte[] data, Source source) {
        resources.putIfAbsent(path, data);
        List<ResourceCopy> known = copies.get(path);
        if (known == null) {
            copies.put(path, List.of(new ResourceCopy(source, data))); // nearly every path has one copy
        } else if (!known.get(known.size() - 1).source().equals(source)) {
            // A second place has the path. (An archive that repeats a name adds nothing: the
            // first entry is the one a loader finds, and a sample could repeat one a million times.)
            if (known.size() == 1) {
                known = new ArrayList<>(known);
                copies.put(path, known);
            }
            known.add(new ResourceCopy(source, data));
        }
    }

    /** What kind of place resources come from, which decides the shape of their URLs. */
    public enum SourceKind {
        /** The sample itself. */
        SAMPLE,
        /** A class-path archive, known to the sample as a file beside it. */
        ARCHIVE,
        /** A class-path directory, known to the sample as a directory beside it. */
        DIRECTORY,
        /** An archive a loader of the sample fetched from a URL. */
        URL
    }

    /**
     * A place resources come from.
     *
     * @param name for an archive or directory of the class path, its path relative to the
     *             sample's directory (its file name, never its path on the analysis machine);
     *             for {@link SourceKind#URL}, the URL; for the sample, empty
     */
    public record Source(SourceKind kind, String name) {
        /** The sample itself. */
        public static final Source SAMPLE = new Source(SourceKind.SAMPLE, "");
    }

    /** One file at a resource path, and the place it is in. */
    public record ResourceCopy(Source source, byte[] data) {}

    /** Every place resources were added from, the sample first, then in class-path order. */
    public List<Source> sources() {
        return List.copyOf(sources);
    }

    /** Every file at a resource path, the sample's first, then in class-path order; empty if there is none. */
    public List<ResourceCopy> resourceCopies(String path) {
        return copies.getOrDefault(path, List.of());
    }

    /**
     * The provider files for a service from the sample, every class-path entry and every
     * archive a loader fetched, the sample's first; empty if none names the service.
     *
     * @param service binary name of the service type, which is the file's name
     */
    public List<byte[]> serviceFiles(String service) {
        return resourceCopies("META-INF/services/" + service).stream().map(ResourceCopy::data).toList();
    }

    /** Returns the interpreted class with this internal name, or null if it is not a guest class. */
    public GuestClass find(String internalName) {
        GuestClass cls = loaded.get(internalName);
        if (cls != null) {
            return cls;
        }
        byte[] data = classBytes.get(internalName);
        if (data == null) {
            if (!missingClassResolver.test(internalName)) {
                return null;
            }
            // The resolver may already have parsed the class while defining it.
            cls = loaded.get(internalName);
            data = classBytes.get(internalName);
            if (cls != null || data == null) {
                return cls;
            }
        }
        try {
            ClassNode node = new ClassNode();
            // Stack map frames are only needed by a verifier; skipping them also avoids failing
            // on samples that corrupt frames on purpose to break decompilers.
            new ClassReader(data).accept(node, ClassReader.SKIP_FRAMES);
            // Key by the requested name even if the file claims another, matching JVM lookup by path.
            node.name = internalName;
            cls = new GuestClass(this, node, data, classOrigins.get(internalName));
        } catch (RuntimeException e) {
            // Remember the failure so the class is reported once and then treated as absent.
            classBytes.remove(internalName);
            unparseable.add(internalName + ": " + e);
            return null;
        }
        loaded.put(internalName, cls);
        onLoad.accept(cls, cls.origin);
        return cls;
    }

    public boolean contains(String internalName) {
        return loaded.containsKey(internalName) || classBytes.containsKey(internalName);
    }

    public byte[] resource(String path) {
        return resources.get(path);
    }

    public Collection<String> classNames() {
        return classBytes.keySet();
    }

    public Collection<String> resourceNames() {
        return resources.keySet();
    }

    public List<String> unparseable() {
        return unparseable;
    }
}
