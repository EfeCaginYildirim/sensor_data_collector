package io.github.efecaginyildirim.collector.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Reaches the instance that already uses the data folder, through its own local API. */
public final class RunningInstance {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** What came of asking the running instance to show its window. */
    public sealed interface Answer permits Shown, NoWindow, MakesRoom, Unreachable { }

    /** Its window is in front now. */
    public record Shown() implements Answer { }

    /**
     * It has no window: it runs in the browser, or is a version from before the window.
     *
     * @param link opens its UI in the browser
     */
    public record NoWindow(URI link) implements Answer { }

    /** It is another version and runs in the background: it ends, so that this one can start. */
    public record MakesRoom() implements Answer { }

    /** It does not answer: it is still starting, or already closing. */
    public record Unreachable() implements Answer { }

    private RunningInstance() { }

    /**
     * Asks for this version of the app.
     *
     * @param address what the running instance published
     * @return its answer
     * @throws InterruptedException if interrupted while waiting for the answer
     */
    public static Answer showWindow(URI address) throws InterruptedException {
        return showWindow(address, UiApi.VERSION);
    }

    /**
     * Asks the running instance to bring its window to the front.
     *
     * @param address what it published, see {@link SingleInstance}
     * @param version the version that asks
     * @return its answer
     * @throws InterruptedException if interrupted while waiting for the answer
     */
    public static Answer showWindow(URI address, String version) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(address.resolve("/api/window/show?version="
                + URLEncoder.encode(version, StandardCharsets.UTF_8)))
            .timeout(Duration.ofSeconds(5))
            .header("Cookie", UiServer.COOKIE + "=" + String.valueOf(address.getQuery()).replaceFirst("^token=", ""))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.noBody()).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return switch (response.statusCode()) {
                case 200 -> {
                    JsonNode body = JSON.readTree(response.body());
                    yield body.path("shown").asBoolean() ? new Shown()
                        : body.path("leaving").asBoolean() ? new MakesRoom()
                        : new NoWindow(UiServer.withToken(address, body.path("token").asText()));
                }
                case 404 -> new NoWindow(address); // a version from before the window; it published its link
                default -> new Unreachable();
            };
        } catch (IOException e) {
            return new Unreachable();
        }
    }
}
