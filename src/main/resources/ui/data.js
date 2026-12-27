// The Data tab: what the selection contains, on strips and as a table, leaving time ranges out, and exporting.

import { formatCount, formatMoment, formatNumber, plural, serverText, t } from "./i18n.js";
import { $, api, ApiError, el, featureName, monitorLabel, monitorName, seconds, sentence, setContent, setText, showProblem, state, symbol } from "./page.js";
import * as selection from "./selection.js";
import { Sheet, Strip, valueScale } from "./strips.js";

const DAY = 86400;
const EXPORT_FORMATS = {
  comma: { separator: "comma", decimal: "." },
  semicolon: { separator: "semicolon", decimal: "," },
  tab: { separator: "tab", decimal: "." },
};

const rows = new Map(); // the strip of each monitor with its name and reading, by the monitor's id
let sheet;
let form; // for leaving out a time range; it is below the strip of this monitor:
let openId = null;
let exclusions = [];
let shown = null; // the selection that the tab shows, as JSON; null if it could not be loaded
let shownRun = null;
let token = 0;
let timer;

// ── Loading ──────────────────────────────────────────────────────────────

export async function open() {
  await Promise.all([selection.loadPresets(), update()]);
}

/** Shows new data, unless the user is in the middle of something. */
export async function look() {
  if (shownRun !== state.runId && !sheet.dragging && !selection.isBeingTyped()) await update({ background: true });
}

export const resized = () => selection.placeMenu();

/** Shows what has been collected by now, and leaves everything that the user chose as it is. */
async function update({ background = false } = {}) {
  shownRun = state.runId;
  state.monitors = await api("/api/monitors");
  $("#data-empty").hidden = state.monitors.length > 0;
  $("#data-content").hidden = state.monitors.length === 0;
  if (!state.monitors.length) return;
  selection.offerMonitors();
  await refresh({ force: true, background });
}

/** Shows what the selection contains now. */
async function refresh({ force = false, background = false } = {}) {
  const spec = selection.spec();
  const feature = offerColumns(spec);
  const wanted = JSON.stringify([spec, feature]);
  if (!force && wanted === shown) return; // leaving a field after typing fires "change" again
  shown = wanted;
  const mine = ++token;
  $("#export-form").setAttribute("aria-busy", true);
  const post = (path, body) => api(`/api/dataset/${path}`, { method: "POST", body: { spec, ...body } });
  try {
    const [preview, ranges, strips] = await Promise.all([
      post("preview", { limit: 100 }),
      api(`/api/exclusions?monitors=${spec.monitorIds}`),
      post("strips", { feature, points: Math.min(1500, Math.max(300, Math.round(sheet.axis.clientWidth))) }),
    ]);
    if (mine !== token) return;
    if (background && sheet.dragging) {
      shownRun = null; // the next look tries again
      return;
    }
    exclusions = ranges;
    showProblem($("#data-problem"), "");
    if (!background) say("");
    selection.show(preview.stats);
    drawStrips(spec, feature, preview.stats, strips);
    showPreview(preview);
    showTotal(spec, preview);
  } catch (e) {
    if (mine !== token) return;
    shown = null;
    $("#export-button").disabled = true; // it would export something else than the tab shows
    if (e.status !== 400) throw e;
    showProblem($("#data-problem"), e.message);
  } finally {
    if (mine === token) $("#export-form").setAttribute("aria-busy", false);
  }
}

/** Offers the selected columns for the strips and returns the one to show. */
function offerColumns({ features }) {
  const list = $("#data-feature");
  const before = list.value;
  if (features.length) setContent(list, ...features.map((f) => new Option(featureName(f, true), f)));
  if (features.includes(before)) list.value = before;
  return list.value;
}

// ── Strips ───────────────────────────────────────────────────────────────

const rangesOf = (id) => exclusions.filter((e) => e.monitorId === id);

function rowOf(id) {
  if (!rows.has(id)) {
    const name = el("button", { type: "button", className: "name", onclick: () => (openId === id ? closeForm() : openForm(id)) });
    name.setAttribute("aria-expanded", false);
    const reading = el("div", { className: "reading" });
    rows.set(id, { name, reading, strip: new Strip(name, reading) });
  }
  return rows.get(id);
}

/** The time range of the paper: that of the selected samples, or without any the one that was asked for. */
function span({ first, last }, spec) {
  const from = seconds(first || spec.from) || Date.now() / 1000 - 90 * DAY;
  return { from, to: Math.max(from + DAY / 24, seconds(last || spec.to) || Date.now() / 1000) };
}

function drawStrips(spec, feature, stats, lines) {
  const { from, to } = span(stats, spec);
  const scale = valueScale(lines.flatMap((line) => [line.latest, ...line.values]));
  const applied = spec.applyManualExclusions;
  const strips = lines.map((line) => {
    const id = line.monitorId;
    const ranges = rangesOf(id).filter((e) => seconds(e.from) <= to && seconds(e.to) > from);
    const { name, reading, strip } = rowOf(id);
    setContent(name, el("span", {}, ...monitorName(id)), symbol("chevron"));
    setContent(reading, strip.value, el("span", { className: "rows" },
      el("span", { className: "detail", textContent: plural("data.rows", line.sourceRows) }), ...(applied ? wayBack(id, ranges) : [])));
    strip.set({
      ...line, scale, now: line.latest, text: `${monitorLabel(id)}, ${featureName(feature)}`, pauses: !spec.changeFilter,
      marks: ranges.map((e) => ({
        from: seconds(e.from), to: seconds(e.to), text: e.reason, className: applied ? "excluded" : "kept", beside: ranges.length === 1,
      })),
      breaks: applied ? ranges.map((e) => (seconds(e.from) + seconds(e.to)) / 2) : [],
    });
    return strip;
  });
  if (openId !== null && !lines.some((line) => line.monitorId === openId)) closeForm();
  sheet.show(from, to, strips);
  sheet.scale.textContent = t("sheet.scale", { low: scale.ends[0], high: scale.ends[1] });
  const averaged = lines.some((line) => line.sourceRows > line.times.length);
  setText($("#data-hint"), averaged ? `${t("data.averaged")} ${t("data.drag")}` : t("data.drag"));
  if (openId !== null) showRanges();
}

const link = (properties) => el("button", { type: "button", className: "link", ...properties });
const includeButton = ({ id }) => link({ value: id, textContent: t("exclusions.include"), onclick: include });

/** Next to a strip: the button that includes its only excluded time range again, or the one that leads to all of them. */
function wayBack(id, ranges) {
  if (ranges.length < 2) return ranges.map(includeButton);
  return [link({ textContent: plural("exclusions.count", ranges.length), onclick: () => openForm(id) })];
}

// ── Leaving time ranges out ──────────────────────────────────────────────

const inputs = () => ["#exclude-from", "#exclude-to", "#exclude-reason"].map((input) => $(input, form));
const written = (time) => new Date(time * 1000).toISOString().slice(0, 16).replace("T", " "); // 2025-09-01 14:30

/** The time in a field, or NaN. */
function timeIn(input) {
  const text = input.value.trim().replace(/ +/, " ");
  const time = seconds(`${text.replace(" ", "T")}Z`);
  return !Number.isNaN(time) && written(time) === text ? time : NaN;
}

/** Opens the form below a strip, for a time range that the user has marked or is going to write. */
function openForm(id, from, to) {
  if (openId !== id) {
    closeForm();
    openId = id;
    const { name, strip } = rowOf(id);
    name.setAttribute("aria-expanded", true);
    strip.element.classList.add("marked");
    strip.element.append(form);
    form.setAttribute("aria-label", monitorLabel(id));
    form.hidden = false;
  }
  if (from) {
    const [first, last, reason] = inputs();
    first.value = written(from);
    last.value = written(to);
    reason.focus();
  }
  showRanges();
}

function closeForm() {
  if (openId === null) return;
  const { name, strip } = rowOf(openId);
  openId = null;
  name.setAttribute("aria-expanded", false);
  strip.element.classList.remove("marked");
  strip.select(null);
  form.hidden = true;
  form.reset();
  showMistake(null);
}

/** Lists the excluded time ranges of the open strip, and shows on the strip the one that is being written. */
function showRanges() {
  const moment = (time) => formatMoment(new Date(time), true);
  const ranges = rangesOf(openId);
  setContent($("#ranges", form), ...ranges.map((e) => el("li", {},
    el("span", { textContent: t("exclude.range", { from: moment(e.from), to: moment(e.to), reason: e.reason }) }), includeButton(e))));
  $("#ranges", form).hidden = ranges.length === 0;
  const [from, to] = inputs().map(timeIn);
  rowOf(openId).strip.select(from < to ? from : null, to);
}

/** Says what is wrong with the form and leads to that field; without one, everything is fine. */
function showMistake(input, message = "") {
  inputs().forEach((i) => i.setAttribute("aria-invalid", i === input));
  showProblem($("#exclude-problem", form), message);
  if (input) input.focus();
}

async function leaveOut(event) {
  event.preventDefault();
  const monitorId = openId;
  const [first, last, reason] = inputs();
  const wrong = [first, last].find((input) => Number.isNaN(timeIn(input)));
  if (wrong) {
    showMistake(wrong, t("exclude.badTime", { example: written(sheet.from) }));
    return;
  }
  if (!reason.value.trim()) {
    showMistake(reason, t("exclude.noReason"));
    return;
  }
  const [from, to] = [first, last].map((input) => new Date(1000 * timeIn(input)).toISOString());
  try {
    await api("/api/exclusions", { method: "POST", body: { monitorId, from, to, reason: reason.value.trim() } });
  } catch (e) {
    if (e.status !== 400) throw e;
    showMistake(last, e.message);
    return;
  }
  closeForm();
  rowOf(monitorId).name.focus();
  await refresh({ force: true });
}

async function include(event) {
  const { value } = event.currentTarget;
  rowOf(exclusions.find((e) => String(e.id) === value).monitorId).name.focus(); // the button will be gone
  await api(`/api/exclusions/${value}`, { method: "DELETE" });
  await refresh({ force: true });
}

// ── Preview and total ────────────────────────────────────────────────────

/** As many decimals as these values have, but not more than three. */
const digitsOf = (values) => [0, 1, 2].find((n) => values.every((v) => v === null || Math.abs(v - Number(v.toFixed(n))) < 1e-9)) ?? 3;

function showPreview({ columns, rows: lines, stats, truncated }) {
  const names = [t("preview.time"), t("preview.monitor"), ...columns.slice(2).map((f) => featureName(f, true))];
  const digits = columns.map((c, i) => (i < 2 ? 0 : digitsOf(lines.map((line) => line[i]))));
  const kind = (i) => (i < 2 ? "" : "num");
  const written = (value, i) => { // the time, the monitor, and then the values
    if (i === 0) return value.slice(0, 16).replace("T", " ");
    return i === 1 ? value : formatNumber(value, digits[i]);
  };
  $("#preview thead").replaceChildren(el("tr", {}, ...columns.map((code, i) =>
    el("th", { scope: "col", className: kind(i) }, names[i], el("span", { className: "code", textContent: code })))));
  $("#preview tbody").replaceChildren(...lines.map((line) =>
    el("tr", {}, ...line.map((value, i) => el("td", { className: kind(i), textContent: written(value, i) })))));
  const total = formatCount(stats.written);
  const title = truncated ? t("preview.first", { shown: formatCount(lines.length), total }) : t("preview.all", { total });
  setText($("#preview-title"), stats.written ? title : t("preview.empty"));
}

/** Says how much would be exported, and what the steps of the selection did with the samples. */
function showTotal(spec, { columns, stats }) {
  const steps = [
    ...(stats.excludedManually ? [plural("funnel.manual", stats.excludedManually)] : []),
    ...(spec.rules.length ? [plural("funnel.rules", stats.excludedByRules)] : []),
    ...(spec.sampling === "raw" ? [] : [plural(`funnel.${spec.sampling}`, stats.afterSampling)]),
    ...(spec.dropIncomplete ? [t("funnel.incomplete", { count: formatCount(stats.droppedIncomplete) })] : []),
    ...(spec.changeFilter ? [t("funnel.unchanged", { count: formatCount(stats.droppedUnchanged) })] : []),
  ];
  setText($("#export-total"), plural("export.sum", stats.written, { columns: columns.length }));
  setText($("#funnel"), steps.length ? `${[plural("monitor.samples", stats.read), ...steps].join(", ")}.` : t("funnel.all"));
  $("#export-button").disabled = stats.written === 0;
}

// ── Export ───────────────────────────────────────────────────────────────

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
  const file = el("a", { href: URL.createObjectURL(blob), download: name });
  document.body.append(file);
  file.click();
  file.remove();
  setTimeout(() => URL.revokeObjectURL(file.href), 10000);
  return { name, bytes: blob.size };
}

/** Says how the export is going, in the place of what it will contain. */
function say(text, failed = false) {
  setText($("#export-result"), text);
  $("#export-result").classList.toggle("bad", failed);
  $("#funnel").hidden = text !== "";
}

async function exportCsv(event) {
  event.preventDefault();
  const button = $("#export-button");
  const request = { spec: selection.spec(), format: EXPORT_FORMATS[$("#export-format").value] };
  button.disabled = true;
  say(t("export.preparing"));
  try {
    const file = await (state.window ? saveDataset(request) : downloadDataset(request));
    say(file ? t(state.window ? "export.saved" : "export.done", { name: file.name, size: formatCount(file.bytes / 1024) }) : "");
  } catch (e) {
    say(e instanceof ApiError ? sentence(serverText(e.message)) : t("export.failed"), true);
  } finally {
    button.disabled = false;
  }
}

/** Fills the menus and creates the paper. */
export function start() {
  form = $("#exclude-form");
  selection.start(() => {
    clearTimeout(timer);
    timer = setTimeout(refresh, 300);
  });
  sheet = new Sheet($("#data-sheet"), {
    utc: true,
    timeLabel: t("sheet.time"),
    onSelect: (strip, from, to) => openForm([...rows].find(([, row]) => row.strip === strip)[0], from, to),
  });
  $("#data-feature").addEventListener("change", () => refresh());
  $("#export-form").addEventListener("submit", exportCsv);
  form.addEventListener("submit", leaveOut);
  form.addEventListener("input", showRanges);
  form.addEventListener("keydown", (event) => { if (event.key === "Escape") $("#exclude-cancel", form).click(); });
  $("#exclude-cancel").addEventListener("click", () => {
    const { name } = rowOf(openId);
    closeForm();
    name.focus();
  });
}
