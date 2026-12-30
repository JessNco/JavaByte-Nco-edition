package dev.javabyte.env;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.net.ssl.HttpsURLConnection;

/**
 * An HTTPS connection answered by the {@link NetworkSimulator}.
 *
 * <p>It extends {@code HttpsURLConnection} (itself an {@code HttpURLConnection}), so guest casts
 * to either type succeed. On a real JVM only an {@code https:} URL gives an
 * {@code HttpsURLConnection}, and a sample can tell the difference with {@code instanceof}. So
 * {@link #open} gives a {@link Plain} connection, which is only an {@code HttpURLConnection}, for
 * {@code http:}. Both share one {@link Exchange}, so they behave the same in every other way.
 */
public final class SimHttpConnection extends HttpsURLConnection {

    private final Exchange exchange;

    /**
     * An HTTPS connection, whatever the URL's scheme. Prefer {@link #open}, which picks the
     * connection type a real JVM would.
     */
    public SimHttpConnection(URL url, NetworkSimulator network) {
        super(url);
        setInstanceFollowRedirects(network.followRedirects);
        // The JDK's connected flag is set by connect() or the exchange, whichever comes first.
        this.exchange = new Exchange(url, network, this::getConnectTimeout, () -> connected = true, new Redirected() {
            @Override public boolean follows() { return getInstanceFollowRedirects() && !streams(); }
            @Override public void moved(URL to, String newMethod) { SimHttpConnection.this.url = to; method = newMethod; }
        });
    }

    /** Whether the sample chose a streaming mode, in which the body goes out as it is written and cannot be sent again. */
    private boolean streams() {
        return fixedContentLengthLong >= 0 || fixedContentLength >= 0 || chunkLength > 0;
    }

    /**
     * The connection a real JVM returns for this URL: {@link Plain} for {@code http:}, and this
     * class (an {@code HttpsURLConnection}) for anything else, which in practice is {@code https:}.
     */
    public static HttpURLConnection open(URL url, NetworkSimulator network) {
        return "http".equalsIgnoreCase(url.getProtocol()) ? new Plain(url, network) : new SimHttpConnection(url, network);
    }

    /** Opens the connection without sending; asking for the output stream does this too, as on a real JVM. */
    private void open() throws IOException {
        exchange.connect(() -> method, this::streams);
    }

    /** Request headers are fixed once the connection is open; a real JVM refuses with these words. */
    private void requireNotConnected() {
        if (connected) {
            throw new IllegalStateException("Already connected");
        }
    }

    @Override public void connect() throws IOException { open(); }
    @Override public void disconnect() { }
    @Override public boolean usingProxy() { return false; }
    @Override public OutputStream getOutputStream() throws IOException { open(); return exchange.requestBody; }
    @Override public void setRequestProperty(String key, String value) { requireNotConnected(); exchange.setRequestProperty(key, value); }
    @Override public void addRequestProperty(String key, String value) { requireNotConnected(); exchange.addRequestProperty(key, value); }
    @Override public String getRequestProperty(String key) { return exchange.requestHeaders.get(key); }
    @Override public Map<String, List<String>> getRequestProperties() { return exchange.requestProperties(); }
    @Override public InputStream getInputStream() throws IOException { return exchange.inputStream(method); }
    @Override public InputStream getErrorStream() { return exchange.errorStream(); }
    @Override public int getResponseCode() throws IOException { return exchange.response(method).status(); }
    @Override public String getResponseMessage() throws IOException { return exchange.responseMessage(method); }
    @Override public String getHeaderField(String name) { return exchange.headerField(method, name); }
    @Override public Map<String, List<String>> getHeaderFields() { return exchange.headerFields(method); }
    @Override public String getHeaderFieldKey(int n) { return exchange.headerFieldKey(method, n); }
    @Override public String getHeaderField(int n) { return exchange.headerField(method, n); }
    @Override public int getContentLength() { return exchange.contentLength(method); }
    @Override public long getContentLengthLong() { return getContentLength(); }

    // TLS details: plausible constants, since no handshake takes place.
    @Override public String getCipherSuite() { return "TLS_AES_128_GCM_SHA256"; }
    @Override public Certificate[] getLocalCertificates() { return null; }
    @Override public Certificate[] getServerCertificates() { return new Certificate[0]; }

    /**
     * A plain {@code http:} connection. It is an {@code HttpURLConnection} but not an
     * {@code HttpsURLConnection}, as on a real JVM, and has no TLS methods.
     */
    public static final class Plain extends HttpURLConnection {

        private final Exchange exchange;

        /** A plain HTTP connection; {@link SimHttpConnection#open} chooses it for {@code http:} URLs. */
        public Plain(URL url, NetworkSimulator network) {
            super(url);
            setInstanceFollowRedirects(network.followRedirects);
            // The JDK's connected flag is set by connect() or the exchange, whichever comes first.
            this.exchange = new Exchange(url, network, this::getConnectTimeout, () -> connected = true, new Redirected() {
                @Override public boolean follows() { return getInstanceFollowRedirects() && !streams(); }
                @Override public void moved(URL to, String newMethod) { Plain.this.url = to; method = newMethod; }
            });
        }

        private boolean streams() {
            return fixedContentLengthLong >= 0 || fixedContentLength >= 0 || chunkLength > 0;
        }

        /** Opens the connection without sending; asking for the output stream does this too, as on a real JVM. */
        private void open() throws IOException {
            exchange.connect(() -> method, this::streams);
        }

        /** Request headers are fixed once the connection is open; a real JVM refuses with these words. */
        private void requireNotConnected() {
            if (connected) {
                throw new IllegalStateException("Already connected");
            }
        }

        @Override public void connect() throws IOException { open(); }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public OutputStream getOutputStream() throws IOException { open(); return exchange.requestBody; }
        @Override public void setRequestProperty(String key, String value) { requireNotConnected(); exchange.setRequestProperty(key, value); }
        @Override public void addRequestProperty(String key, String value) { requireNotConnected(); exchange.addRequestProperty(key, value); }
        @Override public String getRequestProperty(String key) { return exchange.requestHeaders.get(key); }
        @Override public Map<String, List<String>> getRequestProperties() { return exchange.requestProperties(); }
        @Override public InputStream getInputStream() throws IOException { return exchange.inputStream(method); }
        @Override public InputStream getErrorStream() { return exchange.errorStream(); }
        @Override public int getResponseCode() throws IOException { return exchange.response(method).status(); }
        @Override public String getResponseMessage() throws IOException { return exchange.responseMessage(method); }
        @Override public String getHeaderField(String name) { return exchange.headerField(method, name); }
        @Override public Map<String, List<String>> getHeaderFields() { return exchange.headerFields(method); }
        @Override public String getHeaderFieldKey(int n) { return exchange.headerFieldKey(method, n); }
        @Override public String getHeaderField(int n) { return exchange.headerField(method, n); }
        @Override public int getContentLength() { return exchange.contentLength(method); }
        @Override public long getContentLengthLong() { return getContentLength(); }
    }

    /** What an exchange asks of, and tells, the connection it belongs to when a response redirects. */
    private interface Redirected {
        /** Whether the connection follows redirects: the sample's setting, and never in a streaming mode. */
        boolean follows();

        /** The connection now stands for this URL and method, as {@code getURL()} and {@code getRequestMethod()} then say. */
        void moved(URL to, String newMethod);
    }

    /**
     * The request the guest builds and the simulated response, shared by both connection types.
     * Each method takes the connection's current request method, which lives in the JDK
     * superclass.
     */
    private static final class Exchange {
        /** The URL the next request goes to: the connection's own, then each redirect's target. */
        private URL url;
        private final Redirected redirected;
        private final NetworkSimulator network;
        private final ByteArrayOutputStream requestBody = new ByteArrayOutputStream();
        private final Map<String, String> requestHeaders = new LinkedHashMap<>();
        private final Runnable onConnected;
        /** The connection's connect timeout in milliseconds, 0 for none; it lives in the JDK superclass. */
        private final java.util.function.IntSupplier connectTimeout;
        private NetworkSimulator.HttpResponse response;
        /** True once {@code connect()} has succeeded on its own, before any exchange. */
        private boolean opened;

        /** @param onConnected run once the exchange has happened, to set the connection's state */
        Exchange(URL url, NetworkSimulator network, java.util.function.IntSupplier connectTimeout, Runnable onConnected,
                Redirected redirected) {
            this.connectTimeout = connectTimeout;
            this.url = url;
            this.redirected = redirected;
            this.network = network;
            this.onConnected = onConnected;
        }

        /**
         * Opens the connection without sending anything, as the real class does: a body written
         * after {@code connect()} still belongs to the request, which goes out when the
         * response is asked for. Fails here where a real connect would.
         *
         * @param method    the request method at the time it is asked for
         * @param streaming whether the guest chose a streaming mode, in which a real connection
         *                  sends the body as it is written
         */
        void connect(Supplier<String> method, BooleanSupplier streaming) throws IOException {
            if (response != null || opened) {
                return;
            }
            network.httpConnect(method.get(), url.toString(), connectTimeout.getAsInt());
            opened = true;
            onConnected.run();
            // If no response is ever asked for, the end of the run still shows what was built.
            network.atEnd(() -> {
                if (response == null) {
                    network.httpUnfinished(effective(method.get()), url.toString(), requestHeaders, requestBody.toByteArray(),
                            streaming.getAsBoolean());
                }
            });
        }

        /** A real connection silently turns GET into POST once a body has been written. */
        private String effective(String method) {
            return requestBody.size() > 0 && "GET".equals(method) ? "POST" : method;
        }

        /** The exchange happens lazily, on the first call that needs the response, as with the real class. */
        NetworkSimulator.HttpResponse response(String method) throws IOException {
            if (response == null) {
                String sent = effective(method);
                byte[] body = requestBody.toByteArray();
                Map<String, String> headers = requestHeaders;
                response = network.http(sent, url.toString(), headers, body, connectTimeout.getAsInt(), false);
                // Each hop is a request of its own through the simulator, so the report shows
                // the whole chain and a rule can answer any step of it.
                for (int hops = 0; hops < MAX_REDIRECTS && redirected.follows(); hops++) {
                    URL target = redirectTarget(response);
                    if (target == null) {
                        break;
                    }
                    if (sent.equals("POST") && response.status() != 307) {
                        sent = "GET"; // as the JDK does, unless http.strictPostRedirect is set
                        body = new byte[0];
                    }
                    if (!target.getHost().equalsIgnoreCase(url.getHost())) {
                        headers = new LinkedHashMap<>(headers);
                        headers.keySet().removeIf(name -> name.equalsIgnoreCase("Authorization")); // not for another server
                    }
                    url = target;
                    redirected.moved(target, sent);
                    response = network.http(sent, target.toString(), headers, body, connectTimeout.getAsInt(), false);
                }
                onConnected.run();
            }
            return response;
        }

        /** The JDK's {@code http.maxRedirects} default. */
        private static final int MAX_REDIRECTS = 20;

        /**
         * Where a response sends the client, as the JDK's connection decides it: a status from
         * 300 to 307 other than 304, 305 and 306, with a Location of the same protocol. Null
         * for anything else, including 308, which this client does not follow.
         */
        private URL redirectTarget(NetworkSimulator.HttpResponse answer) {
            int status = answer.status();
            if (status < 300 || status > 307 || status == 304 || status == 305 || status == 306) {
                return null;
            }
            String location = null;
            for (Map.Entry<String, String> header : answer.headers().entrySet()) {
                if (header.getKey().equalsIgnoreCase("Location")) {
                    location = header.getValue();
                }
            }
            if (location == null) {
                return null;
            }
            try {
                URL target;
                try {
                    target = new URL(location);
                } catch (java.net.MalformedURLException relative) {
                    target = new URL(url, location);
                }
                return url.getProtocol().equalsIgnoreCase(target.getProtocol()) ? target : null;
            } catch (java.net.MalformedURLException unusable) {
                return null;
            }
        }

        void setRequestProperty(String key, String value) {
            requestHeaders.put(key, value);
        }

        void addRequestProperty(String key, String value) {
            requestHeaders.merge(key, value, (a, b) -> a + ", " + b);
        }

        Map<String, List<String>> requestProperties() {
            Map<String, List<String>> properties = new LinkedHashMap<>();
            requestHeaders.forEach((key, value) -> properties.put(key, List.of(value)));
            return properties;
        }

        InputStream inputStream(String method) throws IOException {
            NetworkSimulator.HttpResponse r = response(method);
            if (r.status() == 404 || r.status() == 410) {
                throw new FileNotFoundException(url.toString());
            }
            if (r.status() >= 400) {
                throw new IOException("Server returned HTTP response code: " + r.status() + " for URL: " + url);
            }
            return new ByteArrayInputStream(r.body());
        }

        InputStream errorStream() {
            return response != null && response.status() >= 400 ? new ByteArrayInputStream(response.body()) : null;
        }

        String responseMessage(String method) throws IOException {
            int status = response(method).status();
            return status == 200 ? "OK" : "Status " + status;
        }

        private Map<String, String> responseHeaders(String method) {
            try {
                return response(method).headers();
            } catch (IOException e) {
                return Map.of();
            }
        }

        String headerField(String method, String name) {
            for (Map.Entry<String, String> header : responseHeaders(method).entrySet()) {
                if (header.getKey().equalsIgnoreCase(name)) {
                    return header.getValue();
                }
            }
            return null;
        }

        Map<String, List<String>> headerFields(String method) {
            Map<String, List<String>> fields = new LinkedHashMap<>();
            responseHeaders(method).forEach((key, value) -> fields.put(key, List.of(value)));
            return fields;
        }

        String headerFieldKey(String method, int n) {
            List<String> keys = new ArrayList<>(responseHeaders(method).keySet());
            return n >= 1 && n <= keys.size() ? keys.get(n - 1) : null;
        }

        String headerField(String method, int n) {
            if (n == 0) {
                return "HTTP/1.1 " + (response == null ? 200 : response.status());
            }
            List<String> values = new ArrayList<>(responseHeaders(method).values());
            return n >= 1 && n <= values.size() ? values.get(n - 1) : null;
        }

        int contentLength(String method) {
            responseHeaders(method); // performs the exchange if it has not happened yet
            return response == null ? -1 : response.body().length;
        }
    }
}
