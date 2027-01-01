package io.github.efecaginyildirim.collector.update;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.CharConversionException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The releases of this project on GitHub. The request does not say anything about the user, the computer or the data;
 * GitHub sees the IP address, as with every request. All that is taken from the answer is the number of a version.
 */
public final class GitHubReleases implements Releases {

    private static final String PROJECT = "EfeCaginYildirim/sensor_data_collector";
    private static final URI LATEST = URI.create("https://api.github.com/repos/" + PROJECT + "/releases/latest");
    /** GitHub refuses requests without a name, and Java would send its own with its version. */
    private static final String NAME = "Sensor-Data-Collector";
    private static final int ENOUGH = 1_000_000; // bytes, for the longest description that GitHub allows and more
    private static final ObjectMapper JSON = new ObjectMapper();

    private final URI latest;
    private final Duration patience;

    /** The real ones. */
    public GitHubReleases() {
        this(LATEST, Duration.ofSeconds(20));
    }

    /**
     * For tests.
     *
     * @param latest   what answers instead of GitHub
     * @param patience how long all of the answer may take
     */
    GitHubReleases(URI latest, Duration patience) {
        this.latest = latest;
        this.patience = patience;
    }

    /**
     * @param version a version that is released
     * @return the page that says what is new in it
     */
    public static URI page(Version version) {
        return URI.create("https://github.com/" + PROJECT + "/releases/tag/v" + version);
    }

    @Override
    public Version latest() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(latest)
            .header("User-Agent", NAME).header("Accept", "application/vnd.github+json").build();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NORMAL).build(); // GitHub redirects if a project gets another name
        try { // not the time limit of the request, which ends with the first line of the answer
            return client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .thenApplyAsync(GitHubReleases::version, Thread::startVirtualThread) // not in this thread, which keeps the time
                .get(patience.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("no complete answer within " + patience.toSeconds() + " seconds", e);
        } catch (ExecutionException e) { // without the message of Java, which can repeat a part of the answer
            throw e.getCause() instanceof UncheckedIOException unusable ? unusable.getCause()
                : new IOException("no answer, because of " + e.getCause().getClass().getSimpleName(), e.getCause());
        } finally {
            client.shutdownNow();
        }
    }

    private static Version version(HttpResponse<InputStream> answer) {
        try (InputStream body = answer.body()) {
            if (answer.statusCode() != 200) {
                throw unusable("is HTTP " + answer.statusCode());
            }
            String tag = JSON.readTree(body.readNBytes(ENOUGH)).path("tag_name").asText();
            return Version.ofTag(tag).orElseThrow(() -> unusable("does not name a version"));
        } catch (JsonProcessingException | CharConversionException e) {
            throw unusable("is not JSON");
        } catch (IOException e) {
            throw unusable("is incomplete");
        }
    }

    private static UncheckedIOException unusable(String what) {
        return new UncheckedIOException(new IOException("the answer " + what));
    }
}
