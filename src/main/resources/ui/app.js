// Sensor Data Collector: the tabs, the language and the start-up of the page.
// Plain JavaScript modules, no build step, no framework.

import * as collect from "./collect.js";
import * as data from "./data.js";
import { language, setLanguage, t } from "./i18n.js";
import * as monitors from "./monitors.js";
import { $, $$, api, ApiError, loadStatus, reportError, showNotice, state } from "./page.js";
import * as settings from "./settings.js";

/** Each tab has open(), for when the user comes to it, and maybe look(), called every second while it is open. */
const TABS = { monitors, collect, data, settings };

function show(name) {
  const view = Object.keys(TABS).includes(name) ? name : "monitors";
  state.view = view;
  $$(".tabs button").forEach((b) => b.setAttribute("aria-selected", String(b.dataset.view === view)));
  $$(".view").forEach((v) => { v.hidden = v.id !== `view-${view}`; });
  if (location.hash !== `#${view}`) history.replaceState(null, "", `#${view}`);
  $("#notice").hidden = true;
  TABS[view].open();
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
  try {
    await loadStatus();
    if (TABS[state.view].look) await TABS[state.view].look();
  } catch (e) {
    reportError(e);
  }
}

async function start() {
  $$(".tabs button").forEach((b) => b.addEventListener("click", () => show(b.dataset.view)));
  window.addEventListener("hashchange", () => show(location.hash.slice(1)));
  window.addEventListener("beforeunload", () => {
    state.leaving = true;
    setTimeout(() => { state.leaving = false; }, 1000); // still here: the user stayed after all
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
