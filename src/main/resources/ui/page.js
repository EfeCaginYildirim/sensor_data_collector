// What every tab needs: finding elements, asking the server, and telling the user what went wrong.

import { formatClock, formatDateTime, formatMoment, serverText, t } from "./i18n.js";

export const $ = (selector, root = document) => root.querySelector(selector);
export const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector));

/** An element with these properties and children. */
export function el(tag, properties = {}, ...children) {
  const node = Object.assign(document.createElement(tag), properties);
  node.append(...children);
  return node;
}

export function svg(tag, attributes, ...children) {
  const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
  Object.entries(attributes).forEach(([name, value]) => node.setAttribute(name, value));
  node.append(...children);
  return node;
}

/** One of the symbols in index.html. There is always a word next to it that says the same. */
export const symbol = (name) => svg("svg", { class: `symbol ${name}`, "aria-hidden": "true" }, svg("use", { href: `#symbol-${name}` }));

/** Changes a text only if it is another one: setting it again would end the user's selection and have it read out again. */
export function setText(node, text) {
  if (node.textContent !== text) node.textContent = text;
}

/** Changes the content only if it is another one: a click that has begun on the old one would get lost. */
export function setContent(node, ...children) {
  const same = children.length === node.childNodes.length && children.every((child, i) => child.isEqualNode(node.childNodes[i]));
  if (!same) node.replaceChildren(...children);
}

/** Says what is wrong in a line made for that, or hides it if the message is empty. */
export function showProblem(line, message) {
  setText(line, message ? sentence(serverText(message)) : "");
  line.hidden = !message;
}

export const state = {
  view: "monitors",
  monitors: [],
  features: [],
  status: null, // the last answer to /api/status
  runId: null, // the last run that has finished
  window: false, // whether the page is shown in the app's own window instead of a browser
  failed: null, // the request that the notice is about
  requests: new AbortController(),
  leaving: false, // quitting or reloading, which cuts open requests off (WebKit reports that as a failure)
};

/** The text for a key made of data, or the given one if there is none. */
export const known = (key, otherwise) => (t(key) === key ? otherwise : t(key));

/** "VRMSX" becomes "RMS velocity X", "BPFO" "BPFO, outer race", in the chosen language, and if wanted with the unit. */
export function featureName(name, withUnit = false) {
  const single = known(`feature.${name}`, null);
  const family = single || !/[XYZ]$/.test(name) ? name : name.slice(0, -1);
  const text = single || `${known(`feature.${family}`, family)} ${name.slice(-1)}`;
  const unit = withUnit ? known(`unit.${family}`, null) : null;
  return unit ? `${text}, ${unit}` : text;
}

/** "Motor M-01 Bearing DE", or "Monitor 1001" if it has no name. */
export function monitorLabel(id) {
  const m = state.monitors.find((x) => x.monitorId === id) || {};
  return [m.machineName, m.monitorName].filter(Boolean).join(" ") || t("monitor.name", { id });
}

/** The same on two lines, for the left side of a strip. */
export function monitorName(id) {
  const m = state.monitors.find((x) => x.monitorId === id);
  return [...(m ? [el("span", { className: "machine", textContent: m.machineName || t("monitors.unassigned") })] : []),
    el("span", { className: "monitor", textContent: (m && m.monitorName) || t("monitor.name", { id }) })];
}

/** When the app will collect by itself, as a sentence. */
export function nextCollection() {
  const { nextRun } = state.status;
  if (!nextRun) return t("next.off");
  const next = new Date(nextRun);
  const tomorrow = new Date();
  tomorrow.setDate(tomorrow.getDate() + 1);
  if (next.toDateString() === new Date().toDateString()) return t("next.today", { time: formatClock(next) });
  if (next.toDateString() === tomorrow.toDateString()) return t("next.tomorrow", { time: formatClock(next) });
  return t("next.later", { time: formatMoment(next) });
}

export const seconds = (iso) => Date.parse(iso) / 1000;
export const formatTime = (iso) => formatDateTime(new Date(iso));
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
  setText(notice, text);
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
  state.status = s;
  if (!s.running) state.runId = s.runId;
  setText($("#status"), t(s.mode === "demo" ? "status.demo" : "status.api"));
  setText($("#version"), t("settings.version", { version: s.version }));
  setText($("#data-dir"), t("status.dataDir", { dir: s.dataDirectory }));
  return s;
}
