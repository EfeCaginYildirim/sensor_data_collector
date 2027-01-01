package io.github.efecaginyildirim.collector.update;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/** The question to GitHub, which a server on this computer answers here. */
@Timeout(30)
class GitHubReleasesTest {

    /** Shortened, but otherwise as GitHub sends it. */
    private static final String ANSWER = """
        {"url": "https://api.github.com/repos/o/r/releases/1", "html_url": "https://evil.example/", "tag_name": "v2.4.0",
         "name": "Sensor Data Collector 2.4.0", "draft": false, "prerelease": false, "body": "### Added\\n\\n- <b>Much</b>"}""";
    private static final Duration PATIENCE = Duration.ofSeconds(20);

    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void asksForTheLatestReleaseAndTellsNothingAboutTheUser() throws Exception {
        CompletableFuture<String> line = new CompletableFuture<>();
        CompletableFuture<Map<String, List<String>>> headers = new CompletableFuture<>();
        server.createContext("/", ex -> {
            line.complete(ex.getRequestMethod() + " " + ex.getRequestURI());
            headers.complete(Map.copyOf(ex.getRequestHeaders()));
            send(ex, 200, ANSWER);
        });

        assertEquals("2.4.0", ask(PATIENCE).toString());

        assertEquals("GET /releases/latest", line.get());
        assertEquals(Map.of("Host", List.of(address().getAuthority()), "User-agent", List.of("Sensor-Data-Collector"),
            "Accept", List.of("application/vnd.github+json")), headers.get(), "no version, no system, no cookie, no id");
    }

    @Test
    void aProjectThatHasMovedIsStillFound() throws Exception {
        server.createContext("/releases/latest", ex -> {
            ex.getResponseHeaders().set("Location", "/repositories/1/releases/latest");
            send(ex, 301, "{\"message\": \"Moved Permanently\"}");
        });
        server.createContext("/repositories/1/releases/latest", ex -> send(ex, 200, ANSWER));

        assertEquals("2.4.0", ask(PATIENCE).toString());
    }

    @ParameterizedTest
    @CsvSource({"403, API rate limit exceeded", "404, Not Found", "429, Too Many Requests", "500, Oops", "204, ''"})
    void withoutAReleaseInTheAnswerThereIsNone(int status, String message) {
        server.createContext("/", ex -> send(ex, status, message));

        IOException e = assertThrows(IOException.class, () -> ask(PATIENCE));

        assertEquals("the answer is HTTP " + status, e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>Sign in to this network</html>", "[]", "{}", "{\"tag_name\": null}", "{\"tag_name\": {}}",
        "{\"tag_name\": \"nightly\"}", "{\"tag_name\": \"v2.4.0<script>\"}", "{\"tag_name\": \"v2.4.0\""})
    void anAnswerThatNamesNoVersionIsAFailure(String body) {
        server.createContext("/", ex -> send(ex, 200, body));

        IOException e = assertThrows(IOException.class, () -> ask(PATIENCE));

        assertTrue(List.of("the answer is not JSON", "the answer does not name a version").contains(e.getMessage()),
            "what comes from outside does not get into the log: " + e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SECRET nonsense\r\n\r\n", "HTTP/1.1 302 Found\r\nLocation: http://x/SECRET text\r\n\r\n",
        "HTTP/1.1 200 OK\r\nContent-Length: SECRET\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 99\r\n\r\nSECRET"})
    void theReasonForAFailureDoesNotRepeatTheAnswer(String answer) throws Exception {
        try (ServerSocket broken = new ServerSocket(0)) {
            Thread.startVirtualThread(() -> {
                try (Socket connection = broken.accept()) {
                    connection.getInputStream().read(new byte[10_000]);
                    connection.getOutputStream().write(answer.getBytes(StandardCharsets.US_ASCII));
                } catch (IOException e) {
                    // expected: the other side goes away
                }
            });
            GitHubReleases github = new GitHubReleases(URI.create("http://127.0.0.1:" + broken.getLocalPort()), PATIENCE);

            IOException e = assertThrows(IOException.class, github::latest);

            assertTrue(e.getMessage().matches("the answer is incomplete|no answer, because of \\w+Exception"), e.getMessage());
        }
    }

    @Test
    void aStrangeEncodingIsNotJsonEither() {
        byte[] utf32 = {0, 0, 0, '{', 0, 0x11, 0, 0}; // the second character does not exist
        server.createContext("/", ex -> {
            try (ex) {
                ex.sendResponseHeaders(200, utf32.length);
                ex.getResponseBody().write(utf32);
            }
        });

        IOException e = assertThrows(IOException.class, () -> ask(PATIENCE));

        assertEquals("the answer is not JSON", e.getMessage());
    }

    @Test
    void onlyTheBeginningOfAnEndlessAnswerIsRead() {
        CountDownLatch gone = new CountDownLatch(1);
        server.createContext("/", ex -> sendWithoutEnd(ex, " ".repeat(100_000), Duration.ZERO, gone));

        IOException e = assertThrows(IOException.class, () -> ask(PATIENCE));

        assertEquals("the answer does not name a version", e.getMessage(), "it stops long before the time is up");
        assertDoesNotThrow(() -> gone.await(), "the connection is closed");
    }

    @Test
    void anAnswerThatIsTooSlowIsGivenUp() {
        CountDownLatch gone = new CountDownLatch(1);
        server.createContext("/", ex -> sendWithoutEnd(ex, " ", Duration.ofMillis(10), gone));

        IOException e = assertThrows(IOException.class, () -> ask(Duration.ofMillis(300)));

        assertTrue(e.getMessage().contains("no complete answer"), e.getMessage());
        assertDoesNotThrow(() -> gone.await(), "the connection is closed");
    }

    @Test
    void withoutANetworkThereIsNoAnswer() {
        server.stop(0);

        IOException e = assertThrows(IOException.class, () -> ask(PATIENCE));

        assertEquals("no answer, because of ConnectException", e.getMessage());
    }

    @Test
    void closingTheAppDoesNotHaveToWaitForTheAnswer() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch gone = new CountDownLatch(1);
        server.createContext("/", ex -> {
            asked.countDown();
            sendWithoutEnd(ex, " ", Duration.ofMillis(10), gone);
        });
        CompletableFuture<Throwable> end = new CompletableFuture<>();
        Thread asking = Thread.ofPlatform().start(() -> end.complete(assertThrows(Throwable.class, () -> ask(PATIENCE))));
        asked.await();

        asking.interrupt();

        assertInstanceOf(InterruptedException.class, end.get());
        gone.await();
    }

    private Version ask(Duration patience) throws IOException, InterruptedException {
        return new GitHubReleases(address().resolve("/releases/latest"), patience).latest();
    }

    private URI address() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static void send(HttpExchange ex, int status, String text) throws IOException {
        try (ex) {
            byte[] body = text.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            ex.getResponseBody().write(body);
        }
    }

    /** Sends the same text again and again until the other side is gone. */
    private static void sendWithoutEnd(HttpExchange ex, String text, Duration pause, CountDownLatch gone) throws IOException {
        ex.sendResponseHeaders(200, 0);
        try (ex; OutputStream body = ex.getResponseBody()) {
            while (true) {
                body.write(text.getBytes(StandardCharsets.UTF_8));
                body.flush();
                Thread.sleep(pause);
            }
        } catch (IOException | InterruptedException e) {
            gone.countDown();
        }
    }
}
