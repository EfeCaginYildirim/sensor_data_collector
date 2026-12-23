// The Collect tab: starting a run, watching it on the paper, and what earlier ones did.

import { formatClock, formatCount, formatDay, formatMoment, formatNumber, plural, serverText, t } from "./i18n.js";
import { $, $$, api, el, featureName, known, loadStatus, monitorName, nextCollection, reportError, seconds, sentence, setContent, setText, state, symbol } from "./page.js";
import { Sheet, Strip, valueScale } from "./strips.js";

const DAY = 86400;
const FEATURE = "VRMSX"; // what the lines show
const TITLES = { PARTIAL: "result.PARTIAL", FAILED: "collect.failed", INVALID_SETTINGS: "collect.notStarted" };
const SYMBOLS = { SUCCESS: "okay", COLLECTED: "okay", UP_TO_DATE: "okay", PARTIAL: "caution", FAILED: "warning" };

const rows = new Map(); // the strip of each monitor with its name, reading and line, by the monitor's id
let sheet;
let runs = null; // the finished ones, the last one first; null until they have been loaded
let shownRun = null;
let drawn = ""; // the progress that the strips show
let token = 0;

/** @param show opens a tab */
export function start(show) {
  $$('[data-action="collect"]').forEach((b) => b.addEventListener("click", () => collectNow(show)));
  sheet = new Sheet($("#collect-sheet"));
}

async function collectNow(show) {
  try {
    await api("/api/runs", { method: "POST" });
    await loadStatus();
    show("collect");
  } catch (e) {
    show("collect"); // which also says it if the settings are incomplete
    if (e.status >= 500) reportError(e);
  }
}

export async function open() {
  runs = null; // anything may have changed, even where the data comes from
  rows.clear();
  await look();
}

export async function look() {
  const mine = ++token;
  const p = await api("/api/progress");
  p.running = p.running || state.status.running; // it has ended when its result has been saved, too
  try {
    await loadNews(p);
  } finally {
    if (mine === token && runs) draw(p);
  }
}

// ── What is shown ────────────────────────────────────────────────────────

const monitorOf = (id) => state.monitors.find((m) => m.monitorId === id) || {};
const highest = (times) => times.reduce((a, b) => (b > a ? b : a), 0);
const latest = () => highest(state.monitors.map((m) => seconds(m.collectedUntil) || 0));

/** This run, if it has been saved. */
const runOf = (p) => runs.find((r) => r.runId === p.runId);

/** How the last run ended, which may have been before the app was started. */
function lastRun(p) {
  const run = runOf(p);
  if (p.lastStatus && !(run && run.status === p.lastStatus)) return { status: p.lastStatus, failure: p.lastSummary }; // it was never saved
  return run || runs[0] || {};
}

/** The monitors of this run, or else all that have been collected. */
const monitorsOf = (p) => (p.running || runOf(p) ? p.monitors : state.monitors.map(({ monitorId }) => ({ monitorId, chunks: [] })));

/** The last 90 days, or everything that the run fetches if that is more. */
function span(p) {
  const chunks = monitorsOf(p).map((m) => m.chunks).filter((c) => c.length);
  const to = highest([latest(), ...chunks.map((c) => seconds(c[c.length - 1].to))]) || Date.now() / 1000;
  const from = Math.floor(to / DAY - 90) * DAY; // whole days, so that the lines need not be loaded again every time
  return { from: chunks.reduce((first, c) => Math.min(first, seconds(c[0].from)), from), to };
}

function rowOf(id) {
  if (!rows.has(id)) {
    const [name, reading] = [el("div", { className: "name" }, el("span", {})), el("div", { className: "reading" })];
    const trouble = el("p", { className: "trouble", hidden: true });
    const strip = new Strip(name, reading);
    strip.element.append(trouble);
    rows.set(id, { name: name.firstChild, reading, trouble, strip });
  }
  return rows.get(id);
}

// ── Loading ──────────────────────────────────────────────────────────────

/** Loads the list of runs when one has ended, and the lines of the monitors that a run is done with. */
async function loadNews(p) {
  const run = state.runId;
  if (!runs || shownRun !== run) {
    [state.monitors, runs] = await Promise.all([api("/api/monitors"), api("/api/runs?limit=20")]);
    if (!runOf(p)) rows.clear(); // the lines may be from the source that was chosen before
    shownRun = run;
    drawn = "";
    drawRuns();
  }
  const { from } = span(p);
  const old = monitorsOf(p).filter((m) => {
    const row = rowOf(m.monitorId);
    return !row.line || row.from !== from || (m.state === "done" && row.run !== p.runId);
  });
  if (!old.length) return;
  const ids = old.map((m) => m.monitorId);
  const start = new Date(1000 * from).toISOString();
  const lines = await api(`/api/strips?feature=${FEATURE}&points=400&from=${start}&monitors=${ids}`);
  if (ids.some((id) => !monitorOf(id).monitorId)) state.monitors = await api("/api/monitors"); // the first run brings their names
  old.forEach((m) => Object.assign(rowOf(m.monitorId), {
    line: lines.find((line) => line.monitorId === m.monitorId), from, run: m.state === "done" ? p.runId : null,
  }));
  drawn = "";
}

// ── Drawing ──────────────────────────────────────────────────────────────

function draw(p) {
  drawHead(p);
  const progress = JSON.stringify(p);
  if (progress === drawn) return;
  drawn = progress;
  const { failure } = p.running ? {} : lastRun(p);
  const monitors = monitorsOf(p);
  const { from, to } = span(p);
  const scale = valueScale(monitors.flatMap((m) => (rowOf(m.monitorId).line || { values: [] }).values));
  $("#collect-sheet").hidden = monitors.length === 0;
  sheet.show(from, to, monitors.map((m) => {
    const { name, reading, trouble, strip, line } = rowOf(m.monitorId);
    const [mark, word, detail] = situation(m, p);
    setContent(name, ...monitorName(m.monitorId));
    setContent(reading, el("span", { className: "about" }, symbol(mark), el("span", {},
      el("span", { textContent: word }), el("span", { className: "detail", textContent: detail }))));
    const error = m.error && !failure ? sentence(serverText(m.error)) : ""; // what stopped the whole run is said once
    setText(trouble, error);
    trouble.hidden = !error;
    strip.set({ ...line, scale, marks: boxes(m, p) });
    return strip;
  }));
  sheet.scale.textContent = featureName(FEATURE);
}

function drawHead(p) {
  const run = lastRun(p);
  let title;
  let meta;
  if (p.running) {
    title = p.chunksTotal > 1 ? plural("collect.progress", p.chunksDone, { total: formatCount(p.chunksTotal) }) : t("collect.busy");
    meta = p.chunksTotal ? t("collect.since", { date: formatDay(firstDay(p)) }) : t("collect.lede");
  } else {
    title = t(TITLES[run.status] || (latest() ? "collect.until" : "collect.nothing"), { time: formatMoment(new Date(1000 * latest())) });
    meta = run.status === "INVALID_SETTINGS" ? t("collect.fix") : `${explanation(run)} ${nextCollection()}`;
  }
  setText($("#collect-title"), title);
  setText($("#collect-meta"), meta);
  setText($("#collect-result"), p.running ? "" : title); // read out at the end
  $("#collect-button").disabled = p.running;
  setText($("#collect-button"), t(p.running ? "collect.busy" : "action.collect"));
  const percent = p.chunksTotal ? Math.round((p.chunksDone / p.chunksTotal) * 100) : 0;
  $("#meter").classList.toggle("idle", !p.running);
  $("#meter").setAttribute("aria-valuenow", percent);
  $("#meter div").style.width = `${percent}%`;
  const report = p.running ? "" : run.summary || run.failure || "";
  $("#report").hidden = !report;
  setText($("#report pre"), report);
}

const firstDay = (p) => new Date(p.monitors.flatMap((m) => m.chunks.slice(0, 1)).map((c) => c.from).sort()[0]);

function explanation(run) {
  if (!TITLES[run.status]) return t("collect.lede");
  return run.failure ? sentence(serverText(run.failure))
    : t("collect.gaps", { count: formatCount(run.monitorsFailed), total: formatCount(run.monitorsTotal) });
}

/** What a run did or does with a monitor, or until when it has been collected: a symbol, a word and a detail. */
function situation(m, p) {
  if (m.outcome) return [SYMBOLS[m.outcome], known(`result.${m.outcome}`, m.outcome), m.outcome === "FAILED" ? "" : plural("collect.new", m.newRows)];
  if (p.running) {
    const done = m.chunks.filter((c) => c.state === "done" || c.state === "failed").length;
    return [m.state === "fetching" ? "busy" : "normal", t(m.state === "fetching" ? "collect.fetching" : "collect.waiting"),
      m.chunks.length > 1 ? plural("collect.ranges", done, { total: formatCount(m.chunks.length) }) : ""];
  }
  const { collectedUntil } = monitorOf(m.monitorId);
  return collectedUntil ? ["okay", t("result.COLLECTED"), t("collect.upTo", { time: formatMoment(new Date(collectedUntil)) })]
    : ["normal", t("monitor.notYet"), ""];
}

/** The time ranges that a run has not collected (yet). */
function boxes({ chunks, outcome }, { running }) {
  if (outcome === "FAILED" || outcome === "PARTIAL") { // nothing is saved from the first one that failed
    const missing = outcome === "PARTIAL" ? chunks.slice(chunks.findIndex((c) => c.state === "failed")) : chunks;
    return missing.length ? [box("failed", t("collect.missing"), missing[0], missing[missing.length - 1])] : [];
  }
  if (outcome || !running) return [];
  const groups = []; // neighbours in the same state
  chunks.forEach((c) => {
    const group = groups[groups.length - 1];
    if (group && group[0].state === c.state) group.push(c); else groups.push([c]);
  });
  return groups.map((group) => {
    const [first, last] = [group[0], group[group.length - 1]];
    if (first.state === "waiting") return box("waiting", t("collect.waiting"), first, last);
    if (first.state === "done") return box("fetched", t("collect.fetched"), first, last);
    if (first.state === "failed") return box("failed", t("result.FAILED"), first, last);
    return box("fetching", t("collect.fetchingRange", { from: formatDay(new Date(first.from)), to: formatDay(new Date(last.to)) }), first, last);
  });
}

const box = (className, text, first, last) => ({ className, text, from: seconds(first.from), to: seconds(last.to) });

function drawRuns() {
  $("#runs").hidden = runs.length === 0;
  $("#runs tbody").replaceChildren(...runs.map((r) => {
    const cell = (text, className = "") => el("td", { className, textContent: text });
    const result = cell(known(`result.${r.status}`, r.status));
    if (r.status !== "SUCCESS") result.prepend(symbol(SYMBOLS[r.status] || "warning"));
    if (r.failure) result.append(el("span", { className: "detail", textContent: sentence(serverText(r.failure)) }));
    const start = new Date(r.startedAt);
    return el("tr", {}, cell(`${formatDay(start)}, ${formatClock(start)}`), result, // with a space for a line break
      cell(t("runs.seconds", { seconds: formatNumber(r.elapsedMs / 1000, 1) }), "num"), cell(formatCount(r.newRows), "num"),
      cell(r.monitorsFailed ? t("runs.failed", { failed: r.monitorsFailed, total: r.monitorsTotal }) : t("runs.none"), "num"));
  }));
}
