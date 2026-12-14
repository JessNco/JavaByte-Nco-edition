package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.ConfigLoader;
import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.sim.Payload;
import dev.javabyte.guest.sim.RemoteStage;
import dev.javabyte.report.Event;
import dev.javabyte.report.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code network.remoteJars}: what a {@code jar:} link to an archive on a web server gives when
 * fetching is on, and when the person watching the run is asked. The archive is always one the
 * test put in the configuration's web answers. The one test of the path to a real download
 * names a server on this computer, which the download refuses to ask; what the download
 * itself does is tested in {@code RemoteFetchTest}.
 */
class RemoteJarTest {

    @TempDir
    Path temp;

    /** A config whose simulated server holds a stage archive, the same archive on a mirror, a 404 and a web page. */
    private EmulatorConfig config(String remoteJars) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("config.txt", "server=c2.stage.test".getBytes(StandardCharsets.US_ASCII));
        entries.put(Fixtures.entryName(Payload.class), Fixtures.classBytes(Payload.class));
        Path stage = Fixtures.rawJar(temp.resolve("stage-on-server.jar"), null, entries);
        Path work = Files.createDirectories(temp.resolve("sample"));
        EmulatorConfig config = Fixtures.config(Fixtures.jar(work, Map.of(), RemoteStage.class));
        config.network.remoteJars = remoteJars;
        config.network.http.add(rule("stage\\.jar$", 200, stage));
        config.network.http.add(rule("copy\\.jar$", 200, stage));
        config.network.http.add(rule("gone\\.jar$", 404, null));
        EmulatorConfig.HttpRule page = rule("page\\.jar$", 200, null);
        page.body = "<html>not here</html>";
        config.network.http.add(page);
        return config;
    }

    private static EmulatorConfig.HttpRule rule(String url, int status, Path body) {
        EmulatorConfig.HttpRule rule = new EmulatorConfig.HttpRule();
        rule.url = url;
        rule.status = status;
        rule.bodyFile = body == null ? null : body.toString();
        return rule;
    }

    private static List<String> urls(Report report, String category, String action) {
        return Fixtures.events(report, category, action).stream().map(e -> String.valueOf(e.data().get("url"))).toList();
    }

    @Test
    void onFetchesFromTheSimulatedServerAndAnswersFromThatArchiveOnly() throws Exception {
        Report report = Emulator.run(config("on"), temp.resolve("out"));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(List.of(
                "config: server=c2.stage.test",
                "same path as own class: java.io.FileNotFoundException: JAR entry dev/javabyte/guest/sim/RemoteStage.class"
                        + " not found in http://c2.stage.test/stage.jar",
                "not in the archive: java.io.FileNotFoundException: JAR entry nowhere.txt not found in http://c2.stage.test/stage.jar",
                "whole archive: config true, own class false",
                "mirror: server=c2.stage.test",
                "gone: java.io.FileNotFoundException: http://c2.stage.test/gone.jar",
                "not an archive: java.util.zip.ZipException: error in opening zip file",
                "loader finds: jar:http://c2.stage.test/stage.jar!/config.txt",
                "payload ran via remote-jar"), Fixtures.stdout(report));
        // One request for each archive, however many entries were read from it.
        assertEquals(List.of("http://c2.stage.test/stage.jar", "http://mirror.stage.test/copy.jar",
                "http://c2.stage.test/gone.jar", "http://c2.stage.test/page.jar"), urls(report, "net", "http"));
        assertTrue(Fixtures.events(report, "net", "remote-jar").isEmpty());
        // The mirror's copy is the same bytes: unpacked and saved once.
        assertEquals(1, report.toMap().get("artifacts").toString().split("loaded-archives/", -1).length - 1,
                String.valueOf(report.toMap().get("artifacts")));
        assertEquals(1, Fixtures.events(report, "process", "exec").stream()
                .filter(e -> String.valueOf(e.data().get("command")).contains("stage2-remote-jar")).count());
    }

    @Test
    void askFetchesWhatIsAllowedAndRefusesWhatIsNot() throws Exception {
        List<String> asked = new ArrayList<>();
        RunControl control = new RunControl().answerQuestions();
        control.listen(new RunListener() {
            @Override
            public void question(Question question) {
                asked.add(question.kind() + " " + question.subject());
                // Answered from another thread, as a front end does.
                new Thread(() -> control.answer(question.id(), question.subject().contains("c2.stage.test/stage.jar"))).start();
            }
        });
        EmulatorConfig config = config("ask");
        Report report = Emulator.run(config, temp.resolve("out"), control);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        // Each archive is asked about once, though the stage is used five times.
        assertEquals(List.of("remote-jar-simulated http://c2.stage.test/stage.jar", "remote-jar-simulated http://mirror.stage.test/copy.jar",
                "remote-jar-simulated http://c2.stage.test/gone.jar", "remote-jar-simulated http://c2.stage.test/page.jar"), asked);
        List<String> out = Fixtures.stdout(report);
        assertEquals("config: server=c2.stage.test", out.get(0));
        assertEquals("mirror: java.net.ConnectException: Connection refused: connect", out.get(4));
        assertEquals("payload ran via remote-jar", out.get(out.size() - 1));
        assertEquals(List.of("http://c2.stage.test/stage.jar"), urls(report, "net", "http"));
        List<Event> refused = Fixtures.events(report, "net", "remote-jar");
        assertEquals(3, refused.size());
        assertTrue(String.valueOf(refused.get(0).data().get("result")).contains("refused when asked"), refused.toString());
    }

    @Test
    void askWithNobodyToAskFetchesNothingAndSaysSo() throws Exception {
        Report report = Fixtures.run(config("ask"));

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals("config: java.net.ConnectException: Connection refused: connect", Fixtures.stdout(report).get(0));
        assertTrue(urls(report, "net", "http").isEmpty());
        assertTrue(String.valueOf(Fixtures.events(report, "net", "remote-jar").get(0).data().get("result"))
                .contains("nobody could be asked"));
    }

    @Test
    void aStopEndsAWaitForAnAnswerAndTheWaitIsNotCountedAsTheSamplesTime() throws Exception {
        RunControl control = new RunControl().answerQuestions();
        long[] askedAt = new long[1];
        control.listen(new RunListener() {
            @Override
            public void question(Question question) {
                if (askedAt[0] == 0) {
                    askedAt[0] = System.nanoTime();
                    // Nobody answers. Well past the one-second limit, the run is stopped instead.
                    new Thread(() -> {
                        try {
                            Thread.sleep(2500);
                        } catch (InterruptedException e) {
                            return;
                        }
                        control.requestStop();
                    }).start();
                }
            }
        });
        EmulatorConfig config = config("ask");
        config.limits.timeoutSeconds = 1;
        Report report = Emulator.run(config, temp.resolve("out"), control);

        assertTrue(report.hasOutcome("stopped"), Fixtures.outcomes(report));
        assertFalse(report.hasOutcome("timeout"), Fixtures.outcomes(report));
        assertTrue(control.waitedNanos() >= 2_000_000_000L);
    }

    /**
     * An address no web answer covers is a real download, made by the helper process. The
     * helper will not ask this computer or a private network, so a sample cannot use an
     * allowed download to look around the analyst's own network: the server here is never
     * asked, and the report says why.
     */
    @Test
    void aRealDownloadIsNeverMadeToThisComputerOrAPrivateNetwork() throws Exception {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            EmulatorConfig config = config("on");
            EmulatorConfig.EntryPoint entry = new EmulatorConfig.EntryPoint();
            entry.args = List.of("jar:http://127.0.0.1:" + server.getAddress().getPort() + "/inside.jar!/config.txt",
                    "jar:http://10.0.0.7/inside.jar!/config.txt");
            config.entryPoints.add(entry);
            Report report = Fixtures.run(config);

            assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
            List<String> out = Fixtures.stdout(report);
            assertEquals("another: java.net.ConnectException: Connection refused: connect", out.get(out.size() - 2));
            assertEquals("another: java.net.ConnectException: Connection refused: connect", out.get(out.size() - 1));
            List<Event> downloads = Fixtures.events(report, "net", "real-download");
            assertEquals(2, downloads.size(), downloads.toString());
            for (Event download : downloads) {
                assertTrue(String.valueOf(download.data().get("result")).startsWith("refused: the host is this computer or on a private network"),
                        download.toString());
                assertEquals("", String.valueOf(download.data().get("requests")));
            }
            assertEquals(0, asked.get(), "the local server must not have been asked");
        } finally {
            server.stop(0);
        }
    }

    /**
     * A sample chooses how many addresses it asks for. One run makes only so many real
     * downloads, so that "on" does not let it send requests from this computer without end.
     */
    @Test
    void oneRunMakesOnlySoManyRealDownloads() throws Exception {
        EmulatorConfig config = config("on");
        EmulatorConfig.EntryPoint entry = new EmulatorConfig.EntryPoint();
        List<Object> links = new ArrayList<>();
        for (int i = 0; i < dev.javabyte.env.RemoteArchives.MAX_DOWNLOADS + 2; i++) {
            // Private addresses: the helper refuses each without sending anything.
            links.add("jar:http://10.0.0." + (i + 1) + "/inside.jar!/config.txt");
        }
        entry.args = links;
        config.entryPoints.add(entry);
        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(dev.javabyte.env.RemoteArchives.MAX_DOWNLOADS, Fixtures.events(report, "net", "real-download").size());
        List<Event> refused = Fixtures.events(report, "net", "remote-jar");
        assertEquals(2, refused.size(), refused.toString());
        assertTrue(String.valueOf(refused.get(0).data().get("result")).startsWith("not fetched: this run has made "), refused.toString());
        List<String> out = Fixtures.stdout(report);
        assertEquals("another: java.net.ConnectException: Connection refused: connect", out.get(out.size() - 1));
    }

    /** With the network set to offline nothing is downloaded, whatever the option says. */
    @Test
    void offlineNeverDownloads() throws Exception {
        EmulatorConfig config = config("on");
        config.network.http.clear();
        config.network.mode = "offline";
        Report report = Fixtures.run(config);

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals("config: java.net.ConnectException: Connection refused: connect", Fixtures.stdout(report).get(0));
        assertTrue(Fixtures.events(report, "net", "real-download").isEmpty());
    }

    @Test
    void theOptionTakesOnlyItsThreeValues() throws Exception {
        EmulatorConfig config = config("sometimes");
        assertTrue(ConfigLoader.problems(config).stream().anyMatch(p -> p.key().equals("network.remoteJars")),
                ConfigLoader.problems(config).toString());
        assertEquals("off", new EmulatorConfig().network.remoteJars);
    }
}
