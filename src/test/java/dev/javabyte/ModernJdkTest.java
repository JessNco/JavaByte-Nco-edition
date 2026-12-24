package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.ConfigLoader;
import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.KeyStretcher;
import dev.javabyte.guest.ModernClient;
import dev.javabyte.report.Event;
import dev.javabyte.report.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What samples built for current Java and current HTTP libraries need: Java 21 thread
 * builders, the default socket factory and the platform trust manager factory (which OkHttp
 * uses before its first request), and records of key derivations, hashes and MACs.
 */
class ModernJdkTest {

    @TempDir
    Path temp;

    private Report runClient(EmulatorConfig config) throws Exception {
        Report report = Fixtures.run(config);
        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        return report;
    }

    private EmulatorConfig clientConfig() throws Exception {
        return Fixtures.config(Fixtures.jar(temp, Map.of(), ModernClient.class));
    }

    private static Map<String, Object> only(Report report, String category, String action) {
        List<Event> found = Fixtures.events(report, category, action);
        assertEquals(1, found.size(), category + '.' + action + ": " + found);
        return found.get(0).data();
    }

    @Test
    void threadBuildersStartTheirThreadsOnTheScheduler() throws Exception {
        List<String> expected = List.of("ran:worker-0", "true", "ran:worker-1", "true", "true",
                "ran:plain", "false", "restart refused", "ran:", "done");
        byte[] bytes = GeneratedClasses.threadBuilders("ThreadBuilders");
        if (Runtime.version().feature() >= 21) {
            assertEquals(expected, Fixtures.realOutput("ThreadBuilders", bytes), "the fixture itself, on the real JVM");
        }
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("ThreadBuilders.class", bytes);
        Report report = Fixtures.run(Fixtures.config(Fixtures.rawJar(temp.resolve("builders.jar"), "ThreadBuilders", entries)));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(expected, Fixtures.stdout(report), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"));
        assertEquals(List.of(), report.events().byCategory("policy"));
        List<Event> started = Fixtures.events(report, "thread", "start");
        assertEquals(List.of("worker-0", "worker-1", "plain", ""), started.stream().map(e -> e.data().get("name")).toList());
        assertEquals(List.of(true, true, false, true), started.stream().map(e -> e.data().get("virtual")).toList());
    }

    /**
     * Switches with type patterns, record patterns, guards, {@code case null} and enum
     * constants among patterns print what a real JVM prints. The fixture needs a Java 21
     * compiler, so on an older JDK the test is skipped.
     */
    @Test
    void patternSwitchesMatchRealJvm() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Runtime.version().feature() >= 21, "needs a Java 21 compiler");
        Map<String, byte[]> entries = Fixtures.compile(temp, "/java21/PatternSwitches.java", 21);
        List<String> expected = Fixtures.realOutput("PatternSwitches", entries);
        assertEquals(List.of("aothernull", "SxLSlong oneI5BI50D1.5NIA3EBL2dflt"), expected.subList(0, 2), "fixture self-check");
        assertEquals(10, expected.size(), "fixture self-check: " + expected);

        Report report = Fixtures.run(Fixtures.config(Fixtures.rawJar(temp.resolve("switches.jar"), "PatternSwitches", entries)));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals(List.of(), report.events().byCategory("policy"));
    }

    /**
     * {@code sun.misc.Unsafe} on the sample's own fields, arrays and off-heap memory gives what
     * a real JVM gives, with no gap and no placeholder call. The real JVM is asked too while
     * it still answers (from Java 26 its Unsafe refuses memory access).
     */
    @Test
    void unsafeFieldArrayAndMemoryAccessMatchRealJvm() throws Exception {
        Map<String, byte[]> entries = Fixtures.compile(temp, "/unsafe/UnsafeTricks.java", 0);
        List<String> expected = List.of("got true sun.misc.Unsafe", "sizes 8 4096", "read 7", "write 9", "cas true false 10",
                "add 10 15 15 1", "long 1099511627776 1099511627776 true 6 8", "ref r true s s t", "volatile 22",
                "small true -2 300 y 3.25 4.75 true -2 y 4.75", "inherited 70 71", "static 7 M M", "allocate 0 null NoCtor",
                "ints 4 2 30 true 10", "longs 8 60 5", "bytes 1 40 2", "objects B a true A", "chars az",
                "throw java.io.IOException: sneaky", "memory true 11223344 68 102030405060708 1 127 k 6.5 4386",
                "wide 807060504030201 9080706", "copy [1, 13, 12, 11, 10, 6, 7, 8, 9] b0c0d01", "reflective 123 123", "done");
        if (Runtime.version().feature() <= 25) {
            assertEquals(String.join("\n", expected), String.join("\n", Fixtures.realOutput("UnsafeTricks", entries)),
                    "the fixture itself, on the real JVM");
        }

        Report report = Fixtures.run(Fixtures.config(Fixtures.rawJar(temp.resolve("unsafe.jar"), "UnsafeTricks", entries)));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals(List.of(), report.events().byCategory("policy"));
        assertEquals("UnsafeTricks$NoCtor", only(report, "reflect", "unsafe-allocate").get("class"));
        assertEquals("java.io.IOException", only(report, "reflect", "unsafe-throw").get("exception"));
        assertTrue(Fixtures.events(report, "reflect", "unsafe-field").stream()
                .anyMatch(event -> "counter".equals(event.data().get("field"))), "fields reached through Unsafe are listed");
    }

    /**
     * Unsafe never reaches the analysis JVM: a field of a JDK object, an offset that is no
     * field or element, memory nobody allocated and an instance of a JDK class are each
     * refused with a gap and answered with zero or null, and the objects are unchanged.
     */
    @Test
    void unsafeAccessOutsideTheSimulationIsRefused() throws Exception {
        Map<String, byte[]> entries = Fixtures.compile(temp, "/unsafe/UnsafeLimits.java", 0);
        Report report = Fixtures.run(Fixtures.config(Fixtures.rawJar(temp.resolve("limits.jar"), "UnsafeLimits", entries)));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(List.of("jdk field 0 0 null", "still secret " + "secret".hashCode(), "wrong kind 0 null 0 0",
                "out of bounds 0 0 0 0", "wild 0 0", "past the end 0 0", "freed 0", "jdk instance null null", "done 7 12"),
                Fixtures.stdout(report), Fixtures.outcomes(report));
        List<Object> gaps = report.events().byCategory("gap").stream().map(event -> event.data().get("detail")).toList();
        for (String wanted : List.of(
                "Unsafe.objectFieldOffset on a field of a JDK class (java.lang.String.hash) is not simulated",
                "Unsafe.putInt on java.lang.String, at an offset that is no field of its own of that type, is not simulated",
                "Unsafe.getInt on an array ([I) outside its elements is not simulated",
                "Unsafe.putLong on memory that is not allocated is not simulated",
                "Unsafe.allocateInstance on a JDK class (java.io.File) is not simulated",
                "Unsafe.allocateInstance on UnsafeLimits$Listed, which extends a JDK class, is not simulated")) {
            assertTrue(gaps.contains(wanted), wanted + " not in " + gaps);
        }
    }

    @Test
    void theDefaultSocketFactoryAndTrustManagersReachTheSimulatedNetwork() throws Exception {
        Report report = runClient(clientConfig());

        assertTrue(Fixtures.stdout(report).contains("trust managers 1 x509 true"), Fixtures.outcomes(report));
        List<Object> endpoints = Fixtures.events(report, "net", "connect").stream().map(e -> e.data().get("endpoint")).toList();
        assertEquals(List.of("plain.client.test:8080", "tls.client.test:443"), endpoints);
        List<Object> sent = Fixtures.events(report, "net", "send").stream().map(e -> e.data().get("preview")).toList();
        assertEquals(List.of("PING", "HELLO"), sent);
        // Nothing was refused: the JDK's own factory, which reads the certificate store from
        // disk, was never called.
        assertEquals(List.of(), report.events().byCategory("policy"));
        assertEquals(List.of(), report.events().byCategory("gap"));
    }

    @Test
    void keyDerivationsHashesAndMacsAreRecordedWithTheirInputs() throws Exception {
        Report report = runClient(clientConfig());

        byte[] salt = "pepper".getBytes(StandardCharsets.US_ASCII);
        byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                .generateSecret(new PBEKeySpec("hunter2".toCharArray(), salt, 1000, 256)).getEncoded();
        Map<String, Object> derivation = only(report, "crypto", "key-derivation");
        assertEquals("PBKDF2WithHmacSHA1", derivation.get("algorithm"));
        assertEquals("hunter2", derivation.get("password"));
        assertEquals(HexFormat.of().formatHex(salt), derivation.get("salt"));
        assertEquals(1000, derivation.get("iterations"));
        assertEquals(256, derivation.get("keyLength"));
        assertEquals(HexFormat.of().formatHex(key), derivation.get("key"));

        // Two updates are shown together, as the input of the one digest they made.
        Map<String, Object> digest = only(report, "crypto", "digest");
        assertEquals("SHA-256", digest.get("algorithm"));
        assertEquals("build-1234", digest.get("input"));
        assertEquals(10L, ((Number) digest.get("size")).longValue());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("build-1234".getBytes(StandardCharsets.US_ASCII))),
                digest.get("output"));

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("mac-key".getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
        Map<String, Object> recorded = only(report, "crypto", "mac");
        assertEquals("HmacSHA256", recorded.get("algorithm"));
        assertEquals(HexFormat.of().formatHex("mac-key".getBytes(StandardCharsets.US_ASCII)), recorded.get("key"));
        assertEquals("signed", recorded.get("input"));
        assertEquals(HexFormat.of().formatHex(mac.doFinal("signed".getBytes(StandardCharsets.US_ASCII))), recorded.get("output"));

        // The summary a person reads first names the keys too.
        String summary = report.toText();
        assertTrue(summary.contains("Keys derived from passwords (1)\n  PBKDF2WithHmacSHA1  password=hunter2  salt="), summary);
        assertTrue(summary.contains("Cipher keys (2)\n  AES/CBC/PKCS5Padding  mode=encrypt  key=" + HexFormat.of().formatHex(key)), summary);
        assertTrue(summary.contains("Cipher output (decrypted data appears here)"), summary);
    }

    private static String decryptedConfig(Report report) {
        return Fixtures.events(report, "crypto", "cipher-output").stream()
                .map(e -> (String) e.data().get("preview"))
                .filter(preview -> preview.startsWith("padding;"))
                .findFirst().orElseThrow();
    }

    private static String returnedConfig(Report report) {
        return Fixtures.events(report, "string", "returned").stream()
                .filter(e -> String.valueOf(e.data().get("method")).contains("longConfig"))
                .map(e -> (String) e.data().get("value"))
                .findFirst().orElseThrow();
    }

    @Test
    void previewLengthDecidesHowMuchOfAValueIsShown() throws Exception {
        String full = ModernClient.longConfig();

        Report standard = runClient(clientConfig());
        assertEquals(full.substring(0, 2000) + "...(3000 chars)", returnedConfig(standard));
        assertEquals(full.substring(0, 2000) + "...(3000 bytes)", decryptedConfig(standard));

        EmulatorConfig longer = clientConfig();
        longer.trace.previewLength = 4000;
        Report report = runClient(longer);
        assertEquals(full, returnedConfig(report));
        assertEquals(full, decryptedConfig(report));
        assertTrue(full.endsWith("END=c2.test"));
    }

    /**
     * A loop that hashes thousands of times gets a share of the category and no more, so the
     * key it leads to is still in the report; the cut is marked once.
     */
    @Test
    void endlessHashesLeaveRoomForTheKeyTheyLeadTo() throws Exception {
        EmulatorConfig config = Fixtures.config(Fixtures.jar(temp, Map.of(), KeyStretcher.class));
        config.limits.maxEventsPerCategory = 400;
        Report report = runClient(config);

        assertEquals(100, Fixtures.events(report, "crypto", "digest").size(), "a quarter of the category");
        assertEquals(100, only(report, "crypto", "not-recorded").get("after"));
        assertEquals(Map.of(), report.events().dropped(), "nothing was pushed out");

        byte[] key = "seed".getBytes(StandardCharsets.US_ASCII);
        for (int round = 0; round < 3000; round++) {
            key = MessageDigest.getInstance("SHA-256").digest(key);
        }
        String stretched = HexFormat.of().formatHex(key);
        List<Event> inits = Fixtures.events(report, "crypto", "cipher-init");
        assertTrue(inits.stream().anyMatch(e -> stretched.equals(e.data().get("key"))), "the stretched key: " + inits);

        // A password-based cipher shows the salt and iteration count that make the password a key.
        Map<String, Object> passwordBased = inits.stream().map(Event::data)
                .filter(data -> "PBEWithMD5AndDES".equals(data.get("algorithm"))).findFirst().orElseThrow();
        assertEquals(HexFormat.of().formatHex("letmein".getBytes(StandardCharsets.US_ASCII)), passwordBased.get("key"));
        assertEquals(HexFormat.of().formatHex("saltsalt".getBytes(StandardCharsets.US_ASCII)), passwordBased.get("salt"));
        assertEquals(77, passwordBased.get("iterations"));
        List<Map<String, Object>> derivations = Fixtures.events(report, "crypto", "key-derivation").stream().map(Event::data).toList();
        assertEquals("letmein", derivations.get(0).get("password"));
        assertEquals(null, derivations.get(0).get("passwordUtf16"), "plain text needs no second form");
        // A password that is not valid text is also given exactly, as hex of its characters.
        assertEquals("d800006103ae", derivations.get(1).get("passwordUtf16"));
    }

    /** Output of {@code Cipher.update} is shown too, marked as part of a longer stream. */
    @Test
    void blocksDecryptedOneAtATimeAreShown() throws Exception {
        Report report = runClient(Fixtures.config(Fixtures.jar(temp, Map.of(), KeyStretcher.class)));

        List<Map<String, Object>> outputs = Fixtures.events(report, "crypto", "cipher-output").stream().map(Event::data).toList();
        Map<String, Object> first = outputs.stream().filter(data -> Boolean.TRUE.equals(data.get("partial"))).findFirst().orElseThrow();
        assertTrue(String.valueOf(first.get("preview")).startsWith("first block here"), String.valueOf(first));
        assertTrue(outputs.stream().anyMatch(data -> data.get("partial") == null
                && String.valueOf(data.get("preview")).endsWith("the end")), "the final block: " + outputs);
    }

    /** What is read through a {@code CipherInputStream} is shown whole, whatever reads it. */
    @Test
    void dataDecryptedThroughAStreamIsShown() throws Exception {
        Report report = runClient(Fixtures.config(Fixtures.jar(temp, Map.of(), KeyStretcher.class)));

        assertTrue(Fixtures.stdout(report).contains("stream 44"), Fixtures.outcomes(report));
        Map<String, Object> stream = Fixtures.events(report, "crypto", "cipher-output").stream().map(Event::data)
                .filter(data -> Boolean.TRUE.equals(data.get("stream"))).findFirst().orElseThrow();
        assertEquals("first block here; second block here; the end", stream.get("preview"));
        assertEquals(44L, ((Number) stream.get("size")).longValue());
        assertEquals("AES/CBC/PKCS5Padding", stream.get("algorithm"));
        assertEquals(List.of(), report.events().byCategory("gap"));
    }

    @Test
    void previewLengthMustBePositive() {
        EmulatorConfig config = new EmulatorConfig();
        config.trace.previewLength = 0;
        assertEquals(List.of("trace.previewLength"),
                ConfigLoader.problems(config).stream().map(ConfigLoader.Problem::key).toList());
    }
}
