package io.github.efecaginyildirim.collector.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import io.github.efecaginyildirim.collector.dataset.CsvWriter;
import io.github.efecaginyildirim.collector.dataset.DatasetPipeline;
import io.github.efecaginyildirim.collector.dataset.DatasetSpec;
import io.github.efecaginyildirim.collector.persistence.DatasetRow;
import io.github.efecaginyildirim.collector.persistence.SampleExclusion;
import io.github.efecaginyildirim.collector.time.TimeWindow;
import io.github.efecaginyildirim.collector.time.Timestamps;
import io.github.efecaginyildirim.collector.ui.CollectorService.StartResult;
import io.github.efecaginyildirim.collector.update.GitHubReleases;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.update.Version;
import io.github.efecaginyildirim.collector.window.AppWindow;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The JSON API of the UI: finds the endpoint of a request, asks {@link CollectorService} or the
 * window, and answers. {@link UiServer} lets only requests of the UI through to here.
 */
final class UiApi {

    private static final System.Logger LOG = System.getLogger(UiApi.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    static final String VERSION = Optional.ofNullable(UiApi.class.getPackage().getImplementationVersion()).orElse("dev");
    private static final Pattern MONITOR_PATH = Pattern.compile("^/api/monitors/(\\d{1,9})/history$");
    private static final Pattern EXCLUSION_PATH = Pattern.compile("^/api/exclusions/(\\d{1,18})$");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneOffset.UTC);

    private final CollectorService service;
    private final Optional<UpdateCheck> updates;
    private final Runnable onShutdownRequest;
    private final Optional<AppWindow> window;
    private final Supplier<String> newLinkToken;
    private final Set<String> knownClients = ConcurrentHashMap.newKeySet();

    UiApi(CollectorService service, Optional<UpdateCheck> updates, Runnable onShutdownRequest, Optional<AppWindow> window,
          Supplier<String> newLinkToken) {
        this.service = service;
        this.updates = updates;
        this.onShutdownRequest = onShutdownRequest;
        this.window = window;
        this.newLinkToken = newLinkToken;
    }

    void handle(HttpExchange ex, String path) throws IOException {
        String method = ex.getRequestMethod();
        Matcher monitor = MONITOR_PATH.matcher(path);
        Matcher exclusion = EXCLUSION_PATH.matcher(path);
        String route = method + " " + (monitor.matches() ? "/api/monitors/{id}/history"
            : exclusion.matches() ? "/api/exclusions/{id}" : path);
        switch (route) {
            case "GET /api/status" -> {
                logClient(ex.getRequestHeaders().getFirst("User-Agent"));
                Http.sendJson(ex, 200, status());
            }
            case "GET /api/features" -> Http.sendJson(ex, 200, UiJson.features());
            case "GET /api/monitors" -> Http.sendJson(ex, 200, UiJson.monitors(service.monitors()));
            case "GET /api/monitors/{id}/history" -> Http.sendJson(ex, 200,
                UiJson.history(service.statusHistory(Integer.parseInt(monitor.group(1)), Http.intParam(ex, "limit", 100, 1, 1000))));
            case "GET /api/strips" -> Http.sendJson(ex, 200, UiJson.strips(service.strips(monitorIds(ex),
                DatasetJson.feature(Http.queryParam(ex, "feature").orElse("VRMSX")),
                Http.queryParam(ex, "from").map(from -> timestamp(from, "from")).orElse(Instant.EPOCH),
                Http.intParam(ex, "points", 400, 10, 5000))));
            case "GET /api/forecasts" -> Http.sendJson(ex, 200, UiJson.forecasts(service.forecasts()));
            case "GET /api/runs" -> Http.sendJson(ex, 200, UiJson.runs(service.runs(Http.intParam(ex, "limit", 20, 1, 500))));
            case "POST /api/runs" -> startRun(ex);
            case "GET /api/progress" -> Http.sendJson(ex, 200, UiJson.progress(service.progress()));
            case "GET /api/settings" -> Http.sendJson(ex, 200, UiJson.settings(service.settingsForDisplay()));
            case "PUT /api/settings" -> saveSettings(ex);
            case "PUT /api/language" -> saveLanguage(ex);
            case "PUT /api/updates" -> decideOnUpdates(ex);
            case "POST /api/updates/hide" -> {
                updateCheck().hide();
                Http.sendJson(ex, 200, status());
            }
            case "POST /api/updates/open" -> openReleasePage(ex);
            case "POST /api/settings/test" -> Http.sendJson(ex, 200, UiJson.connectionCheck(service.testConnection(Http.readStringMap(ex))));
            case "POST /api/dataset/preview" -> datasetPreview(ex);
            case "POST /api/dataset/strips" -> datasetStrips(ex);
            case "POST /api/dataset/export" -> datasetExport(ex);
            case "POST /api/dataset/save" -> datasetSave(ex);
            case "GET /api/exclusions" -> Http.sendJson(ex, 200, UiJson.exclusions(service.exclusions(monitorIds(ex))));
            case "POST /api/exclusions" -> addExclusion(ex);
            case "DELETE /api/exclusions/{id}" -> {
                boolean removed = service.removeExclusion(Long.parseLong(exclusion.group(1)));
                Http.sendJson(ex, removed ? 200 : 404, JSON.createObjectNode().put("removed", removed));
            }
            case "GET /api/presets" -> Http.sendJson(ex, 200, UiJson.presets(service.presets()));
            case "POST /api/presets" -> savePreset(ex);
            case "DELETE /api/presets" -> {
                boolean removed = service.deletePreset(Http.queryParam(ex, "name").orElse(""));
                Http.sendJson(ex, removed ? 200 : 404, JSON.createObjectNode().put("removed", removed));
            }
            case "POST /api/window/show" -> showWindow(ex);
            case "POST /api/shutdown" -> {
                Http.sendJson(ex, 202, JSON.createObjectNode().put("stopping", true));
                Thread.ofVirtual().start(onShutdownRequest);
            }
            default -> throw new HttpError(404, "no such endpoint: " + method + " " + path);
        }
    }

    // ─── Endpoints ───────────────────────────────────────────────────────────────

    /** For a second launch. If that is another version, it takes over, unless this one is in use or collecting. */
    private void showWindow(HttpExchange ex) throws IOException {
        boolean sameVersion = Http.queryParam(ex, "version").orElse(VERSION).equals(VERSION);
        if (!sameVersion && window.isPresent() && window.get().inBackground() && !service.status().running()) {
            Http.sendJson(ex, 200, JSON.createObjectNode().put("shown", false).put("leaving", true));
            Thread.ofVirtual().start(window.get()::close);
            return;
        }
        window.ifPresent(AppWindow::toFront);
        ObjectNode answer = JSON.createObjectNode().put("shown", window.isPresent());
        if (window.isEmpty()) {
            answer.put("token", newLinkToken.get()); // of a link for the browser
        }
        Http.sendJson(ex, 200, answer);
    }

    private ObjectNode status() {
        ObjectNode n = UiJson.status(service.status(), VERSION, service.language(), window.isPresent());
        updates.map(UpdateCheck::status).ifPresent(news -> n.set("updates",
            UiJson.updates(news, news.undecided() && hasData()))); // the question can wait until there is something to see
        return n;
    }

    /** Whether a collection has brought something lately. The page asks every second, too often for counting the samples. */
    private boolean hasData() {
        return service.runs(20).stream().anyMatch(run -> run.newRows() > 0);
    }

    /** The answer to the question whether the app may look for new versions. */
    private void decideOnUpdates(HttpExchange ex) throws IOException {
        UpdateCheck check = updateCheck();
        String answer = Http.readStringMap(ex).getOrDefault("enabled", "");
        if (!List.of("true", "false").contains(answer)) {
            throw new HttpError(400, "enabled must be true or false");
        }
        service.wantUpdates(Boolean.parseBoolean(answer));
        check.answered();
        Http.sendJson(ex, 200, status());
    }

    /** The app's window shows no other pages, so the browser has to. Which page it is does not depend on the request. */
    private void openReleasePage(HttpExchange ex) throws IOException {
        AppWindow shown = window.orElseThrow(() -> new HttpError(409, "the app is running in the browser, without a window"));
        Version newer = updateCheck().status().newer().orElseThrow(() -> new HttpError(409, "there is no newer version"));
        shown.openInBrowser(GitHubReleases.page(newer));
        Http.sendJson(ex, 200, JSON.createObjectNode().put("opened", true));
    }

    private UpdateCheck updateCheck() {
        return updates.orElseThrow(() -> new HttpError(404, "this app does not know its version"));
    }

    private void startRun(HttpExchange ex) throws IOException {
        StartResult result = service.startRun();
        ObjectNode n = JSON.createObjectNode().put("result", result.name());
        switch (result) {
            case STARTED -> Http.sendJson(ex, 202, n);
            case ALREADY_RUNNING -> Http.sendJson(ex, 409, n.put("error", "a collection run is already in progress"));
            case INVALID_SETTINGS -> Http.sendJson(ex, 422, n.put("error",
                service.progress().lastSummary().orElse("the settings are incomplete")));
            default -> throw new IllegalStateException(result.name());
        }
    }

    private void saveLanguage(HttpExchange ex) throws IOException {
        String language = Http.readStringMap(ex).getOrDefault("language", "");
        List<String> problems = service.setLanguage(language);
        if (problems.isEmpty()) {
            Http.sendJson(ex, 200, JSON.createObjectNode().put("saved", true).put("language", language));
        } else {
            sendProblems(ex, problems);
        }
    }

    private void saveSettings(HttpExchange ex) throws IOException {
        List<String> problems = service.updateSettings(Http.readStringMap(ex));
        if (problems.isEmpty()) {
            window.ifPresent(AppWindow::colorsChanged);
            updates.ifPresent(UpdateCheck::lookSoon);
            ObjectNode n = UiJson.settings(service.settingsForDisplay());
            n.put("saved", true);
            Http.sendJson(ex, 200, n);
        } else {
            sendProblems(ex, problems);
        }
    }

    private static void sendProblems(HttpExchange ex, List<String> problems) throws IOException {
        ObjectNode n = JSON.createObjectNode().put("saved", false);
        problems.forEach(n.putArray("problems")::add);
        Http.sendJson(ex, 400, n);
    }

    // ─── Datasets, exclusions, presets ──────────────────────────────────────────

    private void datasetPreview(HttpExchange ex) throws IOException {
        JsonNode body = Http.readJson(ex);
        DatasetSpec spec = DatasetJson.spec(body.get("spec"));
        int limit = Math.max(1, Math.min(1000, body.path("limit").asInt(100)));
        List<DatasetRow> rows = new ArrayList<>();
        DatasetPipeline.Stats stats = service.preview(spec, limit, rows);
        Http.sendJson(ex, 200, DatasetJson.preview(spec, rows, stats));
    }

    private void datasetStrips(HttpExchange ex) throws IOException {
        JsonNode body = Http.readJson(ex);
        int points = Math.max(10, Math.min(5000, body.path("points").asInt(400)));
        Http.sendJson(ex, 200, UiJson.strips(service.datasetStrips(DatasetJson.spec(body.get("spec")),
            DatasetJson.feature(body.path("feature").asText()), points)));
    }

    private void datasetExport(HttpExchange ex) throws IOException {
        JsonNode body = Http.readJson(ex);
        DatasetSpec spec = DatasetJson.spec(body.get("spec"));
        CsvWriter.Format format = DatasetJson.format(body.get("format"));
        export(spec, format, csv -> {
            ex.getResponseHeaders().set("Content-Type", "text/csv; charset=utf-8");
            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + exportFileName() + "\"");
            ex.sendResponseHeaders(200, Files.size(csv));
            Files.copy(csv, ex.getResponseBody());
        });
    }

    /** Exports through the window's save dialog; web views have no downloads of their own. */
    private void datasetSave(HttpExchange ex) throws IOException {
        AppWindow dialogs = window.orElseThrow(() -> new HttpError(409, "the app is running in the browser, without a window"));
        JsonNode body = Http.readJson(ex);
        DatasetSpec spec = DatasetJson.spec(body.get("spec"));
        CsvWriter.Format format = DatasetJson.format(body.get("format"));
        Optional<Path> target = dialogs.chooseSaveFile(exportFileName());
        if (target.isEmpty()) {
            Http.sendJson(ex, 200, JSON.createObjectNode().put("saved", false));
            return;
        }
        export(spec, format, csv -> CollectorService.copyAll(csv, target.get()));
        Http.sendJson(ex, 200, JSON.createObjectNode().put("saved", true)
            .put("name", target.get().getFileName().toString()).put("bytes", Files.size(target.get())));
    }

    private void export(DatasetSpec spec, CsvWriter.Format format, CollectorService.ExportReceiver receiver) {
        try {
            service.export(spec, format, receiver);
        } catch (IOException | UncheckedIOException e) {
            LOG.log(System.Logger.Level.ERROR, "export failed", e);
            throw new HttpError(500, saveProblem(e));
        }
    }

    /** @return why a file could not be saved, in words for the user */
    static String saveProblem(Exception e) {
        Throwable cause = e instanceof UncheckedIOException ? e.getCause() : e;
        return "the file could not be saved: "
            + (cause instanceof AccessDeniedException denied ? "no permission to write " + denied.getFile() : cause.getMessage());
    }

    /** Notes which web engine shows the UI, for bug reports; each one once, since the page asks for the status all the time. */
    private void logClient(String userAgent) {
        String client = String.valueOf(userAgent);
        String name = client.substring(0, Math.min(client.length(), 200));
        if (knownClients.size() < 20 && knownClients.add(name)) {
            LOG.log(System.Logger.Level.INFO, () -> "UI opened in " + name);
        }
    }

    private static int monitorId(JsonNode body) {
        JsonNode id = body.get("monitorId");
        if (id == null || !id.canConvertToInt()) {
            throw new IllegalArgumentException("monitorId is required");
        }
        return id.asInt();
    }

    private static String exportFileName() {
        return "dataset-" + FILE_TIME.format(Instant.now()) + ".csv";
    }

    /** @return the monitors named in the address, such as {@code ?monitors=1001,1004}; none stands for all */
    private static List<Integer> monitorIds(HttpExchange ex) {
        List<Integer> ids = new ArrayList<>();
        for (String part : Http.queryParam(ex, "monitors").orElse("").split(",")) {
            if (!part.isBlank()) {
                ids.add(Integer.parseInt(part.strip()));
            }
        }
        return ids;
    }

    private static Instant timestamp(String text, String name) {
        return Timestamps.parse(text).orElseThrow(() -> new IllegalArgumentException(name + " must be a timestamp"));
    }

    private void addExclusion(HttpExchange ex) throws IOException {
        JsonNode body = Http.readJson(ex);
        int monitorId = monitorId(body);
        Instant from = timestamp(body.path("from").asText(null), "from");
        Instant to = timestamp(body.path("to").asText(null), "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("the range must end after it starts");
        }
        SampleExclusion e = service.addExclusion(monitorId, new TimeWindow(from, to), body.path("reason").asText(""));
        Http.sendJson(ex, 201, UiJson.exclusion(e));
    }

    private void savePreset(HttpExchange ex) throws IOException {
        JsonNode body = Http.readJson(ex);
        PresetStore.Preset p = service.savePreset(body.path("name").asText(""), DatasetJson.spec(body.get("spec")));
        Http.sendJson(ex, 200, JSON.createObjectNode().put("name", p.name()).put("savedAt", p.savedAt().toString()));
    }
}
