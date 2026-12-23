// The Collect tab: starting a run, watching it, and what earlier ones did.

import { formatCount, formatNumber, serverText, t } from "./i18n.js";
import { $, $$, api, formatTime, reportError, state } from "./page.js";

let shownRun = null;

/** @param show opens a tab */
export function start(show) {
  $$('[data-action="collect"]').forEach((b) => b.addEventListener("click", () => collectNow(show)));
}

export async function open() {
  await Promise.all([look(), loadRuns()]);
}

const statusWord = (status) => (t(`result.${status}`) === `result.${status}` ? status : t(`result.${status}`));

async function collectNow(show) {
  try {
    await api("/api/runs", { method: "POST" });
    show("collect");
  } catch (e) {
    show("collect"); // which also says it if the settings are incomplete
    if (e.status >= 500) reportError(e);
  }
}

export async function look() {
  const p = await api("/api/progress");
  const button = $("#collect-button");
  button.disabled = p.running;
  button.textContent = t(p.running ? "collect.busy" : "action.collect");
  const percent = p.chunksTotal ? Math.round((p.chunksDone / p.chunksTotal) * 100) : (p.running ? 0 : 100);
  $("#meter-fill").style.width = `${p.running || p.lastStatus ? percent : 0}%`;
  $("#meter").setAttribute("aria-valuenow", String(percent));
  $("#run-headline").textContent = p.running
    ? t("collect.progress", { done: formatCount(p.chunksDone), total: p.chunksTotal ? formatCount(p.chunksTotal) : "?" })
    : p.lastStatus ? t("collect.last", { status: statusWord(p.lastStatus) }) : t("collect.noneYet");

  const body = $("#run-monitors tbody");
  body.replaceChildren(...p.monitors.map((m) => {
    const tr = document.createElement("tr");
    const stateText = m.state === "done" ? statusWord(m.outcome) : t(m.state === "fetching" ? "collect.fetching" : "collect.waiting");
    const failed = m.chunks.filter((c) => c.state === "failed").length;
    const done = m.chunks.filter((c) => c.state === "done").length + failed;
    tr.innerHTML = `<td></td><td class="state-${m.outcome || ""}"></td><td class="num"></td><td class="note"></td>`;
    const known = state.monitors.find((x) => x.monitorId === m.monitorId);
    tr.children[0].textContent = known ? `${known.machineName} ${known.monitorName}` : t("monitor.name", { id: m.monitorId });
    tr.children[1].textContent = stateText;
    tr.children[2].textContent = m.chunks.length ? `${formatCount(done)} / ${formatCount(m.chunks.length)}` : "–";
    tr.children[3].textContent = m.error ? serverText(m.error) : failed ? t("collect.chunksFailed", { count: failed }) : "";
    return tr;
  }));
  $("#run-monitors").hidden = p.monitors.length === 0;
  $("#summary-box").hidden = !p.lastSummary;
  $("#last-summary").textContent = p.lastSummary || "";

  if (shownRun !== state.runId) {
    state.monitors = await api("/api/monitors"); // the first run brings their names
    await loadRuns();
  }
}

async function loadRuns() {
  shownRun = state.runId;
  const runs = await api("/api/runs?limit=20");
  const body = $("#runs tbody");
  body.replaceChildren(...runs.map((r) => {
    const tr = document.createElement("tr");
    tr.innerHTML = '<td></td><td></td><td class="num"></td><td class="num"></td><td class="num"></td>';
    tr.children[0].textContent = formatTime(r.startedAt);
    tr.children[1].textContent = statusWord(r.status);
    tr.children[1].className = `result-${r.status}`;
    tr.children[2].textContent = t("runs.seconds", { seconds: formatNumber(r.elapsedMs / 1000, 1) });
    tr.children[3].textContent = formatCount(r.newRows);
    tr.children[4].textContent = r.monitorsFailed ? t("runs.failed", { failed: r.monitorsFailed, total: r.monitorsTotal }) : t("runs.none");
    if (r.failure) tr.title = r.failure;
    return tr;
  }));
  $("#runs").hidden = runs.length === 0;
}
