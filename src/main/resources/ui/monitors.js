// The Monitors tab: every monitor with its state, and the trend of one of them.

import { formatCount, formatNumber, numberTicks, t, timeTicks, timeValue } from "./i18n.js";
import { $, $$, api, featureName, formatTime, state } from "./page.js";

let selected = null;
let chart = null;
let chartToken = 0;
let shownRun = null;

const ZONES = ["normal", "elevated", "caution", "warning"];

function zoneOf(reading) {
  const v = reading.value;
  if (v < reading.operational) return 0;
  if (v < reading.caution) return 1;
  if (v < reading.warning) return 2;
  return 3;
}

function severityStrip(reading) {
  const cell = document.createElement("div");
  cell.className = "strip-cell";
  const usable = reading && [reading.value, reading.operational, reading.caution, reading.warning].every((x) => typeof x === "number");
  if (!usable) {
    const none = document.createElement("p");
    none.className = "strip-reading";
    none.textContent = t("strip.none");
    cell.appendChild(none);
    return cell;
  }
  const max = Math.max(reading.warning * 1.35, reading.value * 1.1);
  const bounds = [0, reading.operational, reading.caution, reading.warning, max];
  const strip = document.createElement("div");
  strip.className = "strip";
  strip.setAttribute("aria-hidden", "true");
  ZONES.forEach((zone, i) => {
    const seg = document.createElement("span");
    seg.className = `seg zone-${zone}`;
    seg.style.width = `${((bounds[i + 1] - bounds[i]) / max) * 100}%`;
    strip.appendChild(seg);
  });
  const marker = document.createElement("span");
  marker.className = "marker";
  marker.style.left = `${(reading.value / max) * 100}%`;
  strip.appendChild(marker);
  const label = document.createElement("p");
  label.className = "strip-reading";
  const zone = document.createElement("strong");
  zone.textContent = t(`zone.${ZONES[zoneOf(reading)]}`);
  label.append(zone, t("strip.reading", { value: formatNumber(reading.value), warning: formatNumber(reading.warning, 1) }));
  cell.append(strip, label);
  return cell;
}

function monitorRow(m) {
  const row = document.createElement("button");
  row.type = "button";
  row.className = "monitor";
  row.setAttribute("aria-pressed", String(selected === m.monitorId));
  row.dataset.monitorId = m.monitorId;

  const name = document.createElement("span");
  name.className = "monitor-name";
  name.textContent = m.monitorName || t("monitor.name", { id: m.monitorId });
  const id = document.createElement("span");
  id.className = "monitor-id";
  id.textContent = t("monitor.name", { id: m.monitorId });
  name.appendChild(id);

  const health = document.createElement("span");
  health.className = "health";
  const score = m.status ? m.status.healthScore : null;
  health.textContent = score === null || score === undefined ? "–" : score;
  const caption = document.createElement("small");
  caption.textContent = t("monitor.health");
  health.appendChild(caption);

  const collected = document.createElement("span");
  collected.className = "collected";
  const until = document.createElement("strong");
  until.textContent = m.collectedUntil ? t("monitor.until", { time: formatTime(m.collectedUntil) }) : t("monitor.notYet");
  collected.append(until, t("monitor.samples", { count: formatCount(m.computedSamples) }));

  row.append(name, health, severityStrip(m.status && m.status.velocityX), collected);
  row.addEventListener("click", () => selectMonitor(m.monitorId));
  return row;
}

/** Shows what has been collected by now. */
export async function open() {
  shownRun = state.runId;
  state.monitors = await api("/api/monitors");
  const machines = $("#machines");
  machines.replaceChildren();
  $("#monitors-empty").hidden = state.monitors.length > 0;
  $("#legend").hidden = state.monitors.length === 0;
  const latest = state.monitors.map((m) => m.collectedUntil).filter(Boolean).sort().pop();
  $("#monitors-lede").textContent = state.monitors.length
    ? t("monitors.lede", { count: state.monitors.length, time: formatTime(latest) })
    : "";

  const groups = new Map();
  state.monitors.forEach((m) => {
    const key = m.machineName || t("monitors.unassigned");
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(m);
  });
  groups.forEach((list, machine) => {
    const section = document.createElement("section");
    section.className = "machine";
    const heading = document.createElement("h3");
    heading.textContent = machine;
    const meta = document.createElement("span");
    meta.className = "machine-meta";
    meta.textContent = [list[0].areaName, list[0].machineGroupName].filter(Boolean).join(", ");
    heading.appendChild(meta);
    section.appendChild(heading);
    list.forEach((m) => section.appendChild(monitorRow(m)));
    machines.appendChild(section);
  });

  if (state.monitors.length && !state.monitors.some((m) => m.monitorId === selected)) {
    const worst = [...state.monitors].sort((a, b) => ((a.status || {}).healthScore ?? 101) - ((b.status || {}).healthScore ?? 101))[0];
    selectMonitor(worst.monitorId);
  } else if (selected) {
    loadChart();
  }
}

async function selectMonitor(id) {
  selected = id;
  $$(".monitor").forEach((r) => r.setAttribute("aria-pressed", String(Number(r.dataset.monitorId) === id)));
  await loadChart();
}

function fillFeaturePickers() {
  if ($("#feature-a").options.length) return;
  const add = (select, value, label) => select.add(new Option(label, value));
  state.features.forEach((f) => add($("#feature-a"), f, featureName(f)));
  add($("#feature-b"), "", t("picker.none"));
  state.features.forEach((f) => add($("#feature-b"), f, featureName(f)));
  $("#feature-a").value = "KURTACCLX";
  $("#feature-b").value = "BPFO";
  $("#feature-a").addEventListener("change", loadChart);
  $("#feature-b").addEventListener("change", loadChart);
}

async function loadChart() {
  const token = ++chartToken;
  const m = state.monitors.find((x) => x.monitorId === selected);
  $("#detail").hidden = !m;
  if (!m) return;
  fillFeaturePickers();
  const a = $("#feature-a").value;
  const b = $("#feature-b").value;
  const features = [a, b].filter((f, i, all) => f && all.indexOf(f) === i);
  const width = Math.max(300, $("#chart").getBoundingClientRect().width || 800);
  const series = await api(`/api/monitors/${m.monitorId}/series?features=${features.join(",")}&points=${Math.min(1500, Math.round(width))}`);
  if (token !== chartToken) return; // something else was chosen in the meantime

  $("#detail-title").textContent = `${m.machineName || ""} ${m.monitorName || ""}`.trim();
  $("#chart-note").textContent = series.sourceRows > series.times.length
    ? t("chart.averaged", { rows: formatCount(series.sourceRows), points: formatCount(series.times.length) })
    : t("chart.samples", { rows: formatCount(series.sourceRows) });

  const colors = ["#0e6a86", "#c2402c"];
  const opts = {
    width,
    height: 320,
    cursor: { drag: { x: true, y: false } },
    scales: { x: { time: true }, a: {}, b: {} },
    series: [{ label: t("chart.time"), value: timeValue }].concat(series.features.map((f, i) => ({
      label: featureName(f), scale: i === 0 ? "a" : "b", stroke: colors[i], width: 1.5, spanGaps: false,
      value: (u, v) => formatNumber(v, 3),
    }))),
    axes: [
      { stroke: "#56656c", grid: { stroke: "#dde3e2" }, values: timeTicks },
      { scale: "a", stroke: colors[0], grid: { stroke: "#dde3e2" }, values: numberTicks },
    ].concat(series.features.length > 1 ? [{ scale: "b", side: 1, stroke: colors[1], grid: { show: false }, values: numberTicks }] : []),
  };
  const data = [series.times].concat(series.values);
  if (chart) chart.destroy();
  chart = new uPlot(opts, data, $("#chart"));
}

export async function look() {
  if (shownRun !== state.runId) await open();
}

export function resized() {
  loadChart();
}
