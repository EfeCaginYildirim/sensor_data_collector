// Sensor Data Collector: the tabs, the language and the start-up of the page.
// Plain JavaScript modules, no build step, no framework.

import * as collect from "./collect.js";
import * as data from "./data.js";
import { language, setLanguage, t } from "./i18n.js";
import * as monitors from "./monitors.js";
import * as news from "./news.js";
import { $, $$, api, ApiError, loadStatus, reportError, showNotice, state } from "./page.js";
import * as settings from "./settings.js";

/** Each tab has open(), for when the user comes to it, and maybe look(), called every second while it is open. */
const TABS = { monitors, collect, data, settings };
let looking = false;

function show(name) {
  const view = Object.keys(TABS).includes(name) ? name : "monitors";
  state.view = view;
  $$(".tabs button").forEach((b) => {
    b.setAttribute("aria-selected", b.dataset.view === view);
    b.tabIndex = b.dataset.view === view ? 0 : -1; // the arrow keys lead to the others
  });
  $$(".view").forEach((v) => { v.hidden = v.id !== `view-${view}`; });
  if (location.hash !== `#${view}`) history.replaceState(null, "", `#${view}`);
  $("#notice").hidden = true;
  TABS[view].open();
}

/** The keys that lead from tab to tab. */
function moveAlongTabs(event) {
  const tabs = $$(".tabs button");
  const here = tabs.indexOf(event.target);
  const to = { ArrowLeft: here - 1, ArrowRight: here + 1, Home: 0, End: -1 }[event.key];
  if (to === undefined) return;
  event.preventDefault();
  const tab = tabs[(to + tabs.length) % tabs.length];
  show(tab.dataset.view);
  tab.focus();
}

/** Saves the language and reloads, so every label, chart and number is redrawn in it. */
async function changeLanguage(event) {
  const select = event.target;
  try {
    await api("/api/language", { method: "PUT", body: { language: select.value } });
    location.reload();
  } catch (e) {
    select.value = language;
    showNotice(t("lang.failed"));
  }
}

/** Reload, Back and Inspect make no sense in the app's window; copy and paste do. */
function limitContextMenu(event) {
  if (!event.target.closest("input, select") && String(getSelection()) === "") event.preventDefault();
}

/** Shows what has changed since the last look, such as a run that has come and gone. */
async function look() {
  if (looking) return; // the answers of the last time are still on their way
  looking = true;
  try {
    await loadStatus();
    news.show();
    if (TABS[state.view].look) await TABS[state.view].look();
  } catch (e) {
    reportError(e);
  } finally {
    looking = false;
  }
}

async function start() {
  $$(".tabs button").forEach((b) => b.addEventListener("click", () => show(b.dataset.view)));
  $(".tabs").addEventListener("keydown", moveAlongTabs);
  window.addEventListener("hashchange", () => show(location.hash.slice(1)));
  window.addEventListener("beforeunload", () => {
    state.leaving = true;
    setTimeout(() => { state.leaving = looking = false; }, 1000); // still here: the user stayed after all
  });
  let resizeTimer;
  window.addEventListener("resize", () => {
    clearTimeout(resizeTimer);
    resizeTimer = setTimeout(() => { if (TABS[state.view].resized) TABS[state.view].resized(); }, 200);
  });
  window.addEventListener("unhandledrejection", (event) => {
    if (event.reason instanceof ApiError) event.preventDefault(); // the console is for mistakes in these files
    reportError(event.reason);
  });
  collect.start(show);
  settings.start();
  news.start();

  try {
    const status = await api("/api/status");
    state.window = status.window;
    if (state.window) {
      $("#export-button").dataset.i18n = "export.save";
      document.addEventListener("contextmenu", limitContextMenu);
    }
    setLanguage(status.language);
    $("#language").value = language;
    $("#language").addEventListener("change", changeLanguage);
    state.features = await api("/api/features");
    await loadStatus();
    news.show();
    monitors.start();
    data.start();
  } catch (e) {
    reportError(e);
    return;
  } finally {
    document.documentElement.removeAttribute("data-i18n-pending");
  }
  show(location.hash.slice(1));
  setInterval(look, 1000);
}

start();
