package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.sim.ExtraBackend;
import dev.javabyte.guest.sim.LoggerLookup;
import dev.javabyte.guest.sim.ResourceLister;
import dev.javabyte.model.ClassRepository;
import dev.javabyte.report.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Service lookups across the sample and the jars on its class path. */
class ServiceLookupTest {

    private static final String SERVICE = "META-INF/services/dev.javabyte.guest.sim.LoggerLookup$Backend";

    @TempDir
    Path temp;

    private static byte[] providers(String... names) {
        return String.join("\n", names).getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * A back end in its own jar lists itself in its own service file. The sample has a file for
     * the same service; both are read, the sample's first, and a name in both counts once.
     */
    @Test
    void providersOfEveryJarOnTheClassPathAreFound() throws Exception {
        String plain = "dev.javabyte.guest.sim.LoggerLookup$PlainBackend";
        Path sample = Fixtures.jar(Files.createDirectories(temp.resolve("sample")), Map.of(SERVICE, providers(plain)), LoggerLookup.class);
        Path library = Fixtures.jar(Files.createDirectories(temp.resolve("library")),
                Map.of(SERVICE, providers(ExtraBackend.class.getName(), plain)), ExtraBackend.class);
        EmulatorConfig config = Fixtures.config(sample);
        config.classpath.add(library.toString());

        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(List.of("logger back end: plain", "stream type: PlainBackend", "stream type: ExtraBackend", "installed: false"),
                Fixtures.stdout(report));
        assertEquals(plain + "," + ExtraBackend.class.getName(),
                Fixtures.events(report, "class", "service-loader").get(0).data().get("providers"));
        assertEquals(0, report.events().byCategory("gap").size());
    }

    /**
     * A library that enumerates a file on the class path itself gets one URL for each jar that
     * has it, the sample's first, and each URL opens its own jar's copy. The class-path jar is
     * named by its file name; where it is on the analysis machine is not shown.
     */
    @Test
    void everyCopyOfAResourceIsListedAndOpensItsOwnContent() throws Exception {
        String path = "META-INF/plugins.list";
        Path sample = Fixtures.jar(Files.createDirectories(temp.resolve("sample")), Map.of(path, providers("from the sample")),
                ResourceLister.class);
        Path library = Fixtures.jar(Files.createDirectories(temp.resolve("library")), Map.of(path, providers("from the library")),
                ExtraBackend.class);
        EmulatorConfig config = Fixtures.config(sample);
        config.classpath.add(library.toString());

        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(List.of(
                "copy 1 in resourcelister.jar: from the sample",
                "copy 2 in extrabackend.jar: from the library",
                "copies 2",
                "first is the sample's: true",
                "thread loader 2 system 2",
                "archive is a file: true, entry from the root: true",
                "missing from that jar: FileNotFoundException"), Fixtures.stdout(report).stream().filter(line -> !line.startsWith("url ")).toList());
        // What the sample is told about the library is a file beside the sample, not where the
        // analyst keeps it.
        assertEquals(List.of(
                "url jar:file:/C:/Users/admin/Downloads/resourcelister.jar!/META-INF/plugins.list",
                "url jar:file:/C:/Users/admin/Downloads/extrabackend.jar!/META-INF/plugins.list"),
                Fixtures.stdout(report).stream().filter(line -> line.startsWith("url ")).toList());
        assertEquals(0, report.events().byCategory("gap").size());
    }

    /**
     * Two class-path jars with one file name are two places to the sample, a class-path
     * directory is a directory, and a URL into a jar that has no such entry finds nothing:
     * it is not answered from some other jar.
     */
    @Test
    void placesWithTheSameNameAndDirectoriesAreToldApart() throws Exception {
        String path = "META-INF/plugins.list";
        Path sample = Fixtures.jar(Files.createDirectories(temp.resolve("sample")), Map.of(path, providers("from the sample")),
                ResourceLister.class);
        Path first = Fixtures.jar(Files.createDirectories(temp.resolve("one")), Map.of(path, providers("from the first")), ExtraBackend.class);
        Path second = Fixtures.jar(Files.createDirectories(temp.resolve("two")), Map.of(path, providers("from the second")), ExtraBackend.class);
        Path directory = Files.createDirectories(temp.resolve("plugins").resolve("META-INF"));
        Files.write(directory.resolve("plugins.list"), providers("from the directory"));
        EmulatorConfig config = Fixtures.config(sample);
        config.classpath.addAll(List.of(first.toString(), second.toString(), directory.getParent().toString()));

        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(List.of(
                "copy 1 in resourcelister.jar: from the sample",
                "url jar:file:/C:/Users/admin/Downloads/resourcelister.jar!/META-INF/plugins.list",
                "copy 2 in extrabackend.jar: from the first",
                "url jar:file:/C:/Users/admin/Downloads/extrabackend.jar!/META-INF/plugins.list",
                "copy 3 in extrabackend.jar: from the second",
                "url jar:file:/C:/Users/admin/Downloads/lib2/extrabackend.jar!/META-INF/plugins.list",
                "copy 4 in file:/C:/Users/admin/Downloads/plugins/META-INF/plugins.list: from the directory",
                "url file:/C:/Users/admin/Downloads/plugins/META-INF/plugins.list",
                "copies 4",
                "first is the sample's: true",
                "thread loader 4 system 4",
                "missing from that jar: FileNotFoundException"), Fixtures.stdout(report));
        assertEquals(0, report.events().byCategory("gap").size());
    }

    /** An archive that repeats one entry name 200,000 times loads as fast as any other, and lists the resource once. */
    @Test
    void anArchiveThatRepeatsANameIsOnePlace() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("first.txt"));
            zip.closeEntry();
        }
        // ZipOutputStream refuses a repeated name, so the entries are written by hand: a local
        // header with no data, which is all the reader that loads samples looks at.
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
        byte[] name = "dup.txt".getBytes(StandardCharsets.US_ASCII);
        java.nio.ByteBuffer header = java.nio.ByteBuffer.allocate(30 + name.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x04034b50).putShort((short) 10).putShort((short) 0).putShort((short) 0).putInt(0).putInt(0).putInt(0).putInt(0)
                .putShort((short) name.length).putShort((short) 0).put(name);
        for (int i = 0; i < 200_000; i++) {
            raw.write(header.array());
        }
        ClassRepository repository = new ClassRepository();
        long started = System.nanoTime();
        repository.addArchive(raw.toByteArray(), "test");
        long millis = (System.nanoTime() - started) / 1_000_000;

        assertEquals(1, repository.resourceCopies("dup.txt").size());
        assertTrue(millis < 10_000, "200,000 repeated entries took " + millis + " ms");
    }
}
