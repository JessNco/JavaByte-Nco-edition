package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;

/**
 * A {@code java.net.http.HttpClient} answered by the {@link NetworkSimulator}.
 *
 * <p>The real client starts a selector thread and opens sockets, so it is never created. This
 * one is handed out instead by the stubs for {@code HttpClient.newHttpClient()} and
 * {@code newBuilder()}. Requests, body publishers and body handlers stay the JDK's own objects:
 * they are data and in-memory streams. Only the exchange itself is replaced.
 *
 * <p>An exchange happens at once, on the calling thread, so {@code sendAsync} returns a future
 * that is already complete. HTTP/2 push and WebSocket are not simulated.
 */
public final class SimHttpClient extends HttpClient {

    /** Largest request body read from a publisher; one that supplies more is cut there. */
    private static final int MAX_REQUEST_BODY = 64 * 1024 * 1024;

    private final NetworkSimulator network;
    private final Builder settings;
    private boolean terminated;

    /** A client with the default settings, as {@code HttpClient.newHttpClient()} gives. */
    public SimHttpClient(NetworkSimulator network) {
        this(network, new Builder(network));
    }

    private SimHttpClient(NetworkSimulator network, Builder settings) {
        this.network = network;
        this.settings = settings;
    }

    @Override public Optional<CookieHandler> cookieHandler() { return Optional.ofNullable(settings.cookieHandler); }
    @Override public Optional<Duration> connectTimeout() { return Optional.ofNullable(settings.connectTimeout); }
    @Override public Redirect followRedirects() { return settings.redirect; }
    @Override public Optional<ProxySelector> proxy() { return Optional.ofNullable(settings.proxy); }
    @Override public SSLContext sslContext() { return settings.sslContext == null ? trustingContext() : settings.sslContext; }
    @Override public SSLParameters sslParameters() { return settings.sslParameters == null ? new SSLParameters() : settings.sslParameters; }
    @Override public Optional<Authenticator> authenticator() { return Optional.ofNullable(settings.authenticator); }
    @Override public Version version() { return settings.version; }
    @Override public Optional<Executor> executor() { return Optional.ofNullable(settings.executor); }

    @Override
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
        HttpRequest current = request;
        byte[] body = body(request);
        Response<T> previous = null;
        for (int hops = 0;; hops++) {
            Map<String, String> requestHeaders = new LinkedHashMap<>();
            current.headers().map().forEach((name, values) -> requestHeaders.put(name, String.join(", ", values)));
            NetworkSimulator.HttpResponse answer = network.http(current.method(), current.uri().toString(), requestHeaders, body,
                    settings.connectTimeout == null ? 0 : Math.max(1, settings.connectTimeout.toMillis()), true);

            Map<String, List<String>> fields = new LinkedHashMap<>();
            answer.headers().forEach((name, value) -> fields.put(name, List.of(value)));
            HttpHeaders headers = HttpHeaders.of(fields, (name, value) -> true);
            // Each hop is a request of its own through the simulator, so the report shows the
            // whole chain; the response the sample gets is the last one, with the others behind it.
            HttpRequest next = hops < MAX_REDIRECTS ? redirect(current, answer.status(), headers, body) : null;
            if (next == null) {
                return new Response<>(current, answer.status(), headers, read(handler, answer.status(), headers, answer.body()), previous);
            }
            previous = new Response<>(current, answer.status(), headers, null, previous);
            if (!next.method().equals(current.method())) {
                body = new byte[0];
            }
            current = next;
        }
    }

    /** The JDK's {@code jdk.httpclient.redirects.retrylimit} default. */
    private static final int MAX_REDIRECTS = 5;

    /**
     * The request a redirect leads to under this client's policy, or null when the response is
     * final. As the JDK's client: 301 and 302 turn POST into GET, 303 turns everything into
     * GET, 307 and 308 keep method and body; {@code NORMAL} does not go from https to http.
     */
    private HttpRequest redirect(HttpRequest request, int status, HttpHeaders headers, byte[] body) {
        if (settings.redirect == Redirect.NEVER || status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
            return null;
        }
        String location = headers.firstValue("Location").orElse(null);
        if (location == null) {
            return null;
        }
        URI target;
        try {
            target = request.uri().resolve(location);
        } catch (IllegalArgumentException unusable) {
            return null;
        }
        if (target.getScheme() == null || !target.getScheme().equalsIgnoreCase("http") && !target.getScheme().equalsIgnoreCase("https")
                || settings.redirect == Redirect.NORMAL && "https".equalsIgnoreCase(request.uri().getScheme())
                        && "http".equalsIgnoreCase(target.getScheme())) {
            return null;
        }
        String method = status == 303 || status != 307 && status != 308 && request.method().equals("POST") ? "GET" : request.method();
        boolean keepsBody = method.equals(request.method()) && body.length > 0;
        try {
            HttpRequest.Builder next = HttpRequest.newBuilder(target)
                    .method(method, keepsBody ? HttpRequest.BodyPublishers.ofByteArray(body) : HttpRequest.BodyPublishers.noBody());
            boolean sameServer = target.getHost() != null && target.getHost().equalsIgnoreCase(request.uri().getHost());
            request.headers().map().forEach((name, values) -> {
                if (sameServer || !name.equalsIgnoreCase("Authorization")) {
                    for (String value : values) {
                        try {
                            next.header(name, value);
                        } catch (IllegalArgumentException restricted) {
                            // a header the builder sets itself
                        }
                    }
                }
            });
            request.timeout().ifPresent(next::timeout);
            request.version().ifPresent(next::version);
            return next.build();
        } catch (IllegalArgumentException | IllegalStateException unusable) {
            return null;
        }
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return CompletableFuture.completedFuture(send(request, handler));
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
            HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
        return sendAsync(request, handler); // the simulated server never pushes
    }

    @Override
    public java.net.http.WebSocket.Builder newWebSocketBuilder() {
        throw new UnsupportedOperationException("WebSocket is not simulated");
    }

    // Lifecycle methods that HttpClient gained in Java 21. Declared without @Override so that
    // this class also compiles against Java 17, where they are simply extra methods.
    // No exchange is ever in flight, so a client that is shut down has terminated.
    public void close() { terminated = true; }
    public void shutdown() { terminated = true; }
    public void shutdownNow() { terminated = true; }
    public boolean isTerminated() { return terminated; }
    public boolean awaitTermination(Duration duration) { return terminated; }

    /**
     * What {@code sslContext()} answers when the sample set none: a real client never answers
     * null. The JDK's default context reads the machine's certificate store from disk, so this
     * one is built on the trust manager that accepts everything; it never makes a connection,
     * since every socket factory the sample can obtain is simulated.
     */
    private static SSLContext trustingContext() {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new javax.net.ssl.TrustManager[] {new SimTrustManagerFactory.AcceptAll()}, null);
            return context;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The bytes a request would send. The JDK's publishers (of a string, a byte array, an input
     * stream) hand everything over inside {@code request}, on this thread. A publisher that
     * delivers later, from a thread of its own, contributes only what had arrived by then.
     */
    private static byte[] body(HttpRequest request) {
        Optional<HttpRequest.BodyPublisher> publisher = request.bodyPublisher();
        if (publisher.isEmpty()) {
            return new byte[0];
        }
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        publisher.get().subscribe(new Flow.Subscriber<>() {
            private Flow.Subscription subscription;

            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                this.subscription = subscription;
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer part) {
                int room = MAX_REQUEST_BODY - collected.size();
                byte[] bytes = new byte[Math.min(part.remaining(), Math.max(room, 0))];
                part.get(bytes);
                collected.write(bytes, 0, bytes.length);
                if (room <= bytes.length) {
                    subscription.cancel(); // an endless stream must not exhaust memory
                }
            }

            @Override public void onError(Throwable failure) { }
            @Override public void onComplete() { }
        });
        return collected.toByteArray();
    }

    /** Feeds the simulated response body through the handler the sample chose and returns its result. */
    private static <T> T read(HttpResponse.BodyHandler<T> handler, int status, HttpHeaders headers, byte[] body) throws IOException {
        HttpResponse.BodySubscriber<T> subscriber = handler.apply(new Info(status, headers));
        subscriber.onSubscribe(new Flow.Subscription() {
            @Override public void request(long count) { }
            @Override public void cancel() { }
        });
        if (body.length > 0) {
            subscriber.onNext(List.of(ByteBuffer.wrap(body)));
        }
        subscriber.onComplete();
        CompletableFuture<T> result = subscriber.getBody().toCompletableFuture();
        if (!result.isDone()) {
            // The subscriber finishes its body on some other thread, which never runs here.
            // Waiting would block the run for ever.
            throw new UnsupportedOperationException("a response body handler that completes asynchronously is not simulated");
        }
        try {
            return result.join();
        } catch (CompletionException e) {
            throw new IOException(e.getCause() == null ? e : e.getCause());
        }
    }

    // ------------------------------------------------------------------ bodies kept in files
    //
    // The JDK's file variants of a body read and write the real disk, so they never run. The
    // ones below do the same work on the virtual disk: a download to a file is how a dropper
    // saves its payload with this client, and the report should show the file.

    /** {@code BodyPublishers.ofFile}: the virtual file's bytes, read when the request is built. */
    public static HttpRequest.BodyPublisher fileBody(VirtualFileSystem files, java.nio.file.Path path) throws java.io.FileNotFoundException {
        byte[] data = files.read(path.toString());
        if (data == null) {
            throw new java.io.FileNotFoundException(path + " not found");
        }
        return HttpRequest.BodyPublishers.ofByteArray(data);
    }

    /** {@code BodyHandlers.ofFile}: the response body becomes the virtual file {@code path}. */
    public static HttpResponse.BodyHandler<java.nio.file.Path> toFile(VirtualFileSystem files, java.nio.file.Path path) {
        java.util.Objects.requireNonNull(path);
        return info -> new FileSubscriber(files, path);
    }

    /**
     * {@code BodyHandlers.ofFileDownload}: a file in {@code directory} named by the response's
     * {@code Content-Disposition} header. As with the JDK's handler, a response without the
     * header, or naming anything but a plain file name, fails the exchange.
     */
    public static HttpResponse.BodyHandler<java.nio.file.Path> toDownload(VirtualFileSystem files, java.nio.file.Path directory) {
        java.util.Objects.requireNonNull(directory);
        return info -> {
            String disposition = info.headers().firstValue("Content-Disposition")
                    .orElseThrow(() -> new java.io.UncheckedIOException(new IOException("No Content-Disposition header")));
            java.util.regex.Matcher named = FILE_NAME.matcher(disposition);
            String name = named.find() ? (named.group(1) != null ? named.group(1) : named.group(2)).trim() : "";
            if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")) {
                throw new java.io.UncheckedIOException(new IOException("Illegal file name in header " + disposition));
            }
            return new FileSubscriber(files, directory.resolve(name));
        };
    }

    /** The {@code filename} parameter of a {@code Content-Disposition} header, quoted or bare. */
    private static final java.util.regex.Pattern FILE_NAME =
            java.util.regex.Pattern.compile("(?i)\\bfilename\\s*=\\s*(?:\"([^\"]*)\"|([^;]*))");

    /** Collects a response body and writes it to the virtual disk when it is complete. */
    public static final class FileSubscriber implements HttpResponse.BodySubscriber<java.nio.file.Path>, StandIn {
        private final VirtualFileSystem files;
        private final java.nio.file.Path path;
        private final ByteArrayOutputStream collected = new ByteArrayOutputStream();
        private final CompletableFuture<java.nio.file.Path> written = new CompletableFuture<>();

        /** A subscriber that writes to {@code path} on {@code files}; also what {@code BodySubscribers.ofFile} gives. */
        public FileSubscriber(VirtualFileSystem files, java.nio.file.Path path) {
            this.files = files;
            this.path = java.util.Objects.requireNonNull(path);
        }

        @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }

        @Override
        public void onNext(List<ByteBuffer> parts) {
            for (ByteBuffer part : parts) {
                files.checkBuffered((long) collected.size() + part.remaining()); // ends the run past limits.maxWrittenBytes
                byte[] bytes = new byte[part.remaining()];
                part.get(bytes);
                collected.write(bytes, 0, bytes.length);
            }
        }

        @Override public void onError(Throwable failure) { written.completeExceptionally(failure); }

        @Override
        public void onComplete() {
            files.write(path.toString(), collected.toByteArray());
            written.complete(path);
        }

        @Override public java.util.concurrent.CompletionStage<java.nio.file.Path> getBody() { return written; }
        @Override public String standsFor() { return "java/net/http/HttpResponse$BodySubscriber"; }
    }

    // The helper objects below implement JDK interfaces and have no JDK superclass. Each names
    // the interface it stands for, so that a sample asking for its class is told that and not
    // the name of an emulator class.

    private record Info(int statusCode, HttpHeaders headers) implements HttpResponse.ResponseInfo, StandIn {
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public String standsFor() { return "java/net/http/HttpResponse$ResponseInfo"; }
    }

    /** The simulated response. HTTP/1.1 and no TLS session, since no connection existed. */
    public static final class Response<T> implements HttpResponse<T>, StandIn {
        private final HttpRequest request;
        private final int status;
        private final HttpHeaders headers;
        private final T body;
        /** The redirect response that led to this one, or null. */
        private final Response<T> previous;

        Response(HttpRequest request, int status, HttpHeaders headers, T body, Response<T> previous) {
            this.request = request;
            this.status = status;
            this.headers = headers;
            this.body = body;
            this.previous = previous;
        }

        @Override public int statusCode() { return status; }
        @Override public HttpRequest request() { return request; }
        @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.ofNullable(previous); }
        @Override public HttpHeaders headers() { return headers; }
        @Override public T body() { return body; }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request.uri(); }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public String toString() { return '(' + request.method() + ' ' + request.uri() + ") " + status; }
        @Override public String standsFor() { return "java/net/http/HttpResponse"; }
    }

    /** Collects the settings a sample gives {@code HttpClient.newBuilder()}. They are kept so the client can report them back; none changes the simulation. */
    public static final class Builder implements HttpClient.Builder, StandIn {
        private final NetworkSimulator network;
        private CookieHandler cookieHandler;
        private Duration connectTimeout;
        private Redirect redirect = Redirect.NEVER;
        private ProxySelector proxy;
        private SSLContext sslContext;
        private SSLParameters sslParameters;
        private Authenticator authenticator;
        private Version version = Version.HTTP_2;
        private Executor executor;

        /** An empty set of settings for a client answered by {@code network}. */
        public Builder(NetworkSimulator network) {
            this.network = network;
        }

        @Override public Builder cookieHandler(CookieHandler handler) { this.cookieHandler = handler; return this; }
        @Override public Builder connectTimeout(Duration duration) { this.connectTimeout = duration; return this; }
        @Override public Builder sslContext(SSLContext context) { this.sslContext = context; return this; }
        @Override public Builder sslParameters(SSLParameters parameters) { this.sslParameters = parameters; return this; }
        @Override public Builder executor(Executor executor) { this.executor = executor; return this; }
        @Override public Builder followRedirects(Redirect policy) { this.redirect = policy; return this; }
        @Override public Builder version(Version version) { this.version = version; return this; }
        @Override public Builder priority(int priority) { return this; }
        @Override public Builder proxy(ProxySelector selector) { this.proxy = selector; return this; }
        @Override public Builder authenticator(Authenticator authenticator) { this.authenticator = authenticator; return this; }
        // Added to the interface in Java 20; no @Override so that this compiles against Java 17.
        public Builder localAddress(java.net.InetAddress address) { return this; }
        @Override public HttpClient build() { return new SimHttpClient(network, this); }
        @Override public String standsFor() { return "java/net/http/HttpClient$Builder"; }
    }
}
