package dev.javabyte.fetch;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Downloads one archive from a web address, for a remote {@code jar:} link the analyst allowed.
 *
 * <p>The download is done by a second JVM started for it ({@link #main}), not by the JVM that
 * interprets the sample. That JVM has host name lookups turned off as a backstop against
 * defects, and holds everything the sample has been told and has made; the helper holds
 * nothing but the address. It gets the address, makes plain GET requests, and writes what it
 * received to its output. It is given no cookies, no credentials and no data from the run.
 *
 * <p>What is refused: any address that is not {@code http:} or {@code https:}; a host that
 * is, or resolves to, this computer or a private network, so that a sample cannot use the
 * download to look around the analyst's own network (behind a web proxy the proxy looks names
 * up itself, and only what this computer finds for the name can be checked); more than {@link #MAX_REDIRECTS}
 * redirects; an answer larger than {@link #MAX_BYTES}. Each redirect is checked like the first
 * address.
 *
 * <p>The answer is bytes and is only ever treated as bytes: the caller unpacks it as the
 * sample itself is unpacked, to be interpreted.
 */
public final class RemoteFetch {

    /** The largest answer kept. A larger one is an error, not a truncated archive. */
    public static final int MAX_BYTES = 64 * 1024 * 1024;
    /** How many redirects are followed. */
    public static final int MAX_REDIRECTS = 5;
    /** How long the whole download may take before the helper is ended. */
    static final long TOTAL_SECONDS = 60;
    private static final int CONNECT_MILLIS = 10_000;
    private static final int READ_MILLIS = 20_000;
    /** The longest address asked. No real address comes near it. */
    static final int MAX_ADDRESS_CHARS = 8000;

    private RemoteFetch() {}

    /**
     * What a download gave.
     *
     * @param status the HTTP status of the last answer; 0 if there was none
     * @param body the bytes received; empty unless the status is below 400
     * @param requests every request made, in order: the address first, then each redirect
     * @param error why nothing was received, or null. One word, a colon, then details:
     *              {@code refused} (an address the helper will not ask), {@code unknown-host},
     *              {@code failed} (anything else)
     */
    public record Result(int status, byte[] body, List<String> requests, String error) {}

    /**
     * Downloads from an address in a helper process and waits for it.
     *
     * @param url an {@code http:} or {@code https:} address, as the sample wrote it
     * @param userAgent the {@code User-Agent} to send, so that the request looks like the
     *                  sample's Java runtime and not like this tool
     */
    public static Result download(String url, String userAgent) {
        return download(url, userAgent, false);
    }

    /** As {@link #download(String, String)}; tests may allow this computer's own addresses. */
    static Result download(String url, String userAgent, boolean allowLocal) {
        List<String> command = new ArrayList<>();
        command.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        command.add("-Xmx256m");
        // A proxy and trust store set for this JVM are how this computer reaches the web.
        for (String property : List.of("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort",
                "http.nonProxyHosts", "javax.net.ssl.trustStore", "javax.net.ssl.trustStoreType")) {
            String value = System.getProperty(property);
            if (value != null) {
                command.add("-D" + property + "=" + value);
            }
        }
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(RemoteFetch.class.getName());
        if (url.length() > MAX_ADDRESS_CHARS) {
            return new Result(0, new byte[0], List.of(), "refused: an address longer than " + MAX_ADDRESS_CHARS + " characters");
        }
        Process helper = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            // Options for every JVM (JAVA_TOOL_OPTIONS) would be announced on the output.
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            helper = builder.start();
            Process running = helper;
            // The address is text the sample wrote. It goes to the helper on its input and never
            // on its command line: on Windows a quotation mark inside an argument can end the
            // argument, and what follows would be read as further arguments of the helper.
            try (DataOutputStream to = new DataOutputStream(helper.getOutputStream())) {
                to.writeUTF(url);
                to.writeUTF(userAgent.length() > 1000 ? userAgent.substring(0, 1000) : userAgent);
                to.writeBoolean(allowLocal);
            }
            Result[] read = new Result[1];
            Thread reader = new Thread(() -> read[0] = readResult(running.getInputStream()), "javabyte-fetch-reader");
            reader.setDaemon(true);
            reader.start();
            reader.join(TimeUnit.SECONDS.toMillis(TOTAL_SECONDS));
            if (read[0] == null) {
                return new Result(0, new byte[0], List.of(url), "failed: no answer within " + TOTAL_SECONDS + " seconds");
            }
            return read[0];
        } catch (IOException e) {
            return new Result(0, new byte[0], List.of(url), "failed: the download helper could not start: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(0, new byte[0], List.of(url), "failed: interrupted");
        } finally {
            if (helper != null) {
                helper.destroyForcibly();
            }
        }
    }

    /** Reads what {@link #main} wrote. Anything unexpected is a failure, never trusted further. */
    private static Result readResult(InputStream from) {
        try (DataInputStream in = new DataInputStream(from)) {
            int status = in.readInt();
            String error = in.readUTF();
            int count = in.readInt();
            if (count < 0 || count > MAX_REDIRECTS + 1) {
                throw new IOException("bad request count");
            }
            List<String> requests = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                requests.add(in.readUTF());
            }
            int size = in.readInt();
            if (size < 0 || size > MAX_BYTES) {
                throw new IOException("bad size");
            }
            byte[] body = in.readNBytes(size);
            if (body.length != size) {
                throw new IOException("short answer");
            }
            return new Result(status, body, requests, error.isEmpty() ? null : error);
        } catch (IOException e) {
            return new Result(0, new byte[0], List.of(), "failed: the download helper ended early");
        }
    }

    // ------------------------------------------------------------------ the helper process

    /**
     * The helper. It takes no arguments: it reads the address, the user agent and whether a test
     * allows this computer's own addresses from standard input, as {@link #download} writes
     * them. Writes one result to standard output in the form {@link #readResult} reads, and
     * nothing else.
     */
    public static void main(String[] args) throws IOException {
        // Taken before anything can print to it.
        DataOutputStream out = new DataOutputStream(new java.io.FileOutputStream(java.io.FileDescriptor.out));
        // A name keeps the addresses it was first found to have for as long as the helper lives.
        // The check of an address and the request that follows it then always see the same
        // answer, whatever this computer's settings for remembering names are and however
        // slowly the server answers: a name cannot be public when checked and private when
        // asked. Set before the first lookup, which is when the JVM reads it.
        java.security.Security.setProperty("networkaddress.cache.ttl", "-1");
        java.security.Security.setProperty("networkaddress.cache.stale.ttl", "0");
        String address;
        String userAgent;
        boolean allowLocal;
        try (DataInputStream in = new DataInputStream(new java.io.FileInputStream(java.io.FileDescriptor.in))) {
            address = in.readUTF();
            userAgent = in.readUTF();
            allowLocal = in.readBoolean();
        }
        Result result = fetch(address, userAgent, allowLocal);
        out.writeInt(result.status());
        out.writeUTF(result.error() == null ? "" : cut(result.error()));
        out.writeInt(result.requests().size());
        for (String request : result.requests()) {
            out.writeUTF(cut(request));
        }
        out.writeInt(result.body().length);
        out.write(result.body());
        out.flush();
        // A connection left open must not keep the helper alive.
        Runtime.getRuntime().halt(0);
    }

    /** writeUTF takes at most 65535 bytes; an address or message longer than this is cut. */
    private static String cut(String text) {
        return text.length() > 8000 ? text.substring(0, 8000) : text;
    }

    /** Makes the requests. Runs in the helper process (and directly in its unit test). */
    static Result fetch(String address, String userAgent, boolean allowLocal) {
        List<String> requests = new ArrayList<>();
        String next = address;
        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                URL url = new URI(next).toURL();
                String refusal = refusal(url, allowLocal);
                if (refusal != null) {
                    return new Result(0, new byte[0], requests, "refused: " + refusal + " (" + next + ")");
                }
                requests.add(next);
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(CONNECT_MILLIS);
                connection.setReadTimeout(READ_MILLIS);
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent", userAgent);
                int status = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (status >= 300 && status < 400 && status != 304 && location != null) {
                    connection.disconnect();
                    next = url.toURI().resolve(location).toString();
                    continue;
                }
                if (status >= 400) {
                    connection.disconnect();
                    return new Result(status, new byte[0], requests, null);
                }
                try (InputStream in = connection.getInputStream()) {
                    byte[] body = in.readNBytes(MAX_BYTES + 1);
                    if (body.length > MAX_BYTES) {
                        return new Result(status, new byte[0], requests, "failed: the answer is larger than " + MAX_BYTES + " bytes");
                    }
                    return new Result(status, body, requests, null);
                }
            }
            return new Result(0, new byte[0], requests, "failed: more than " + MAX_REDIRECTS + " redirects");
        } catch (UnknownHostException e) {
            return new Result(0, new byte[0], requests, "unknown-host: " + e.getMessage());
        } catch (Exception e) {
            return new Result(0, new byte[0], requests, "failed: " + e);
        }
    }

    /** Why an address is not asked, or null if it may be. */
    private static String refusal(URL url, boolean allowLocal) throws UnknownHostException {
        String protocol = url.getProtocol().toLowerCase(Locale.ROOT);
        if (!protocol.equals("http") && !protocol.equals("https")) {
            return "not a web address";
        }
        String host = url.getHost();
        if (host == null || host.isEmpty() || url.getUserInfo() != null) {
            return host == null || host.isEmpty() ? "no host" : "an address with a user name or password in it";
        }
        if (allowLocal) {
            return null;
        }
        try {
            // Every address the name has is checked: one private address among them is enough
            // to refuse. The JVM then connects to what it resolved here (the helper remembers
            // a lookup for as long as it lives, see main), so a name cannot change between
            // the check and the request.
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (isLocal(address)) {
                    return "the host is this computer or on a private network";
                }
            }
        } catch (UnknownHostException e) {
            // Behind a proxy the name may only be known to the proxy, which then makes the
            // request from where it is. Without one there is nothing to connect to, and no
            // request is made: a second lookup must not get a different answer.
            if (!viaProxy(url)) {
                throw e;
            }
        }
        return null;
    }

    private static boolean viaProxy(URL url) {
        try {
            ProxySelector selector = ProxySelector.getDefault();
            return selector != null && selector.select(url.toURI()).stream().anyMatch(p -> p.type() != Proxy.Type.DIRECT);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * True for an address on this computer or a network only this computer's surroundings
     * reach: loopback, private and link-local ranges, carrier-grade NAT, unique local IPv6,
     * the unspecified address, multicast and broadcast.
     */
    static boolean isLocal(InetAddress address) {
        if (address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int first = raw[0] & 0xFF;
            int second = raw[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (carrier-grade NAT), 192.0.0.0/24, 198.18.0.0/15, 240.0.0.0/4.
            return first == 0 || (first == 100 && second >= 64 && second <= 127) || (first == 192 && second == 0 && raw[2] == 0)
                    || (first == 198 && (second == 18 || second == 19)) || first >= 240;
        }
        // fc00::/7, unique local addresses.
        if ((raw[0] & 0xFE) == 0xFC) {
            return true;
        }
        // IPv6 addresses that stand for an IPv4 address: a gateway on the way turns them back
        // into it, so the IPv4 address inside is what is reached and what is checked.
        if (raw[0] == 0x20 && raw[1] == 0x02) {
            return isLocal(inner(raw, 2)); // 2002::/16, 6to4.
        }
        if (raw[0] == 0 && raw[1] == 0x64 && (raw[2] & 0xFF) == 0xFF && (raw[3] & 0xFF) == 0x9B) {
            // 64:ff9b::/96, NAT64; anything else under 64:ff9b::/32 (64:ff9b:1::/48 is NAT64
            // for local use) is refused.
            for (int i = 4; i < 12; i++) {
                if (raw[i] != 0) {
                    return true;
                }
            }
            return isLocal(inner(raw, 12));
        }
        if (raw[0] == 0x20 && raw[1] == 0x01 && raw[2] == 0 && raw[3] == 0) {
            return true; // 2001::/32, Teredo: a tunnel to an IPv4 host named inside it.
        }
        // ::/64: the old "IPv4-compatible" (::a.b.c.d) and translated (::ffff:0:a.b.c.d) forms.
        // No public address is here. (::ffff:a.b.c.d is an IPv4 address to the JVM, above.)
        for (int i = 0; i < 8; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return true;
    }

    /** The IPv4 address in four bytes of an IPv6 address. */
    private static InetAddress inner(byte[] raw, int from) {
        try {
            return InetAddress.getByAddress(java.util.Arrays.copyOfRange(raw, from, from + 4));
        } catch (UnknownHostException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
