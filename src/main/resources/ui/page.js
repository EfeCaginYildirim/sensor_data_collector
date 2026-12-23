// What every tab needs: finding elements, asking the server, and telling the user what went wrong.

import { formatDateTime, serverText, t } from "./i18n.js";

export const $ = (selector, root = document) => root.querySelector(selector);
export const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector));

export const state = {
  view: "monitors",
  monitors: [],
  features: [],
  runId: null, // the last run that has finished
  window: false, // whether the page is shown in the app's own window instead of a browser
  failed: null, // the request that the notice is about
  requests: new AbortController(),
  leaving: false, // quitting or reloading, which cuts open requests off (WebKit reports that as a failure)
};

/** "KURTACCLX" becomes "Kurtosis X", "BPFO" "BPFO amplitude (outer race)", in the chosen language. */
export function featureName(name) {
  const single = `feature.${name}`;
  if (t(single) !== single) return t(single);
  const family = `feature.${name.slice(0, -1)}`;
  const axis = name.slice(-1);
  return t(family) !== family && ["X", "Y", "Z"].includes(axis) ? `${t(family)} ${axis}` : name;
}

export const formatTime = (iso) => (iso ? formatDateTime(new Date(iso)) : t("time.never"));
export const sentence = (text) => text.charAt(0).toUpperCase() + text.slice(1) + (/[.!?]$/.test(text) ? "" : ".");

export class ApiError extends Error {
  constructor(status, body, path) {
    super(body && body.error ? body.error : `HTTP ${status}`);
    this.status = status;
    this.body = body;
    this.path = path;
  }
}

export async function api(path, { method = "GET", body } = {}) {
  const options = { method, credentials: "same-origin", headers: {}, signal: state.requests.signal };
  if (method !== "GET") {
    options.headers["Content-Type"] = "application/json";
    options.body = body === undefined ? "{}" : JSON.stringify(body);
  }
  let response;
  let data;
  try {
    response = await fetch(path, options);
    data = response.status === 204 ? null : await response.json();
  } catch (e) {
    if (state.leaving) return new Promise(() => {}); // nobody needs this answer any more
    showNotice(t("notice.notRunning"), path);
    throw e;
  }
  if (response.status === 401) {
    showNotice(t("notice.signedOut"), path);
  }
  if (!response.ok) throw new ApiError(response.status, data, path);
  if (path === state.failed) $("#notice").hidden = true; // it works again
  return data;
}

/** Stays above every tab until one is opened, or until the failed request works again. */
export function showNotice(text, failed = null) {
  const notice = $("#notice");
  if (notice.textContent !== text) notice.textContent = text; // screen readers read it out each time it is set
  notice.hidden = false;
  state.failed = failed;
}

/** Shows an error that no part of the page deals with, so that old numbers do not pass for new ones. */
export function reportError(e) {
  if (!(e instanceof ApiError) || e.status === 401) return; // it has its notice already
  showNotice(t("notice.failed", { error: sentence(serverText(e.message)) }), e.path);
}

/** The state of the app: the source of the data, the schedule and the last run. */
export async function loadStatus() {
  const s = await api("/api/status");
  if (!s.running) state.runId = s.runId;
  const source = t(s.mode === "demo" ? "status.demo" : "status.api");
  const schedule = s.nextRun ? t("status.next", { time: formatTime(s.nextRun) }) : t("status.off");
  const line = t("status.line", { source, schedule, version: s.version });
  if ($("#status").textContent !== line) $("#status").textContent = line; // screen readers read it out each time it is set
  $("#data-dir").textContent = t("status.dataDir", { dir: s.dataDirectory });
  return s;
}
