// The Data tab: choosing what to export, checking the result, and exporting it.

import { formatCount, formatDateTime, formatNumber, numberTicks, serverText, t, timeTicks, timeValue } from "./i18n.js";
import { $, $$, api, ApiError, featureName, sentence, state } from "./page.js";

const AXIS_FAMILIES = ["VRMS", "GRMSACCL", "PPACCL", "CRESTACCL", "KURTACCL", "PPSW", "SWRMS"];
const DEFAULT_COLUMNS = ["VRMSX", "VRMSY", "VRMSZ", "KURTACCLX", "BPFO", "RPM", "LOAD"];
const EXPORT_FORMATS = {
  comma: { separator: "comma", decimal: "." },
  semicolon: { separator: "semicolon", decimal: "," },
  tab: { separator: "tab", decimal: "." },
};
const formatUtc = (date) => t("time.utc", { time: formatDateTime(date, true) });

const own = { built: false, runId: null, token: 0, exclusions: [], chart: null, chartToken: 0, pending: null, refreshTimer: null };

function familyName(family) {
  return t(`feature.${family}`);
}

function checkbox(name, value, label, checked = false) {
  const wrap = document.createElement("label");
  wrap.className = "check";
  const input = document.createElement("input");
  input.type = "checkbox";
  input.name = name;
  input.value = value;
  input.checked = checked;
  wrap.append(input, document.createTextNode(` ${label}`));
  return wrap;
}

function buildFilters() {
  if (own.built) return;
  own.built = true;
  const body = $("#matrix tbody");
  AXIS_FAMILIES.forEach((family) => {
    const tr = document.createElement("tr");
    const th = document.createElement("th");
    th.scope = "row";
    const toggle = document.createElement("button");
    toggle.type = "button";
    toggle.className = "family-toggle";
    toggle.dataset.family = family;
    toggle.textContent = familyName(family);
    th.appendChild(toggle);
    tr.appendChild(th);
    ["X", "Y", "Z"].forEach((axis) => {
      const td = document.createElement("td");
      const input = document.createElement("input");
      input.type = "checkbox";
      input.name = "column";
      input.value = family + axis;
      input.title = featureName(family + axis);
      input.setAttribute("aria-label", featureName(family + axis));
      td.appendChild(input);
      tr.appendChild(td);
    });
    body.appendChild(tr);
  });
  state.features
    .filter((f) => !AXIS_FAMILIES.includes(f.slice(0, -1)))
    .forEach((f) => $("#single-columns").appendChild(checkbox("column", f, featureName(f))));
  $$('#filters [name="column"]').forEach((c) => { c.checked = DEFAULT_COLUMNS.includes(c.value); });

  const columns = () => $$('#filters [name="column"]');
  const flip = (inputs) => {
    const on = !inputs.every((i) => i.checked);
    inputs.forEach((i) => { i.checked = on; });
    scheduleRefresh();
  };
  $$(".family-toggle").forEach((b) => b.addEventListener("click", () =>
    flip(columns().filter((c) => c.value.slice(0, -1) === b.dataset.family))));
  $$(".axis-toggle").forEach((b) => b.addEventListener("click", () =>
    flip(columns().filter((c) => AXIS_FAMILIES.includes(c.value.slice(0, -1)) && c.value.endsWith(b.dataset.axis)))));
  $("#columns-all").addEventListener("click", () => { columns().forEach((c) => { c.checked = true; }); scheduleRefresh(); });
  $("#columns-none").addEventListener("click", () => { columns().forEach((c) => { c.checked = false; }); scheduleRefresh(); });
  $("#add-rule").addEventListener("click", () => { addRule(); });
  $("#filters").addEventListener("input", (e) => { if (!halfTyped(e.target)) scheduleRefresh(); });
  $("#filters").addEventListener("change", scheduleRefresh);
  $("#filters").addEventListener("submit", (e) => e.preventDefault());
  $("#chart-monitor").addEventListener("change", () => loadDataChart());
  $("#chart-feature").addEventListener("change", () => loadDataChart());
  $("#exclude-form").addEventListener("submit", saveExclusion);
  $("#exclude-cancel").addEventListener("click", cancelExclusion);
  $("#export-form").addEventListener("submit", exportCsv);
  $("#preset-form").addEventListener("submit", savePreset);
  $("#preset-load").addEventListener("click", loadPreset);
  $("#preset-delete").addEventListener("click", deletePreset);
}

function addRule(rule = { feature: "IDLE", op: ">", value: "" }) {
  const row = document.createElement("div");
  row.className = "rule";
  const lead = document.createElement("span");
  lead.textContent = t("rule.lead");
  const feature = document.createElement("select");
  feature.name = "rule-feature";
  feature.setAttribute("aria-label", t("rule.column"));
  state.features.forEach((f) => feature.add(new Option(featureName(f), f)));
  feature.value = rule.feature;
  const op = document.createElement("select");
  op.name = "rule-op";
  op.setAttribute("aria-label", t("rule.comparison"));
  [[">", "rule.gt"], [">=", "rule.gte"], ["<", "rule.lt"], ["<=", "rule.lte"]]
    .forEach(([v, label]) => op.add(new Option(t(label), v)));
  op.value = rule.op;
  const value = document.createElement("input");
  value.type = "number";
  value.step = "any";
  value.name = "rule-value";
  value.setAttribute("aria-label", t("rule.value"));
  value.value = rule.value;
  const remove = document.createElement("button");
  remove.type = "button";
  remove.className = "link";
  remove.textContent = t("rule.remove");
  remove.addEventListener("click", () => { row.remove(); scheduleRefresh(); });
  row.append(lead, feature, op, value, remove);
  $("#rules").appendChild(row);
  if (rule.value === "") value.focus();
  return row;
}

/**
 * Not every web view has a date picker; where there is none, dates are typed. An incomplete one is
 * not an error yet: that is decided when the user leaves the field.
 */
function halfTyped(input) {
  return input.getAttribute("type") === "date" && input.value !== "" && !/^\d{4}-\d{2}-\d{2}$/.test(input.value);
}

function currentSpec() {
  const form = $("#filters").elements;
  const spec = {
    monitorIds: $$('#filter-monitors input:checked').map((i) => Number(i.value)),
    from: form.namedItem("from").value || null,
    to: form.namedItem("to").value || null,
    features: state.features.filter((f) => $$('#filters [name="column"]:checked').some((c) => c.value === f)),
    rules: $$("#rules .rule")
      .map((r) => ({ feature: $('[name="rule-feature"]', r).value, op: $('[name="rule-op"]', r).value, value: $('[name="rule-value"]', r).value }))
      .filter((r) => r.value !== "" && Number.isFinite(Number(r.value)))
      .map((r) => ({ ...r, value: Number(r.value) })),
    dropIncomplete: form.namedItem("dropIncomplete").checked,
    sampling: form.namedItem("sampling").value,
    applyManualExclusions: form.namedItem("applyManualExclusions").checked,
  };
  const threshold = form.namedItem("threshold").value;
  if (form.namedItem("changeOnly").checked && threshold !== "") {
    spec.changeFilter = { mode: form.namedItem("mode").value, threshold: Number(threshold) };
  }
  return spec;
}

function applySpec(spec) {
  const form = $("#filters").elements;
  $$('#filter-monitors input').forEach((i) => { i.checked = spec.monitorIds.includes(Number(i.value)); });
  form.namedItem("from").value = spec.from || "";
  form.namedItem("to").value = spec.to || "";
  $$('#filters [name="column"]').forEach((c) => { c.checked = spec.features.includes(c.value); });
  $("#rules").replaceChildren();
  (spec.rules || []).forEach((r) => addRule({ ...r, value: String(r.value) }));
  form.namedItem("dropIncomplete").checked = spec.dropIncomplete;
  form.namedItem("sampling").value = spec.sampling;
  form.namedItem("applyManualExclusions").checked = spec.applyManualExclusions;
  form.namedItem("changeOnly").checked = Boolean(spec.changeFilter);
  if (spec.changeFilter) {
    form.namedItem("threshold").value = spec.changeFilter.threshold;
    form.namedItem("mode").value = spec.changeFilter.mode;
  }
  refreshData();
}

export async function open() {
  buildFilters();
  await Promise.all([loadPresets(), updateData()]);
}

/**
 * Shows what has been collected by now, and leaves everything that the user chose as it is.
 * In the background, a range that is being marked on the chart comes first.
 */
async function updateData({ background = false } = {}) {
  own.runId = state.runId;
  const monitors = await api("/api/monitors");
  state.monitors = monitors;
  const empty = monitors.length === 0;
  $("#data-empty").hidden = !empty;
  $("#data-layout").hidden = empty;
  $("#preset-form").hidden = empty;
  if (empty) return;
  const box = $("#filter-monitors");
  const chosen = new Map($$("input", box).map((i) => [Number(i.value), i.checked]));
  const fresh = !monitors.some((m) => chosen.has(m.monitorId)); // the first visit, or another data source
  const all = fresh || [...chosen.values()].every(Boolean);
  box.replaceChildren(...monitors.map((m) => {
    const name = `${m.machineName || ""} ${m.monitorName || ""}`.trim() || t("monitor.name", { id: m.monitorId });
    return checkbox("monitor", m.monitorId, `${name} (${m.monitorId})`, chosen.get(m.monitorId) ?? all);
  }));
  await refreshData({ force: true, background });
}

function scheduleRefresh() {
  $("#change-options").hidden = !$("#filters").elements.namedItem("changeOnly").checked;
  clearTimeout(own.refreshTimer);
  own.refreshTimer = setTimeout(refreshData, 300);
}

function showDataProblem(text) {
  const box = $("#data-problem");
  box.textContent = text ? sentence(serverText(text)) : "";
  box.hidden = !text;
}

async function refreshData({ force = false, background = false } = {}) {
  $("#change-options").hidden = !$("#filters").elements.namedItem("changeOnly").checked;
  const spec = currentSpec();
  const key = JSON.stringify(spec);
  // a blur after typing fires "change" again; redrawing then would wipe a chart selection in progress
  if (!force && key === own.lastSpec) return;
  own.lastSpec = key;
  const token = ++own.token;
  syncChartPickers(spec);
  try {
    const [preview, exclusions] = await Promise.all([
      api("/api/dataset/preview", { method: "POST", body: { spec, limit: 100 } }),
      api(`/api/exclusions?monitors=${spec.monitorIds.join(",")}`),
    ]);
    if (token !== own.token) return;
    showDataProblem(null);
    own.exclusions = exclusions;
    renderFunnel(preview.stats, spec);
    renderPreview(preview);
    renderExclusions();
    $("#export-button").disabled = preview.stats.written === 0;
    await loadDataChart(spec, background);
  } catch (e) {
    if (token !== own.token) return;
    own.lastSpec = null;
    $("#export-button").disabled = true; // it would save something else than the tab shows
    if (!(e instanceof ApiError) || e.status !== 400) throw e;
    showDataProblem(e.message);
  }
}

function renderFunnel(s, spec) {
  const steps = [{ label: t("funnel.read"), value: s.read, kind: "total" }];
  if (spec.applyManualExclusions) steps.push({ label: t("funnel.manual"), value: s.excludedManually, kind: "removed" });
  if (spec.rules.length) steps.push({ label: t(spec.rules.length === 1 ? "funnel.rule" : "funnel.rules"), value: s.excludedByRules, kind: "removed" });
  if (spec.sampling !== "raw") steps.push({ label: t(`funnel.${spec.sampling}`), value: s.afterSampling, kind: "total" });
  if (spec.dropIncomplete) steps.push({ label: t("funnel.incomplete"), value: s.droppedIncomplete, kind: "removed" });
  if (spec.changeFilter) steps.push({ label: t("funnel.unchanged"), value: s.droppedUnchanged, kind: "removed" });
  steps.push({ label: t("funnel.result", { count: spec.features.length + 2 }), value: s.written, kind: "result" });

  const scale = Math.max(1, s.read);
  $("#funnel").replaceChildren(...steps.map((step) => {
    const li = document.createElement("li");
    li.className = `step ${step.kind}`;
    const label = document.createElement("span");
    label.className = "step-label";
    label.textContent = step.label;
    const bar = document.createElement("span");
    bar.className = "step-bar";
    const fill = document.createElement("span");
    fill.style.width = `${Math.min(100, (100 * step.value) / scale)}%`;
    bar.appendChild(fill);
    const value = document.createElement("span");
    value.className = "step-value";
    value.textContent = (step.kind === "removed" ? "− " : "") + formatCount(step.value);
    li.append(label, bar, value);
    return li;
  }));
}

function renderPreview(preview) {
  const head = document.createElement("tr");
  preview.columns.forEach((c, i) => {
    const th = document.createElement("th");
    th.scope = "col";
    th.textContent = i === 0 ? t("preview.time") : i === 1 ? t("preview.monitor") : c;
    if (i > 1) { th.title = featureName(c); th.className = "num"; }
    head.appendChild(th);
  });
  $("#preview thead").replaceChildren(head);
  $("#preview tbody").replaceChildren(...preview.rows.map((row) => {
    const tr = document.createElement("tr");
    row.forEach((v, i) => {
      const td = document.createElement("td");
      td.textContent = i === 0 ? v.slice(0, 16).replace("T", " ") : i === 1 ? v : formatNumber(v, 3);
      if (i > 1) td.className = "num";
      tr.appendChild(td);
    });
    return tr;
  }));
  const total = preview.stats.written;
  $("#preview-caption").textContent = total === 0 ? t("preview.empty")
    : preview.truncated ? t("preview.first", { shown: formatCount(preview.rows.length), total: formatCount(total) })
      : t("preview.all", { total: formatCount(total) });
}

// ── Data chart and manual exclusions ──────────────────────────────────────

function monitorLabel(id) {
  const m = state.monitors.find((x) => x.monitorId === id);
  return m ? `${m.machineName || ""} ${m.monitorName || ""}`.trim() || String(id) : String(id);
}

function syncChartPickers(spec) {
  const fill = (select, values, label) => {
    const previous = select.value;
    select.replaceChildren(...values.map((v) => new Option(label(v), v)));
    if (values.map(String).includes(previous)) select.value = previous;
  };
  fill($("#chart-monitor"), spec.monitorIds, (id) => `${monitorLabel(id)} (${id})`);
  fill($("#chart-feature"), spec.features, featureName);
}

function hatchPattern(ctx) {
  const tile = document.createElement("canvas");
  tile.width = tile.height = 8;
  const g = tile.getContext("2d");
  g.strokeStyle = "rgba(194, 64, 44, 0.55)";
  g.lineWidth = 1.2;
  g.beginPath();
  g.moveTo(-1, 9); g.lineTo(9, -1);
  g.stroke();
  return ctx.createPattern(tile, "repeat");
}

/** Whether a range is being marked, from pressing the mouse button until it is excluded or cancelled. */
function markingRange() {
  return Boolean(own.pending || $("#data-chart:active"));
}

async function loadDataChart(spec = currentSpec(), background = false) {
  const token = ++own.chartToken;
  const monitorId = Number($("#chart-monitor").value);
  const feature = $("#chart-feature").value;
  if (!background) cancelExclusion();
  if (!monitorId || !feature) {
    if (own.chart) { own.chart.destroy(); own.chart = null; }
    $("#data-chart-note").textContent = t("dataChart.pick");
    return;
  }
  const width = Math.max(300, $("#data-chart").getBoundingClientRect().width || 700);
  const series = await api("/api/dataset/series", {
    method: "POST", body: { spec, monitorId, plot: [feature], points: Math.min(1500, Math.round(width)) },
  });
  if (token !== own.chartToken) return; // something else was chosen in the meantime
  if (background && markingRange()) {
    own.runId = null; // the next look tries again
    return;
  }
  const ranges = own.exclusions.filter((e) => e.monitorId === monitorId)
    .map((e) => [Date.parse(e.from) / 1000, Date.parse(e.to) / 1000]);
  $("#data-chart-note").textContent = (series.sourceRows === 0 ? t("dataChart.noRows")
    : series.sourceRows > series.times.length
      ? t("dataChart.averaged", { rows: formatCount(series.sourceRows), points: formatCount(series.times.length) })
      : t("dataChart.rows", { rows: formatCount(series.sourceRows) }))
    + t(ranges.length ? "dataChart.dragHatched" : "dataChart.drag");

  let pattern;
  const opts = {
    width,
    height: 260,
    cursor: { drag: { x: true, y: false, setScale: false } },
    select: { show: true },
    scales: { x: { time: true } },
    legend: { show: true },
    series: [{ label: t("chart.time"), value: timeValue }, { label: featureName(feature), stroke: "#0e6a86", width: 1.5, value: (u, v) => formatNumber(v, 3) }],
    axes: [
      { stroke: "#56656c", grid: { stroke: "#dde3e2" }, values: timeTicks },
      { stroke: "#56656c", grid: { stroke: "#dde3e2" }, values: numberTicks },
    ],
    hooks: {
      drawClear: [(u) => {
        if (!ranges.length) return;
        pattern = pattern || hatchPattern(u.ctx);
        const { left, top, width: w, height } = u.bbox;
        u.ctx.save();
        u.ctx.fillStyle = pattern;
        ranges.forEach(([from, to]) => {
          const x0 = Math.max(left, u.valToPos(from, "x", true));
          const x1 = Math.min(left + w, u.valToPos(to, "x", true));
          if (x1 > x0) u.ctx.fillRect(x0, top, Math.max(2, x1 - x0), height);
        });
        u.ctx.restore();
      }],
      setSelect: [(u) => {
        if (u.select.width < 4) return;
        const from = u.posToVal(u.select.left, "x");
        const to = u.posToVal(u.select.left + u.select.width, "x");
        offerExclusion(monitorId, new Date(Math.floor(from / 60) * 60000), new Date(Math.ceil(to / 60) * 60000));
      }],
    },
  };
  if (own.chart) own.chart.destroy();
  // break the line inside excluded ranges instead of drawing straight across the missing rows
  const times = series.times.slice();
  const values = series.values[0].slice();
  if (spec.applyManualExclusions) {
    ranges.forEach(([from, to]) => {
      const mid = (from + to) / 2;
      const at = times.findIndex((t) => t > mid);
      if (at > 0) { times.splice(at, 0, mid); values.splice(at, 0, null); }
    });
  }
  own.chart = new uPlot(opts, [times, values], $("#data-chart"));
}

function offerExclusion(monitorId, from, to) {
  own.pending = { monitorId, from, to };
  $("#exclude-range").textContent = t("exclude.range", { monitor: `${monitorLabel(monitorId)} (${monitorId})`, from: formatUtc(from), to: formatUtc(to) });
  $("#exclude-form").hidden = false;
  $("#exclude-reason").focus();
}

function cancelExclusion() {
  own.pending = null;
  $("#exclude-form").hidden = true;
  $("#exclude-reason").value = "";
  if (own.chart) own.chart.setSelect({ left: 0, top: 0, width: 0, height: 0 }, false);
}

async function saveExclusion(event) {
  event.preventDefault();
  const pending = own.pending;
  const reason = $("#exclude-reason").value.trim();
  if (!pending) return;
  if (!reason) { $("#exclude-reason").classList.add("invalid"); $("#exclude-reason").focus(); return; }
  $("#exclude-reason").classList.remove("invalid");
  try {
    await api("/api/exclusions", {
      method: "POST",
      body: { monitorId: pending.monitorId, from: pending.from.toISOString(), to: pending.to.toISOString(), reason },
    });
    cancelExclusion();
    await refreshData({ force: true });
  } catch (e) {
    if (e instanceof ApiError) showDataProblem(e.message); else throw e;
  }
}

function renderExclusions() {
  const rows = own.exclusions.map((e) => {
    const tr = document.createElement("tr");
    const cells = [`${monitorLabel(e.monitorId)} (${e.monitorId})`, formatUtc(new Date(e.from)), formatUtc(new Date(e.to)), e.reason];
    cells.forEach((text, i) => {
      const td = document.createElement("td");
      td.textContent = text;
      if (i === 3) td.className = "note";
      tr.appendChild(td);
    });
    const td = document.createElement("td");
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "link";
    remove.textContent = t("exclusions.include");
    remove.addEventListener("click", async () => {
      await api(`/api/exclusions/${e.id}`, { method: "DELETE" });
      await refreshData({ force: true });
    });
    td.appendChild(remove);
    tr.appendChild(td);
    return tr;
  });
  if (!rows.length) {
    const tr = document.createElement("tr");
    const td = document.createElement("td");
    td.colSpan = 5;
    td.className = "note";
    td.textContent = t("exclusions.empty");
    tr.appendChild(td);
    rows.push(tr);
  }
  $("#exclusions tbody").replaceChildren(...rows);
}

// ── Export and presets ────────────────────────────────────────────────────

/** The app's window asks where to put the file. Resolves to null if the user cancels. */
async function saveDataset(request) {
  const file = await api("/api/dataset/save", { method: "POST", body: request });
  return file.saved ? file : null;
}

async function downloadDataset(request) {
  const response = await fetch("/api/dataset/export", {
    method: "POST",
    credentials: "same-origin",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(request),
  });
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new ApiError(response.status, body);
  }
  const name = (/filename="([^"]+)"/.exec(response.headers.get("Content-Disposition") || "") || [])[1] || "dataset.csv";
  const blob = await response.blob();
  const link = document.createElement("a");
  link.href = URL.createObjectURL(blob);
  link.download = name;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(link.href), 10000);
  return { name, bytes: blob.size };
}

async function exportCsv(event) {
  event.preventDefault();
  const result = $("#export-result");
  const button = $("#export-button");
  const request = { spec: currentSpec(), format: EXPORT_FORMATS[$("#export-format").value] };
  button.disabled = true;
  result.className = "result";
  result.textContent = t("export.preparing");
  try {
    const file = await (state.window ? saveDataset(request) : downloadDataset(request));
    result.className = "result ok";
    result.textContent = file
      ? t(state.window ? "export.saved" : "export.done", { name: file.name, size: formatCount(file.bytes / 1024) }) : "";
  } catch (e) {
    result.className = "result bad";
    result.textContent = e instanceof ApiError ? sentence(serverText(e.message)) : t("export.failed");
  } finally {
    button.disabled = false;
  }
}

async function loadPresets(selected) {
  own.presets = await api("/api/presets");
  const select = $("#preset-select");
  const options = own.presets.map((p) => new Option(p.name, p.name));
  select.replaceChildren(...(options.length ? options : [new Option(t("presets.none"), "")]));
  if (selected) select.value = selected;
  $("#preset-load").disabled = $("#preset-delete").disabled = options.length === 0;
}

async function savePreset(event) {
  event.preventDefault();
  const name = $("#preset-name").value.trim();
  if (!name) { $("#preset-name").classList.add("invalid"); $("#preset-name").focus(); return; }
  $("#preset-name").classList.remove("invalid");
  try {
    await api("/api/presets", { method: "POST", body: { name, spec: currentSpec() } });
    $("#preset-name").value = "";
    await loadPresets(name);
  } catch (e) {
    if (e instanceof ApiError) showDataProblem(e.message); else throw e;
  }
}

function loadPreset() {
  const preset = (own.presets || []).find((p) => p.name === $("#preset-select").value);
  if (preset) applySpec(preset.spec);
}

async function deletePreset() {
  const name = $("#preset-select").value;
  if (!name) return;
  await api(`/api/presets?name=${encodeURIComponent(name)}`, { method: "DELETE" });
  await loadPresets();
}

/** Shows new data, unless the user is in the middle of something. */
export async function look() {
  const busy = markingRange() || $$("#filters input").some(halfTyped);
  if (own.runId !== state.runId && !busy) await updateData({ background: true });
}

export function resized() {
  loadDataChart();
}
