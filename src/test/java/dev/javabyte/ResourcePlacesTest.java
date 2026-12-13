package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.sim.ResourceShapes;
import dev.javabyte.report.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Where a sample finds itself: the shape of its resource URLs and what opening them gives,
 * for a jar and for a directory of classes. The expected lines are what a real JVM prints for
 * the {@link ResourceShapes} fixture run from a jar and from a directory, with the simulated
 * machine's paths in place of the real ones.
 */
class ResourcePlacesTest {

    @TempDir
    Path temp;

    private static byte[] text(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    /** A jar as the {@code jar} tool writes it, with an entry for each directory. */
    private Path sampleJar() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("dev/", new byte[0]);
        entries.put(Fixtures.entryName(ResourceShapes.class), Fixtures.classBytes(ResourceShapes.class));
        entries.put("assets/", new byte[0]);
        entries.put("assets/readme.txt", text("read me"));
        return Fixtures.rawJar(temp.resolve("shapes.jar"), ResourceShapes.class.getName(), entries);
    }

    /**
     * The connection behind a {@code jar:} URL is a {@code JarURLConnection}, which gives the
     * entry, the manifest and the archive itself; a directory the jar has an entry for is
     * found as a resource; and a loader the sample made finds by itself only what its own
     * jar holds, while {@code getResource} on it still reaches the sample through the parent.
     */
    @Test
    void aJarSampleOpensItsOwnJarAndItsLoadersFindOnlyTheirOwn() throws Exception {
        Path plugin = Fixtures.rawJar(temp.resolve("plugin.jar"), "none.Main", Map.of("plugin.txt", text("plug")));
        EmulatorConfig config = Fixtures.config(sampleJar());
        EmulatorConfig.FileFixture beside = new EmulatorConfig.FileFixture();
        beside.path = "C:\\Users\\admin\\Downloads\\plugin.jar";
        beside.hostFile = plugin.toString();
        config.environment.files.add(beside);

        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        String jar = "file:/C:/Users/admin/Downloads/shapes.jar";
        assertEquals(List.of(
                "own class: jar:" + jar + "!/dev/javabyte/guest/sim/ResourceShapes.class",
                "code source: " + jar,
                "entry dev/javabyte/guest/sim/ResourceShapes.class of " + jar,
                "main class dev.javabyte.guest.sim.ResourceShapes, manifest true, entry size matches true, in the jar true, same jar true",
                "class file magic cafe",
                "whole jar: entry null, holds this class true, named shapes.jar",
                "whole jar read: no entry name specified",
                "root: null",
                "resource assets: jar:" + jar + "!/assets",
                "  opens: ",
                "resource assets/: jar:" + jar + "!/assets/",
                "  opens: ",
                "resource assets/readme.txt: jar:" + jar + "!/assets/readme.txt",
                "  opens: read me",
                "resource nowhere/: null",
                "directory as a stream: true",
                "plugin finds its own: jar:file:/C:/Users/admin/Downloads/plugin.jar!/plugin.txt",
                "plugin finds the sample's class: null",
                "plugin gets the sample's class: true",
                "manifests found 1 got 2",
                // The Java 8 application loader is a URLClassLoader; it finds what is on the
                // class path, which the plug-in's jar is not.
                "application loader finds the plug-in's: null"), Fixtures.stdout(report));
        assertEquals(0, report.events().byCategory("gap").size(), Fixtures.outcomes(report));
        assertEquals(0, report.events().byCategory("policy").size(), "nothing here is refused or a placeholder");
    }

    /**
     * A sample given as a directory of classes is a directory on the virtual disk: its
     * resources have {@code file:} URLs that are files there, its code source ends in a slash,
     * and a directory in it is a resource that reads as the names it holds.
     */
    @Test
    void aDirectorySampleHasFileUrls() throws Exception {
        Path root = Files.createDirectories(temp.resolve("classes"));
        Path classFile = root.resolve(Fixtures.entryName(ResourceShapes.class));
        Files.createDirectories(classFile.getParent());
        Files.write(classFile, Fixtures.classBytes(ResourceShapes.class));
        Files.createDirectories(root.resolve("assets"));
        Files.write(root.resolve("assets").resolve("readme.txt"), text("read me"));
        Files.createDirectories(root.resolve("META-INF"));
        Files.write(root.resolve("META-INF").resolve("MANIFEST.MF"),
                text("Manifest-Version: 1.0\r\nMain-Class: " + ResourceShapes.class.getName() + "\r\n\r\n"));

        Report report = Fixtures.run(Fixtures.config(root));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        String directory = "file:/C:/Users/admin/Downloads/classes/";
        assertEquals(List.of(
                "own class: " + directory + "dev/javabyte/guest/sim/ResourceShapes.class",
                "code source: " + directory,
                "not in a jar: sun.net.www.protocol.file.FileURLConnection, " + Files.size(classFile) + " bytes, is a file: true",
                "root: " + directory,
                "resource assets: " + directory + "assets",
                "  opens: readme.txt",
                "resource assets/: " + directory + "assets/",
                "  opens: readme.txt",
                "resource assets/readme.txt: " + directory + "assets/readme.txt",
                "  opens: read me",
                "resource nowhere/: null",
                "directory as a stream: true"), Fixtures.stdout(report));
        assertEquals(0, report.events().byCategory("gap").size(), Fixtures.outcomes(report));
    }

    /**
     * A jar without entries for its directories, as many packers write them, has no directory
     * to find: a real loader answers null for it too.
     */
    @Test
    void aDirectoryTheJarHasNoEntryForIsNotFound() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(Fixtures.entryName(ResourceShapes.class), Fixtures.classBytes(ResourceShapes.class));
        entries.put("assets/readme.txt", text("read me"));
        Path sample = Fixtures.rawJar(temp.resolve("shapes.jar"), ResourceShapes.class.getName(), entries);

        List<String> printed = Fixtures.stdout(Fixtures.run(Fixtures.config(sample)));

        assertTrue(printed.contains("resource assets/: null"), printed.toString());
        assertTrue(printed.contains("resource assets: null"), printed.toString());
        assertTrue(printed.contains("directory as a stream: false"), printed.toString());
        assertTrue(printed.contains("  opens: read me"), printed.toString());
    }

    /** The jar a sample runs from can still be opened as a whole after the sample deleted its file. */
    @Test
    void theSamplesJarOpensAfterTheSampleDeletedIt() throws Exception {
        EmulatorConfig config = Fixtures.config(sampleJar());
        EmulatorConfig.EntryPoint entry = new EmulatorConfig.EntryPoint();
        entry.args = List.of("after-delete");
        config.entryPoints.add(entry);

        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals("deleted itself: true, still opens: true", Fixtures.stdout(report).get(2));
        assertEquals(0, report.events().byCategory("gap").size(), Fixtures.outcomes(report));
    }
}
