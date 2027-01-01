package io.github.efecaginyildirim.collector.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.efecaginyildirim.collector.window.Background;
import io.github.efecaginyildirim.collector.window.FakeWindow;
import io.github.efecaginyildirim.collector.window.WindowToolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** What the UI and a second launch can ask of the app's window, over HTTP. */
class WindowApiTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Clock CLOCK = Clock.fixed(Instant.parse("2025-06-01T10:00:00Z"), ZoneOffset.UTC);
    static final String EXPORT = "{\"spec\":{\"monitorIds\":[1001],\"features\":[\"VRMSX\"],\"sampling\":\"daily\"},"
        + "\"format\":{\"separator\":\"comma\",\"decimal\":\".\"}}";

    @TempDir
    Path dir;
    final FakeWindow window = new FakeWindow();
    final HttpClient http = HttpClient.newHttpClient();
    CollectorService service;
    UiServer server;

    @BeforeEach
    void start() throws Exception {
        service = new CollectorService(dir.resolve("app"), CLOCK);
        server = UiServer.start(service, Optional.empty(), 0, () -> { }, Optional.of(window));
    }

    @AfterEach
    void stop() {
        server.close();
        service.close();
    }

    @Test
    void theStatusTellsThePageWhetherItRunsInAWindow() throws Exception {
        assertTrue(json(send(server, "GET", "/api/status", null)).get("window").asBoolean());
        try (UiServer inBrowser = UiServer.start(service, Optional.empty(), 0, () -> { }, Optional.empty())) {
            assertFalse(json(send(inBrowser, "GET", "/api/status", null)).get("window").asBoolean());
        }
    }

    @Test
    void aSecondLaunchCanBringTheWindowToTheFront() throws Exception {
        assertEquals(new RunningInstance.Shown(), RunningInstance.showWindow(server.sessionUri(), "dev"));
        assertEquals(1, window.broughtToFront.get());
    }

    @Test
    void onlyAnotherVersionEndsTheOneInTheBackground() throws Exception {
        window.open(new BackgroundHost());
        assertEquals(new RunningInstance.Shown(), RunningInstance.showWindow(server.sessionUri(), "9.9 beta"),
            "the user is working with this window");

        window.pressCloseButton();
        assertEquals(new RunningInstance.Shown(), RunningInstance.showWindow(server.sessionUri(), "dev"));
        assertFalse(window.inBackground());

        window.pressCloseButton();
        assertEquals(new RunningInstance.MakesRoom(), RunningInstance.showWindow(server.sessionUri(), "9.9 beta"));
        assertEquals(0, window.closeRequests.get(), "nobody is there to be asked");
        window.runUntilClosed();
    }

    @Test
    void withoutAWindowASecondLaunchGetsANewLinkForTheBrowser() throws Exception {
        try (UiServer inBrowser = UiServer.start(service, Optional.empty(), 0, () -> { }, Optional.empty())) {
            for (int launch = 0; launch < 2; launch++) {
                RunningInstance.Answer answer = RunningInstance.showWindow(inBrowser.sessionUri(), "dev");

                URI link = assertInstanceOf(RunningInstance.NoWindow.class, answer).link();
                assertEquals(inBrowser.baseUri(), link.resolve("/"));
                HttpResponse<Void> login = http.send(HttpRequest.newBuilder(link).build(), HttpResponse.BodyHandlers.discarding());
                assertTrue(login.headers().firstValue("Set-Cookie").isPresent());
            }
        }
    }

    @Test
    void aVersionFromBeforeTheWindowRunsInTheBrowser() throws Exception {
        HttpServer older = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        older.createContext("/", ex -> {
            ex.sendResponseHeaders(404, -1); // "no such endpoint"
            ex.close();
        });
        older.start();
        try {
            URI published = URI.create("http://127.0.0.1:" + older.getAddress().getPort() + "/?token=abc");
            assertEquals(new RunningInstance.NoWindow(published), RunningInstance.showWindow(published, "dev"), "there it is the link, too");
        } finally {
            older.stop(0);
        }
    }

    @Test
    void aSecondLaunchNoticesWhenNobodyAnswersOrTheTokenIsWrong() throws Exception {
        int freePort;
        try (ServerSocket s = new ServerSocket(0)) {
            freePort = s.getLocalPort();
        }
        assertEquals(new RunningInstance.Unreachable(),
            RunningInstance.showWindow(URI.create("http://127.0.0.1:" + freePort + "/?token=abc"), "dev"));
        assertEquals(new RunningInstance.Unreachable(),
            RunningInstance.showWindow(URI.create(server.baseUri() + "?token=guess"), "dev"));
        assertEquals(0, window.broughtToFront.get());
    }

    @Test
    void theWindowLearnsWhenTheColoursMayHaveChanged() throws Exception {
        assertEquals(400, send(server, "PUT", "/api/settings", "{\"ui.colors\":\"pink\"}").statusCode());
        assertEquals(0, window.colorChanges.get());

        assertEquals(200, send(server, "PUT", "/api/settings", "{\"ui.colors\":\"dark\"}").statusCode());
        assertEquals(1, window.colorChanges.get());
    }

    @Test
    void aDatasetIsSavedWhereTheUserChooses() throws Exception {
        collect();
        Path target = Files.createDirectory(dir.resolve("exports")).resolve("motor.csv");
        window.saveAs = Optional.of(target);

        JsonNode saved = json(send(server, "POST", "/api/dataset/save", EXPORT));

        assertTrue(window.suggestedName.get().matches("dataset-\\d{8}-\\d{4}\\.csv"), window.suggestedName.get());
        assertTrue(saved.get("saved").asBoolean(), saved.toString());
        assertEquals("motor.csv", saved.get("name").asText());
        assertEquals(Files.size(target), saved.get("bytes").asLong());
        assertEquals(send(server, "POST", "/api/dataset/export", EXPORT).body(), Files.readString(target, StandardCharsets.UTF_8),
            "the same file the browser version downloads");
        assertEquals(List.of(), drafts(), "no draft is left behind");
        if (Files.getFileStore(dir).supportsFileAttributeView("posix")) {
            assertTrue(Files.getPosixFilePermissions(target).contains(PosixFilePermission.GROUP_READ)
                == Files.getPosixFilePermissions(Files.createFile(dir.resolve("ordinary"))).contains(PosixFilePermission.GROUP_READ),
                "an export is an ordinary file, not a private one");
        }
    }

    @Test
    void cancellingTheDialogSavesNothing() throws Exception {
        collect();

        JsonNode answer = json(send(server, "POST", "/api/dataset/save", EXPORT));

        assertFalse(answer.get("saved").asBoolean());
        assertEquals(List.of(), drafts());
    }

    @Test
    void anInvalidSelectionIsReportedBeforeTheDialogOpens() throws Exception {
        HttpResponse<String> r = send(server, "POST", "/api/dataset/save", EXPORT.replace("[1001]", "[]"));

        assertEquals(400, r.statusCode());
        assertFalse(window.suggestedName.isDone(), "no dialog for a selection that cannot be exported");
    }

    @Test
    void aFileThatCannotBeWrittenIsReportedAndLeavesNoDraft() throws Exception {
        collect();
        window.saveAs = Optional.of(dir.resolve("missing-folder").resolve("motor.csv"));

        HttpResponse<String> r = send(server, "POST", "/api/dataset/save", EXPORT);

        assertEquals(500, r.statusCode());
        assertTrue(json(r).get("error").asText().startsWith("the file could not be saved: "), r.body());
        assertEquals(List.of(), drafts());
    }

    @Test
    void aFileThatCannotBeReplacedIsReportedInPlainWords() throws Exception {
        collect();
        window.saveAs = Optional.of(Files.createDirectory(dir.resolve("motor.csv")));

        String error = json(send(server, "POST", "/api/dataset/save", EXPORT)).get("error").asText();

        assertFalse(error.contains("Exception"), error);
        assertTrue(error.contains("motor.csv"), error);
        assertTrue(Files.isDirectory(dir.resolve("motor.csv")), "what was there is untouched");
    }

    @Test
    void theReasonForAFailedSaveIsShownWithoutJavaNames() {
        IOException full = new IOException("No space left on device");

        for (Exception e : List.of(full, new UncheckedIOException(full))) {
            assertEquals("the file could not be saved: No space left on device", UiApi.saveProblem(e));
        }
        assertEquals("the file could not be saved: no permission to write motor.csv", UiApi.saveProblem(new AccessDeniedException("motor.csv")));
    }

    @Test
    void withoutAWindowThereIsNoSaveDialog() throws Exception {
        try (UiServer inBrowser = UiServer.start(service, Optional.empty(), 0, () -> { }, Optional.empty())) {
            assertEquals(409, send(inBrowser, "POST", "/api/dataset/save", EXPORT).statusCode());
        }
    }

    @Test
    @Timeout(30)
    void closingDoesNotWaitForAHangingConnectionTest() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            String settings = "{\"ui.mode\":\"api\",\"api.base-url\":\"http://127.0.0.1:" + silent.getLocalPort() + "/api\","
                + "\"api.username\":\"u\",\"api.password\":\"p\",\"collection.plant-id\":\"1\",\"collection.monitor-ids\":\"5\","
                + "\"collection.initial-start-date\":\"2025-01-01\"}";
            Thread.ofVirtual().start(() -> {
                try {
                    send(server, "POST", "/api/settings/test", settings);
                } catch (Exception e) {
                    // expected: the server goes away
                }
            });
            silent.accept(); // the connection test is now waiting for an answer that never comes

            long start = System.nanoTime();
            server.close();
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

            assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "elapsed " + elapsed);
        }
    }

    @Test
    void aCollectionInTheBackgroundIsNotInterruptedByAnotherVersion() throws Exception {
        window.open(new BackgroundHost());
        window.pressCloseButton();
        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "100", "demo.history-days", "3650")));
        service.startRun();

        assertEquals(new RunningInstance.Shown(), RunningInstance.showWindow(server.sessionUri(), "9.9"));

        assertTrue(service.status().running());
    }

    /** An app that goes on after its window is closed. */
    private static final class BackgroundHost implements WindowToolkit.Host {
        @Override
        public String language() {
            return "en";
        }

        @Override
        public String colors() {
            return "system";
        }

        @Override
        public Path webViewFolder() {
            return Path.of("webview");
        }

        @Override
        public Path placeFile() {
            return Path.of("window.properties");
        }

        @Override
        public boolean collecting() {
            return false;
        }

        @Override
        public URI newLink() {
            return URI.create("http://127.0.0.1:1/");
        }

        @Override
        public Optional<Background> background() {
            return Optional.of(new Background(ZonedDateTime.now(CLOCK), Optional.empty()));
        }

        @Override
        public void closing() { }
    }

    // ─── helpers ─────────────────────────────────────────────────────────────────

    private void collect() throws InterruptedException {
        service.startRun();
        CollectorServiceTest.awaitIdle(service);
    }

    private List<String> drafts() throws Exception {
        try (Stream<Path> files = Files.list(dir.resolve("app"))) {
            return files.map(f -> f.getFileName().toString()).filter(n -> n.contains("export")).toList();
        }
    }

    private HttpResponse<String> send(UiServer to, String method, String path, String body) throws Exception {
        HttpResponse<Void> login = http.send(HttpRequest.newBuilder(to.newLink()).build(), HttpResponse.BodyHandlers.discarding());
        String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        return http.send(HttpRequest.newBuilder(to.baseUri().resolve(path))
            .header("Cookie", cookie).header("Content-Type", "application/json")
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
            .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> r) throws Exception {
        return JSON.readTree(r.body());
    }
}
