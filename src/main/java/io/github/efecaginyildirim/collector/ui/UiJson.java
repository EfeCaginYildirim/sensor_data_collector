package io.github.efecaginyildirim.collector.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.efecaginyildirim.collector.forecast.MonitorForecast;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.model.MonitorInfo.MonitorStatus;
import io.github.efecaginyildirim.collector.model.MonitorInfo.Reading;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.MonitorSummary;
import io.github.efecaginyildirim.collector.persistence.MotorDataReader.StatusSnapshot;
import io.github.efecaginyildirim.collector.persistence.RunHistory.RunRecord;
import io.github.efecaginyildirim.collector.persistence.SampleExclusion;
import io.github.efecaginyildirim.collector.ui.CollectorService.ConnectionCheck;
import io.github.efecaginyildirim.collector.update.GitHubReleases;
import io.github.efecaginyildirim.collector.update.UpdateCheck;
import io.github.efecaginyildirim.collector.update.Version;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** What {@link CollectorService} reports, as the JSON that the UI reads; {@link DatasetJson} has the datasets. */
final class UiJson {

    private static final ObjectMapper JSON = new ObjectMapper();

    private UiJson() { }

    static ObjectNode status(CollectorService.Status s, String version, String language, boolean window) {
        ObjectNode n = JSON.createObjectNode();
        n.put("version", version);
        n.put("mode", s.mode().name().toLowerCase(Locale.ROOT));
        n.put("dataDirectory", s.dataDirectory().toAbsolutePath().toString());
        n.put("running", s.running());
        putOptional(n, "runId", s.runId());
        n.put("language", language);
        n.put("window", window);
        putOptional(n, "nextRun", s.nextRun().map(z -> z.toOffsetDateTime().toString()));
        putOptional(n, "nextRunZone", s.nextRun().map(z -> z.getZone().getId()));
        return n;
    }

    static ArrayNode features() {
        ArrayNode a = JSON.createArrayNode();
        for (ComputedFeature f : ComputedFeature.values()) {
            a.add(f.apiName());
        }
        return a;
    }

    static ArrayNode monitors(List<MonitorSummary> monitors) {
        ArrayNode a = JSON.createArrayNode();
        for (MonitorSummary m : monitors) {
            ObjectNode n = a.addObject();
            n.put("monitorId", m.monitorId());
            n.put("areaName", m.areaName());
            n.put("machineGroupName", m.machineGroupName());
            n.put("machineName", m.machineName());
            n.put("monitorName", m.monitorName());
            putOptional(n, "collectedUntil", m.collectedUntil().map(Instant::toString));
            n.put("basicSamples", m.basicSamples());
            n.put("computedSamples", m.computedSamples());
            m.latestStatus().ifPresent(s -> n.set("status", snapshot(s)));
        }
        return a;
    }

    private static ObjectNode snapshot(StatusSnapshot snapshot) {
        MonitorStatus s = snapshot.status();
        ObjectNode n = JSON.createObjectNode();
        n.put("collectedAt", snapshot.collectedAt().toString());
        n.put("healthScore", s.healthScore());
        n.put("status", s.status());
        n.put("alarms", s.alarms());
        n.put("speed", s.speed());
        n.set("velocityX", reading(s.velocityX()));
        n.set("velocityY", reading(s.velocityY()));
        n.set("velocityZ", reading(s.velocityZ()));
        n.set("temperature", reading(s.temperature()));
        return n;
    }

    private static ObjectNode reading(Reading r) {
        return JSON.createObjectNode().put("value", r.value()).put("operational", r.operational())
            .put("caution", r.caution()).put("warning", r.warning());
    }

    static ArrayNode history(List<StatusSnapshot> snapshots) {
        ArrayNode a = JSON.createArrayNode();
        for (StatusSnapshot s : snapshots) {
            a.addObject().put("collectedAt", s.collectedAt().toString()).put("healthScore", s.status().healthScore());
        }
        return a;
    }

    static ArrayNode strips(List<Strip> strips) {
        ArrayNode a = JSON.createArrayNode();
        for (Strip s : strips) {
            ObjectNode n = a.addObject();
            n.put("monitorId", s.monitorId());
            s.times().forEach(n.putArray("times")::add);
            s.values().forEach(n.putArray("values")::add); // a missing value becomes null
            n.put("latest", s.latest().orElse(null));
            n.put("sourceRows", s.sourceRows());
            n.put("change", s.change().orElse(null));
        }
        return a;
    }

    static ArrayNode forecasts(List<MonitorForecast> forecasts) {
        ArrayNode a = JSON.createArrayNode();
        forecasts.forEach(f -> a.addObject().put("monitorId", f.monitorId()).put("feature", f.feature().apiName())
            .put("limit", f.limit().name().toLowerCase(Locale.ROOT)).put("from", f.weeks().from()).put("to", f.weeks().to()));
        return a;
    }

    static ArrayNode runs(List<RunRecord> runs) {
        ArrayNode a = JSON.createArrayNode();
        for (RunRecord r : runs) {
            ObjectNode n = a.addObject();
            n.put("runId", r.runId());
            n.put("startedAt", r.startedAt().toString());
            n.put("elapsedMs", r.elapsed().toMillis());
            n.put("status", r.status());
            putOptional(n, "failure", r.failure());
            n.put("monitorsTotal", r.monitorsTotal());
            n.put("monitorsFailed", r.monitorsFailed());
            n.put("newRows", r.newRows());
            n.put("summary", r.summary());
        }
        return a;
    }

    static ObjectNode progress(ProgressTracker.Progress p) {
        ObjectNode n = JSON.createObjectNode();
        n.put("running", p.running());
        putOptional(n, "runId", p.runId());
        putOptional(n, "startedAt", p.startedAt().map(Instant::toString));
        n.put("chunksTotal", p.chunksTotal());
        n.put("chunksDone", p.chunksDone());
        putOptional(n, "lastStatus", p.lastStatus());
        putOptional(n, "lastSummary", p.lastSummary());
        ArrayNode monitors = n.putArray("monitors");
        for (ProgressTracker.MonitorProgress m : p.monitors()) {
            ObjectNode mn = monitors.addObject();
            mn.put("monitorId", m.monitorId());
            mn.put("state", m.state());
            ArrayNode chunks = mn.putArray("chunks");
            m.chunks().forEach(c -> chunks.addObject().put("from", c.window().start().toString())
                .put("to", c.window().end().toString()).put("state", c.state()));
            mn.put("newRows", m.newRows());
            putOptional(mn, "outcome", m.outcome());
            putOptional(mn, "error", m.error());
        }
        return n;
    }

    static ObjectNode settings(Map<String, String> settings) {
        ObjectNode n = JSON.createObjectNode();
        settings.forEach(n::put);
        return n;
    }

    static ObjectNode connectionCheck(ConnectionCheck c) {
        ObjectNode n = JSON.createObjectNode().put("ok", c.ok()).put("message", c.message());
        ArrayNode found = n.putArray("found");
        c.found().forEach(found::add);
        ArrayNode missing = n.putArray("missing");
        c.missing().forEach(missing::add);
        c.problems().forEach(n.putArray("problems")::add);
        return n;
    }

    static ArrayNode exclusions(List<SampleExclusion> exclusions) {
        ArrayNode a = JSON.createArrayNode();
        exclusions.forEach(e -> a.add(exclusion(e)));
        return a;
    }

    static ObjectNode exclusion(SampleExclusion e) {
        return JSON.createObjectNode().put("id", e.id()).put("monitorId", e.monitorId())
            .put("from", e.window().start().toString()).put("to", e.window().end().toString())
            .put("reason", e.reason()).put("createdAt", e.createdAt().toString());
    }

    static ArrayNode presets(List<PresetStore.Preset> presets) {
        ArrayNode a = JSON.createArrayNode();
        presets.forEach(p -> a.addObject().put("name", p.name()).put("savedAt", p.savedAt().toString())
            .set("spec", DatasetJson.toJson(p.spec())));
        return a;
    }

    static ObjectNode updates(UpdateCheck.Status s, boolean question) {
        ObjectNode n = JSON.createObjectNode().put("question", question).put("hidden", s.hidden()).put("failed", s.failed());
        putOptional(n, "lookedAt", s.lookedAt().map(Instant::toString));
        putOptional(n, "newer", s.newer().map(Version::toString));
        putOptional(n, "page", s.newer().map(version -> GitHubReleases.page(version).toString()));
        return n;
    }

    private static void putOptional(ObjectNode n, String field, Optional<String> value) {
        value.ifPresentOrElse(v -> n.put(field, v), () -> n.putNull(field));
    }
}
