package io.github.efecaginyildirim.collector.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.efecaginyildirim.collector.collect.MutableClock;
import io.github.efecaginyildirim.collector.fakeapi.FakeMonitoringServer;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.update.Edition;
import io.github.efecaginyildirim.collector.update.Releases;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.update.Version;
import io.github.efecaginyildirim.collector.window.AppWindow;
import io.github.efecaginyildirim.collector.window.FakeWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** What the page gets to know about new versions, and what it can ask for. */
@Timeout(60)
class UpdatesApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PAGE = "https://github.com/EfeCaginYildirim/sensor_data_collector/releases/tag/v2.4.0";

    @TempDir
    Path dir;
    private final FakeWindow window = new FakeWindow();
    private final HttpClient http = HttpClient.newHttpClient();
    private final AtomicInteger asked = new AtomicInteger();
    private Releases github = () -> version("2.4.0");
    private CollectorService service;
    private UpdateCheck updates;
    private UiServer server;

    @BeforeEach
    void start() throws Exception {
        service = new CollectorService(dir, CollectorServiceTest.CLOCK);
        updates = new UpdateCheck(dir.resolve("update.properties"), new Edition(version("2.3.0"), () -> {
            asked.incrementAndGet();
            return github.latest();
        }), new MutableClock(CollectorServiceTest.NOW), service::updatesWanted);
        serve(Optional.of(updates), Optional.empty());
    }

    private void serve(Optional<UpdateCheck> check, Optional<AppWindow> shownIn) throws IOException {
        if (server != null) {
            server.close();
        }
        server = UiServer.start(service, check, 0, () -> { }, shownIn);
    }

    @AfterEach
    void stop() {
        server.close();
        updates.close();
        service.close();
    }

    @Test
    void theQuestionWaitsUntilThereIsSomethingToSee() throws Exception {
        assertEquals(expected("{'question': false, 'hidden': false, 'failed': false, 'lookedAt': null, 'newer': null, 'page': null}"), news());

        collect();

        assertTrue(news().get("question").asBoolean());
        assertEquals(0, asked.get(), "nothing happens before the answer");
    }

    @Test
    void aFailedCollectionIsNothingToSee() throws Exception {
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1001), SyntheticFleet.Options.defaults(42, CollectorServiceTest.NOW));
        try (FakeMonitoringServer vendor = FakeMonitoringServer.start(fleet, CollectorServiceTest.CLOCK, "efe", "secret")) {
            assertEquals(List.of(), service.updateSettings(Map.of("ui.mode", "api", "api.base-url", vendor.baseUri().toString(),
                "api.username", "efe", "api.password", "wrong", "collection.plant-id", "1", "collection.monitor-ids", "1001",
                "collection.initial-start-date", "2025-05-01")));
            assertEquals(CollectorService.StartResult.STARTED, service.startRun());
            CollectorServiceTest.awaitIdle(service);
        }

        assertEquals(1, service.runs(10).size());
        assertFalse(news().get("question").asBoolean());
    }

    @Test
    void afterAYesTheAppLooksAtOnce() throws Exception {
        collect();

        assertEquals(200, send("PUT", "/api/updates", "{\"enabled\": \"true\"}").statusCode());
        while (news().get("lookedAt").isNull()) {
            Thread.sleep(5);
        }

        assertEquals(expected("{'question': false, 'hidden': false, 'failed': false, 'lookedAt': '" + CollectorServiceTest.NOW
            + "', 'newer': '2.4.0', 'page': '" + PAGE + "'}"), news());
        assertEquals("true", service.settingsForDisplay().get("updates.enabled"));
    }

    @Test
    void afterANoThereIsNoQuestionAndNoLook() throws Exception {
        collect();

        assertEquals(200, send("PUT", "/api/updates", "{\"enabled\": \"false\"}").statusCode());

        assertFalse(news().get("question").asBoolean());
        assertEquals("false", service.settingsForDisplay().get("updates.enabled"));
        updates.start();
        updates.close();
        assertEquals(0, asked.get());
    }

    @Test
    void anyOtherAnswerChangesNothing() throws Exception {
        collect();

        for (String answer : List.of("{}", "{\"enabled\": \"perhaps\"}", "{\"enabled\": \"\"}")) {
            assertEquals(400, send("PUT", "/api/updates", answer).statusCode());
        }

        assertTrue(news().get("question").asBoolean());
    }

    @Test
    void theSettingsCanTurnTheLooksOnAndOff() throws Exception {
        collect();
        assertEquals(200, send("PUT", "/api/settings", "{\"updates.enabled\": \"true\"}").statusCode());
        while (news().get("lookedAt").isNull()) {
            Thread.sleep(5);
        }
        assertEquals("2.4.0", news().get("newer").asText());

        assertEquals(200, send("PUT", "/api/settings", "{\"updates.enabled\": \"false\"}").statusCode());
        assertTrue(news().get("newer").isNull());
        assertFalse(news().get("question").asBoolean(), "the user has decided already");
    }

    @Test
    void savingOtherSettingsIsNotAnAnswer() throws Exception {
        collect();

        assertEquals(200, send("PUT", "/api/settings", "{\"updates.enabled\": \"false\", \"ui.colors\": \"dark\"}").statusCode());

        assertTrue(news().get("question").asBoolean(), "the box in the settings was empty from the start");
    }

    @Test
    void aFailureIsPartOfTheStatus() throws Exception {
        github = () -> {
            throw new IOException("no network");
        };
        send("PUT", "/api/updates", "{\"enabled\": \"true\"}");
        while (news().get("lookedAt").isNull()) {
            Thread.sleep(5);
        }

        assertTrue(news().get("failed").asBoolean());
        assertTrue(news().get("newer").isNull());
    }

    @Test
    void theNoticeCanBeHidden() throws Exception {
        afterAYesTheAppLooksAtOnce();

        assertEquals(200, send("POST", "/api/updates/hide", "{}").statusCode());

        assertTrue(news().get("hidden").asBoolean());
        assertEquals("2.4.0", news().get("newer").asText(), "the settings still say so");
    }

    @Test
    void theWindowOpensTheReleasePageInTheBrowser() throws Exception {
        serve(Optional.of(updates), Optional.of(window));
        assertEquals(409, send("POST", "/api/updates/open", "{}").statusCode(), "there is no newer version yet");
        afterAYesTheAppLooksAtOnce();

        assertEquals(200, send("POST", "/api/updates/open", "{\"page\": \"https://evil.example/\"}").statusCode());

        assertEquals(List.of(URI.create(PAGE)), window.openedInBrowser, "never another page");
    }

    @Test
    void inABrowserTheLinkWorksByItself() throws Exception {
        afterAYesTheAppLooksAtOnce();

        assertEquals(409, send("POST", "/api/updates/open", "{}").statusCode());
    }

    @Test
    void anAppWithoutAVersionHasNothingToSayAboutNewOnes() throws Exception {
        serve(Optional.empty(), Optional.empty());

        assertFalse(JSON.readTree(send("GET", "/api/status", null).body()).has("updates"));
        assertEquals(404, send("PUT", "/api/updates", "{\"enabled\": \"true\"}").statusCode());
        assertEquals(404, send("POST", "/api/updates/hide", "{}").statusCode());
        assertEquals(200, send("PUT", "/api/settings", "{\"updates.enabled\": \"true\"}").statusCode());
    }

    private void collect() throws InterruptedException {
        assertEquals(List.of(), service.updateSettings(Map.of("demo.monitors", "1", "demo.history-days", "2")));
        assertEquals(CollectorService.StartResult.STARTED, service.startRun());
        CollectorServiceTest.awaitIdle(service);
    }

    private JsonNode news() throws Exception {
        return JSON.readTree(send("GET", "/api/status", null).body()).get("updates");
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        String session = server.sessionUri().getQuery().substring("token=".length());
        HttpRequest.Builder request = HttpRequest.newBuilder(server.baseUri().resolve(path)).header("Cookie", "sdc_session=" + session)
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send((body == null ? request : request.header("Content-Type", "application/json")).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode expected(String text) throws IOException {
        return JSON.readTree(text.replace('\'', '"'));
    }

    private static Version version(String text) {
        return Version.of(text).orElseThrow();
    }
}
