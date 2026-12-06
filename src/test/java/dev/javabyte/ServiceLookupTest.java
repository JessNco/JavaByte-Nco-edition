package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.sim.ExtraBackend;
import dev.javabyte.guest.sim.LoggerLookup;
import dev.javabyte.report.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        assertEquals(java.util.List.of("logger back end: plain", "stream type: PlainBackend", "stream type: ExtraBackend", "installed: false"),
                Fixtures.stdout(report));
        assertEquals(plain + "," + ExtraBackend.class.getName(),
                Fixtures.events(report, "class", "service-loader").get(0).data().get("providers"));
        assertEquals(0, report.events().byCategory("gap").size());
    }
}
