package dev.javabyte.fetch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The download helper, against a server on this computer (which only a test may ask): what it
 * sends, what it brings back, and what it refuses. No test here reaches another computer.
 */
class RemoteFetchTest {

    private HttpServer server;
    private String base;
    /** Every request the server got: path, then the User-Agent and Cookie headers. */
    private final List<String> seen = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            seen.add(exchange.getRequestMethod() + " " + path + " ua=" + exchange.getRequestHeaders().getFirst("User-Agent")
                    + " cookie=" + exchange.getRequestHeaders().getFirst("Cookie"));
            switch (path) {
                case "/stage.jar" -> {
                    byte[] body = "archive bytes".getBytes(StandardCharsets.US_ASCII);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
                case "/moved.jar" -> {
                    exchange.getResponseHeaders().add("Location", "/stage.jar");
                    exchange.sendResponseHeaders(302, -1);
                }
                case "/to-a-file" -> {
                    exchange.getResponseHeaders().add("Location", "file:///etc/passwd");
                    exchange.sendResponseHeaders(302, -1);
                }
                case "/round" -> {
                    exchange.getResponseHeaders().add("Location", "/round");
                    exchange.sendResponseHeaders(302, -1);
                }
                default -> exchange.sendResponseHeaders(404, -1);
            }
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    /** Through the helper process, as a run does it: one GET, named as the sample's Java would name itself. */
    @Test
    void theHelperProcessBringsBackTheBytesAndSendsNothingOfItsOwn() {
        RemoteFetch.Result result = RemoteFetch.download(base + "/stage.jar", "Java/1.8.0_361", true);

        assertNull(result.error());
        assertEquals(200, result.status());
        assertArrayEquals("archive bytes".getBytes(StandardCharsets.US_ASCII), result.body());
        assertEquals(List.of(base + "/stage.jar"), result.requests());
        assertEquals(List.of("GET /stage.jar ua=Java/1.8.0_361 cookie=null"), seen);
    }

    @Test
    void theHelperProcessRefusesThisComputerUnlessATestAllowsIt() {
        RemoteFetch.Result result = RemoteFetch.download(base + "/stage.jar", "Java/1.8.0_361");

        assertTrue(result.error().startsWith("refused: the host is this computer or on a private network"), result.error());
        assertEquals(0, result.body().length);
        assertTrue(seen.isEmpty(), seen.toString());
    }

    @Test
    void redirectsAreFollowedAndEachIsRecorded() {
        RemoteFetch.Result result = RemoteFetch.fetch(base + "/moved.jar", "Java/17", true);

        assertNull(result.error());
        assertEquals(List.of(base + "/moved.jar", base + "/stage.jar"), result.requests());
        assertEquals("archive bytes", new String(result.body(), StandardCharsets.US_ASCII));
    }

    @Test
    void aRedirectIsCheckedLikeTheFirstAddress() {
        // Away from the web altogether: never opened.
        RemoteFetch.Result toFile = RemoteFetch.fetch(base + "/to-a-file", "Java/17", true);
        assertTrue(toFile.error().startsWith("refused: not a web address"), toFile.error());
        assertEquals(0, toFile.body().length);

        RemoteFetch.Result round = RemoteFetch.fetch(base + "/round", "Java/17", true);
        assertEquals("failed: more than " + RemoteFetch.MAX_REDIRECTS + " redirects", round.error());
        assertEquals(RemoteFetch.MAX_REDIRECTS + 1, round.requests().size());
    }

    @Test
    void anAddressWithNothingAtItGivesItsStatus() {
        RemoteFetch.Result result = RemoteFetch.fetch(base + "/gone.jar", "Java/17", true);
        assertNull(result.error());
        assertEquals(404, result.status());
    }

    @Test
    void onlyWebAddressesWithoutCredentialsAreAsked() {
        assertTrue(RemoteFetch.fetch("file:///etc/passwd", "Java/17", true).error().startsWith("refused: not a web address"));
        assertTrue(RemoteFetch.fetch("ftp://127.0.0.1/x.jar", "Java/17", true).error().startsWith("refused: not a web address"));
        assertTrue(RemoteFetch.fetch("http://user:secret@127.0.0.1:" + server.getAddress().getPort() + "/stage.jar", "Java/17", true)
                .error().startsWith("refused: an address with a user name"));
        assertTrue(seen.isEmpty(), seen.toString());
    }

    @Test
    void thisComputerAndPrivateNetworksAreLocal() throws Exception {
        for (String local : List.of("127.0.0.1", "127.8.9.1", "0.0.0.0", "10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.1.1",
                "169.254.169.254", "100.64.0.1", "100.127.255.255", "224.0.0.1", "255.255.255.255", "::1", "::", "fe80::1",
                "fc00::1", "fd12:3456::1", "::ffff:10.0.0.1",
                // IPv6 addresses that stand for a local IPv4 address: 6to4, NAT64, Teredo, IPv4-compatible.
                "2002:7f00:1::1", "2002:a00:1::1", "64:ff9b::7f00:1", "64:ff9b::c0a8:101", "64:ff9b:1::808:808",
                "2001:0:7f00:1::1", "::127.0.0.1", "::ffff:0:10.0.0.1")) {
            assertTrue(RemoteFetch.isLocal(InetAddress.getByName(local)), local);
        }
        for (String remote : List.of("8.8.8.8", "100.63.255.255", "100.128.0.1", "172.32.0.1", "192.169.0.1", "203.0.113.10", "2001:4860:4860::8888",
                "2002:808:808::1", "64:ff9b::808:808", "2001:db8::1")) {
            assertFalse(RemoteFetch.isLocal(InetAddress.getByName(remote)), remote);
        }
    }

    /**
     * The address is the sample's text. It reaches the helper as one address whatever is in
     * it: a quotation mark cannot end it and turn the rest into options of the helper, such as
     * the one that lets a test ask this computer.
     */
    @Test
    void anAddressCannotGiveTheHelperOptions() {
        for (String address : List.of(base + "/stage.jar\" Java/8 --allow-local \"", base + "/stage.jar --allow-local",
                base + "/stage.jar\" --allow-local")) {
            RemoteFetch.Result result = RemoteFetch.download(address, "Java/1.8.0_361");
            assertTrue(result.error() != null && !result.error().contains("helper"), String.valueOf(result.error()));
            assertEquals(0, result.body().length);
        }
        assertTrue(seen.isEmpty(), seen.toString());
        // The user agent is the sample's to choose as well (it follows java.version).
        RemoteFetch.Result result = RemoteFetch.download(base + "/stage.jar", "Java/8\" --allow-local \"", true);
        assertNull(result.error());
        assertEquals(List.of("GET /stage.jar ua=Java/8\" --allow-local \" cookie=null"), seen);
    }

    @Test
    void anAddressTooLongIsNotAsked() {
        RemoteFetch.Result result = RemoteFetch.download(base + "/" + "a".repeat(RemoteFetch.MAX_ADDRESS_CHARS), "Java/17", true);
        assertTrue(result.error().startsWith("refused: an address longer than"), result.error());
        assertTrue(seen.isEmpty(), seen.toString());
    }

    /** A name nobody knows is reported as that, without a request and without a second lookup. */
    @Test
    void aNameNobodyKnowsIsNotAsked() {
        RemoteFetch.Result result = RemoteFetch.fetch("http://no-such-host.invalid/stage.jar", "Java/17", false);
        assertTrue(result.error().startsWith("unknown-host: "), result.error());
        assertTrue(result.requests().isEmpty(), result.requests().toString());
    }
}
