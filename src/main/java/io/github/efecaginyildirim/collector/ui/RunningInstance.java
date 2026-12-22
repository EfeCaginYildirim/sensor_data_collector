package io.github.efecaginyildirim.collector.ui;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Reaches the instance that already uses the data folder, through its own local API. */
public final class RunningInstance {

    /** What came of asking the running instance to show its window. */
    public enum Answer {
        /** Its window is in front now. */
        SHOWN,
        /** It has no window: it runs in the browser, or is a version from before the window. */
        NO_WINDOW,
        /** It does not answer: it is still starting, or already closing. */
        UNREACHABLE
    }

    private RunningInstance() { }

    /**
     * Asks the running instance to bring its window to the front.
     *
     * @param launchUrl the URL it published, see {@link SingleInstance}
     * @return its answer
     * @throws InterruptedException if interrupted while waiting for the answer
     */
    public static Answer showWindow(URI launchUrl) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(launchUrl.resolve("/api/window/show"))
            .timeout(Duration.ofSeconds(5))
            .header("Cookie", UiServer.COOKIE + "=" + String.valueOf(launchUrl.getQuery()).replaceFirst("^token=", ""))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.noBody()).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return switch (http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()) {
                case 200 -> Answer.SHOWN;
                case 404, 409 -> Answer.NO_WINDOW;
                default -> Answer.UNREACHABLE;
            };
        } catch (IOException e) {
            return Answer.UNREACHABLE;
        }
    }
}
