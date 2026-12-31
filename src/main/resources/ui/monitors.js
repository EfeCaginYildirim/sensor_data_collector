// The Monitors tab: how every monitor is doing, as a strip of one measurement, with two more below the open one.

import { formatCount, formatMoment, formatNumber, formatShort, plural, t } from "./i18n.js";
import { $, $$, api, el, featureName, monitorLabel, monitorName, nextCollection, reportError, seconds, setContent, setText, state, symbol } from "./page.js";
import { Sheet, Strip, valueScale } from "./strips.js";

const DAY = 86400;
/** The measurements that have limits, and what they are called in a monitor's status. */
const READINGS = { VRMSX: "velocityX", VRMSY: "velocityY", VRMSZ: "velocityZ", TA: "temperature" };
const ZONES = ["normal", "elevated", "caution", "warning"];
const NO_LINE = { times: [], values: [], sourceRows: 0 };

const rows = new Map(); // the strip of each monitor with its name and reading, by the monitor's id
let more = []; // the strips below the open one
let sheet;
let monitors = []; // from top to bottom
let loaded = { feature: "VRMSX", from: 0, to: 1, lines: new Map() };
let openId; // undefined until something has been opened, null once the user has closed it
let token = 0;
let shownRun = null;

// ── Readings and limits ──────────────────────────────────────────────────

const readingOf = (monitor, feature) => (monitor.status && monitor.status[READINGS[feature]]) || {};
const isNumber = (v) => typeof v === "number";

/** Where the zones of a measurement start, in ascending order, without the limits that are not known. */
function limitsOf(monitor, feature) {
  const { operational, caution, warning } = readingOf(monitor, feature);
  return [operational, caution, warning].map((value, i) => ({ zone: ZONES[i + 1], value })).filter((limit) => isNumber(limit.value));
}

/** The zone a reading is in, as its place in ZONES, or null if that cannot be said. */
function levelOf(monitor, feature) {
  const { value } = readingOf(monitor, feature);
  const limits = limitsOf(monitor, feature);
  return isNumber(value) && limits.length ? Math.max(0, ...limits.map((limit) => (value >= limit.value ? ZONES.indexOf(limit.zone) : 0))) : null;
}

/** The measurement that is closest to trouble: { feature, level }, or null without any reading. */
function worstOf(monitor) {
  return Object.keys(READINGS).map((feature) => ({ feature, level: levelOf(monitor, feature) }))
    .filter(({ level }) => level !== null).sort((a, b) => b.level - a.level)[0] || null;
}

const level = (monitor) => (monitor.worst ? monitor.worst.level : 0);
const health = (monitor) => (monitor.status && monitor.status.healthScore) ?? 101;

/** "Reaches the caution limit in about 3 to 5 weeks", with the name of the measurement if the strip shows another one. */
function forecastText({ feature, limit, from, to }, shown) {
  const params = { limit: t(`limit.${limit}`), from: formatCount(from), to: formatCount(to) };
  const text = from ? t("forecast.between", params) : plural("forecast.within", to, params);
  return feature === shown ? text : t("monitor.reading", { name: featureName(feature), value: text.charAt(0).toLowerCase() + text.slice(1) });
}

/** Those that need attention come first, the worst at the top. The others stay in the order of the machines. */
const inOrder = (all, forecasts) => all
  .map((m) => ({ ...m, worst: worstOf(m), forecast: forecasts.find((f) => f.monitorId === m.monitorId) }))
  .sort((a, b) => level(b) - level(a) || (level(a) ? health(a) - health(b) : 0));

// ── Loading ──────────────────────────────────────────────────────────────

/** Shows what has been collected by now. */
export async function open() {
  shownRun = state.runId;
  const [all, forecasts] = await Promise.all([api("/api/monitors"), loadForecasts()]);
  state.monitors = all;
  monitors = inOrder(all, forecasts);
  $("#monitors-empty").hidden = monitors.length > 0;
  $("#monitors-content").hidden = monitors.length === 0;
  if (!monitors.length) return;
  if (openId !== null && !monitors.some((m) => m.monitorId === openId)) openId = monitors[0].monitorId;
  showHead();
  await loadStrips();
}

/** The forecasts, or none if there is an error: how the monitors are doing now is more important. */
async function loadForecasts() {
  try {
    return await api("/api/forecasts");
  } catch (e) {
    reportError(e);
    return [];
  }
}

export async function look() {
  if (shownRun !== state.runId) await open(); else if (monitors.length) showHead();
}

function showHead() {
  const count = monitors.filter(level).length;
  setText($("#monitors-title"), count ? plural("monitors.attention", count, { total: formatCount(monitors.length) }) : t("monitors.calm"));
  const until = latest() ? t("monitors.until", { time: formatMoment(new Date(1000 * latest())) }) : `${t("monitor.notYet")}.`;
  setText($("#monitors-meta"), `${until} ${nextCollection()}`);
}

/** The time of the newest sample, or 0. */
const latest = () => Math.max(...monitors.map((m) => seconds(m.collectedUntil) || 0));

function strips(feature, id) {
  const days = Number($("[name='monitors-range']:checked").value);
  const points = Math.min(1500, Math.max(300, Math.round(sheet.axis.clientWidth)));
  return api(`/api/strips?feature=${feature}&points=${points}`
    + (days ? `&from=${new Date(1000 * (latest() - days * DAY)).toISOString()}` : "") + (id ? `&monitors=${id}` : ""));
}

async function loadStrips() {
  const mine = ++token;
  const feature = $("#measurement").value;
  let answer = [];
  try {
    answer = await strips(feature);
  } finally { // without an answer, the old lines must not pass for those of another measurement
    if (mine === token) {
      const first = Math.min(...answer.map((line) => line.times[0] ?? Infinity));
      const to = latest() || Date.now() / 1000;
      loaded = { feature, from: first < to ? first : to - DAY, to, lines: new Map(answer.map((line) => [line.monitorId, line])) };
      draw();
    }
  }
  if (mine === token) await loadMore();
}

/** Loads one of the further measurements of the open monitor. */
async function loadRow(row) {
  const mine = {};
  const id = openId;
  row.token = mine;
  let line = null;
  try {
    [line] = await strips(row.select.value, id);
  } finally {
    if (mine === row.token && id === openId) { // nothing else was chosen in the meantime
      row.line = line;
      sheet.redraw(prepareRow(row, monitors.find((m) => m.monitorId === id)));
    }
  }
}

async function loadMore() {
  if (openId) await Promise.all(more.map(loadRow));
}

function toggle(id) {
  openId = openId === id ? null : id;
  more.forEach((row) => { row.line = null; });
  draw();
  loadMore();
}

// ── Drawing ──────────────────────────────────────────────────────────────

function rowOf(id) {
  if (!rows.has(id)) {
    const name = el("button", { type: "button", className: "name", onclick: () => toggle(id) });
    const reading = el("div", { className: "reading" });
    rows.set(id, { name, reading, strip: new Strip(name, reading) });
  }
  return rows.get(id);
}

function draw() {
  const { feature, from, to, lines } = loaded;
  const lineOf = (m) => lines.get(m.monitorId) || NO_LINE;
  const now = (m) => readingOf(m, feature).value ?? lineOf(m).latest ?? null;
  const scale = valueScale(monitors.flatMap((m) =>
    [now(m), ...limitsOf(m, feature).map((limit) => limit.value), ...lineOf(m).values]));
  const shown = monitors.flatMap((m) => {
    const isOpen = m.monitorId === openId;
    const line = lineOf(m);
    const { strip } = rowOf(m.monitorId);
    strip.set({ ...line, scale, now: now(m), limits: linesOf(m, feature, isOpen), text: `${monitorLabel(m.monitorId)}, ${featureName(feature)}` });
    describe(m, feature, line, scale, isOpen);
    return isOpen ? [strip, ...more.map((row) => prepareRow(row, m))] : [strip];
  });
  const lead = openId ? rowOf(openId).strip : shown[0];
  sheet.show(from, to, shown, lead);
  sheet.scale.textContent = t("sheet.scale", { low: scale.ends[0], high: scale.ends[1] });
}

/** The limits of the open strip have names; the others only show the lines that matter from a distance. */
const linesOf = (monitor, feature, named) => limitsOf(monitor, feature).map((limit) => ({
  ...limit, line: named || limit.zone !== "elevated", text: named ? `${t(`zone.${limit.zone}`)} ${formatShort(limit.value)}` : "",
}));

function prepareRow(row, monitor) {
  const feature = row.select.value;
  const line = row.line || NO_LINE;
  const now = row.line ? readingOf(monitor, feature).value ?? line.latest : null;
  const limits = limitsOf(monitor, feature).map((limit) => ({ ...limit, line: true }));
  const scale = valueScale([now, ...limits.map((limit) => limit.value), ...line.values]);
  row.strip.set({ ...line, scale, now, limits, text: featureName(feature) });
  row.name.textContent = featureName(feature, true);
  row.scale.textContent = row.line ? t("sheet.scale", { low: scale.ends[0], high: scale.ends[1] }) : "";
  return row.strip;
}

/** Writes the name and the reading next to a monitor's strip. */
function describe(monitor, feature, line, scale, isOpen) {
  const { name, reading, strip } = rowOf(monitor.monitorId);
  const { status, worst, forecast } = monitor;
  const text = (className, content) => el("span", { className, textContent: content });
  strip.element.className = `strip${isOpen ? " open" : ""}${level(monitor) ? " alert" : ""}`;

  name.setAttribute("aria-expanded", isOpen);
  const place = [monitor.areaName, monitor.machineGroupName].filter(Boolean).join(", ");
  setContent(name, el("span", {}, ...monitorName(monitor.monitorId),
    ...(isOpen ? [text("detail", place), text("detail", t("monitor.name", { id: monitor.monitorId }))] : [])), symbol("chevron"));

  const about = [text("state", worst ? t(`zone.${ZONES[worst.level]}`) : t("zone.unknown"))];
  const elsewhere = level(monitor) > 0 && levelOf(monitor, feature) !== worst.level; // another measurement is the reason
  if (elsewhere) {
    about.push(text("detail", t("monitor.reading", { name: featureName(worst.feature), value: formatNumber(readingOf(monitor, worst.feature).value) })));
  }
  if (line.change) {
    const change = t("change.by", { change: (line.change > 0 ? "+" : "−") + formatNumber(Math.abs(line.change), scale.digits) });
    about.push(text("detail", elsewhere ? t("monitor.reading", { name: featureName(feature), value: change }) : change));
  } else if (level(monitor) && !elsewhere && !forecast && line.change === 0) {
    about.push(text("detail", t("change.none")));
  }
  const facts = [];
  if (isOpen && status && isNumber(status.healthScore)) {
    const score = { score: status.healthScore };
    facts.push(text("detail", status.alarms ? plural("monitor.healthAlarms", status.alarms, score) : t("monitor.health", score)));
  }
  if (isOpen && feature !== "TA" && isNumber(readingOf(monitor, "TA").value)) {
    facts.push(text("detail", t("monitor.reading", { name: featureName("TA"), value: formatNumber(readingOf(monitor, "TA").value, 1) })));
  }
  if (isOpen && monitor.collectedUntil) {
    const averaged = line.sourceRows > line.times.length;
    facts.push(text("detail", averaged ? t("monitor.averaged", { count: formatCount(monitor.computedSamples) })
      : plural("monitor.samples", monitor.computedSamples)),
      text("detail", t("monitors.until", { time: formatMoment(new Date(monitor.collectedUntil)) })));
  } else if (isOpen) {
    facts.push(text("detail", t("monitor.notYet")));
  }
  setContent(reading, strip.value, el("span", { className: "about" }, ...(worst ? [symbol(ZONES[worst.level])] : []), el("span", {}, ...about)),
    ...(forecast ? [text("forecast", forecastText(forecast, feature))] : []),
    ...(facts.length ? [el("span", { className: "facts" }, ...facts)] : []));
}

/** Fills the lists of measurements and creates the paper. */
export function start() {
  const options = () => state.features.map((f) => new Option(featureName(f, true), f));
  $("#measurement").replaceChildren(...options());
  $("#measurement").value = loaded.feature;
  $("#measurement").addEventListener("change", loadStrips);
  $$("[name='monitors-range']").forEach((r) => r.addEventListener("change", loadStrips));
  sheet = new Sheet($("#monitors-sheet"), { timeLabel: t("sheet.time") });
  more = ["KURTACCLX", "BPFO"].map((feature) => {
    const select = el("select", { ariaLabel: t("monitors.more"), onchange: () => loadRow(row) });
    select.append(...options());
    select.value = feature;
    const name = el("span", {});
    const scale = el("span", { className: "scale" });
    const reading = el("div", { className: "reading" });
    // the list lies invisibly over its value, which can wrap this way instead of being cut off
    const strip = new Strip(el("div", { className: "name picker" }, el("span", {}, name, scale), symbol("chevron"), select), reading);
    strip.element.classList.add("more");
    reading.append(strip.value);
    const row = { select, name, scale, strip, line: null };
    return row;
  });
}
