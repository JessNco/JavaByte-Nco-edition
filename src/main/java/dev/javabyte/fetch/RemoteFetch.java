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
 * download to look around the analyst's own network; more than {@link #MAX_REDIRECTS}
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
        command.add(url);
        command.add(userAgent);
        if (allowLocal) {
            command.add("--allow-local");
        }
        Process helper = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            // Options for every JVM (JAVA_TOOL_OPTIONS) would be announced on the output.
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.redirectInput(ProcessBuilder.Redirect.from(new File(isWindows() ? "NUL" : "/dev/null")));
            helper = builder.start();
            Process running = helper;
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

    private static boolean isWindows() {
        return System.getProperty("os.name", "").startsWith("Windows");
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
     * The helper: {@code RemoteFetch <url> <user-agent> [--allow-local]}. Writes one result to
     * standard output in the form {@link #readResult} reads, and nothing else.
     */
    public static void main(String[] args) throws IOException {
        // Taken before anything can print to it.
        DataOutputStream out = new DataOutputStream(new java.io.FileOutputStream(java.io.FileDescriptor.out));
        Result result = fetch(args[0], args[1], args.length > 2 && args[2].equals("--allow-local"));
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
    private static String refusal(URL url, boolean allowLocal) {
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
            // to refuse. The JVM then connects to what it resolved here (lookups are cached
            // for 30 seconds), so a name cannot change between the check and the request.
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (isLocal(address)) {
                    return "the host is this computer or on a private network";
                }
            }
        } catch (UnknownHostException e) {
            // Behind a proxy the name may only be known to the proxy, which then makes the
            // request from where it is. Without one there is nothing to connect to.
            if (!viaProxy(url)) {
                return null; // The request itself fails with the unknown host, and is reported so.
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
        return (raw[0] & 0xFE) == 0xFC;
    }
}
