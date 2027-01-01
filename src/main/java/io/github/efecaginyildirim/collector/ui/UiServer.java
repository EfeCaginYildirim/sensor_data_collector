package io.github.efecaginyildirim.collector.ui;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.window.AppWindow;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The local web server of the desktop app, built on the JDK's HTTP server: the static UI files and
 * the JSON API, whose endpoints are in {@link UiApi}.
 *
 * <h2>Security model</h2>
 * The server is only meant for the person who launched it, so it defends against other local
 * processes and against web pages open in the same browser:
 * <ul>
 *   <li>binds to {@code 127.0.0.1} only;</li>
 *   <li>the link that the app opens carries a random 256-bit token, which is exchanged for an
 *       {@code HttpOnly}, {@code SameSite=Strict} session cookie, and redirects to a clean URL;
 *       every API call requires that cookie. A link works only once, because a browser gets it as
 *       an argument, which other users of the computer can see. If one of them is quicker than the
 *       browser, the page says that it is not signed in;</li>
 *   <li>requests whose {@code Host} header is not this server are refused (DNS rebinding);</li>
 *   <li>state-changing requests must be JSON and, when an {@code Origin} is sent, same-origin —
 *       a cross-site form cannot produce such a request without a CORS preflight, which this
 *       server never grants;</li>
 *   <li>a strict Content-Security-Policy allows only the app's own scripts and styles.</li>
 * </ul>
 */
public final class UiServer implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(UiServer.class.getName());
    static final String COOKIE = "sdc_session";
    private static final Map<String, String> CONTENT_TYPES = Map.of(
        "html", "text/html; charset=utf-8", "css", "text/css; charset=utf-8",
        "js", "text/javascript; charset=utf-8", "woff2", "font/woff2", "svg", "image/svg+xml", "png", "image/png",
        "ico", "image/x-icon");
    static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
        + "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";

    private final HttpServer server;
    private final CollectorService service;
    private final ExecutorService executor;
    private final UiApi api;
    private final String session = randomToken();
    private final Set<String> unusedLinks = ConcurrentHashMap.newKeySet();

    private UiServer(HttpServer server, CollectorService service, Optional<UpdateCheck> updates, Runnable onShutdownRequest,
                     Optional<AppWindow> window) {
        this.server = server;
        this.service = service;
        this.api = new UiApi(service, updates, onShutdownRequest, window, this::newLinkToken);
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    /**
     * Starts the server on the loopback interface.
     *
     * @param service           backend
     * @param updates           the look for new versions; empty if the app does not know its own
     * @param port              TCP port, {@code 0} for any free port
     * @param onShutdownRequest called (on a separate thread) when the UI asks the app to quit
     * @param window            the native window that shows the UI; empty when it runs in a browser
     * @return the running server
     * @throws IOException if the port cannot be bound
     */
    public static UiServer start(CollectorService service, Optional<UpdateCheck> updates, int port, Runnable onShutdownRequest,
                                 Optional<AppWindow> window) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        UiServer ui = new UiServer(http, Objects.requireNonNull(service), Objects.requireNonNull(updates),
            Objects.requireNonNull(onShutdownRequest), Objects.requireNonNull(window));
        http.start();
        return ui;
    }

    /** @return the server's base URI, e.g. {@code http://127.0.0.1:53817/} */
    public URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    /** @return a new link that signs the window or a browser in; it works only once */
    public URI newLink() {
        return withToken(baseUri(), newLinkToken());
    }

    /** @return the address with the secret of the session, for {@link SingleInstance#publish}; not for a browser */
    public URI sessionUri() {
        return withToken(baseUri(), session);
    }

    static URI withToken(URI address, String token) {
        return address.resolve("/?token=" + token);
    }

    private String newLinkToken() {
        String token = randomToken();
        unusedLinks.add(token);
        return token;
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Stops answering. Requests in progress get two seconds to finish; after that they are
     * interrupted, so that a connection test against a silent host cannot keep the app from closing.
     */
    @Override
    public void close() {
        server.stop(0);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    // ─── Request pipeline ────────────────────────────────────────────────────────

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            try {
                checkHost(ex);
                String path = ex.getRequestURI().getPath();
                if (path.startsWith("/api/")) {
                    handleApi(ex, path);
                } else {
                    handleStatic(ex, path);
                }
            } catch (HttpError e) {
                Http.sendError(ex, e.status, e.getMessage());
            } catch (IllegalArgumentException e) {
                Http.sendError(ex, 400, e.getMessage());
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.ERROR, "request failed: " + ex.getRequestURI(), e);
                Http.sendError(ex, 500, e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
    }

    private void checkHost(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        int port = server.getAddress().getPort();
        if (host == null || !(host.equalsIgnoreCase("127.0.0.1:" + port) || host.equalsIgnoreCase("localhost:" + port))) {
            throw new HttpError(403, "forbidden host");
        }
    }

    private void handleStatic(HttpExchange ex, String path) throws IOException {
        if (!ex.getRequestMethod().equals("GET")) {
            throw new HttpError(405, "method not allowed");
        }
        if (path.equals("/")) {
            Optional<String> token = Http.queryParam(ex, "token");
            if (token.isPresent()) {
                if (unusedLinks.remove(token.get())) {
                    ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + session + "; Path=/; HttpOnly; SameSite=Strict");
                }
                ex.getResponseHeaders().set("Location", "/"); // where the page says what to do if there is no session
                ex.sendResponseHeaders(303, -1);
                return;
            }
            path = "/index.html";
        }
        if (path.contains("..") || !path.matches("^/[a-zA-Z0-9_./-]+$")) {
            throw new HttpError(404, "not found");
        }
        String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String type = CONTENT_TYPES.get(extension);
        byte[] body;
        try (InputStream in = UiServer.class.getResourceAsStream("/ui" + path)) {
            if (type == null || in == null) {
                throw new HttpError(404, "not found");
            }
            body = in.readAllBytes();
        }
        if (path.equals("/dark.css")) {
            body = darkStyles(new String(body, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
        }
        if (extension.equals("html")) {
            ex.getResponseHeaders().set("Content-Security-Policy", CSP);
        }
        Http.send(ex, 200, type, body);
    }

    /** Decided here and not by the page, which would first show up in the wrong colours. */
    private String darkStyles(String css) {
        return switch (service.colors()) {
            case "dark" -> css;
            case "light" -> "";
            default -> "@media (prefers-color-scheme: dark) {\n" + css + "}\n";
        };
    }

    private void handleApi(HttpExchange ex, String path) throws IOException {
        if (!hasSession(ex)) {
            throw new HttpError(401, "not signed in - open the app from its launcher");
        }
        if (!ex.getRequestMethod().equals("GET")) {
            checkStateChangingRequest(ex);
        }
        api.handle(ex, path);
    }

    private boolean hasSession(HttpExchange ex) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return false;
        }
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String p = part.strip();
                if (p.startsWith(COOKIE + "=") && constantTimeEquals(p.substring(COOKIE.length() + 1), session)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void checkStateChangingRequest(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        int port = server.getAddress().getPort();
        if (origin != null && !(origin.equalsIgnoreCase("http://127.0.0.1:" + port) || origin.equalsIgnoreCase("http://localhost:" + port))) {
            throw new HttpError(403, "cross-origin request rejected");
        }
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
            throw new HttpError(415, "Content-Type must be application/json");
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
