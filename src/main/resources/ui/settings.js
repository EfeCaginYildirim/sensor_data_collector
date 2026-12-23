// The Settings tab.

import { serverText, t } from "./i18n.js";
import { $, $$, api, loadStatus, reportError, state } from "./page.js";

const zoneSelect = () => $('#settings-form [name="schedule.zone"]');
const zoneOption = (zone) => Array.from(zoneSelect().options).find((o) => o.value === zone);

/** Time zones by region, after this computer's own zone and UTC. */
function fillZones() {
  const own = Intl.DateTimeFormat().resolvedOptions().timeZone;
  zoneSelect().append(...Array.from(new Set([own, "UTC"]), (zone) => new Option(zone)));
  const regions = new Map();
  (Intl.supportedValuesOf ? Intl.supportedValuesOf("timeZone") : []).filter((zone) => zone.includes("/")).forEach((zone) => {
    const [region, ...place] = zone.split("/");
    if (!regions.has(region)) {
      const group = document.createElement("optgroup");
      group.label = region;
      regions.set(region, group);
    }
    regions.get(region).append(new Option(place.join(", ").replaceAll("_", " "), zone));
  });
  zoneSelect().append(...regions.values());
}

function formValues() {
  const values = {};
  $$("#settings-form [name]").forEach((input) => {
    if (input.type === "radio") {
      if (input.checked) values[input.name] = input.value;
    } else if (input.type === "checkbox") {
      values[input.name] = String(input.checked);
    } else {
      values[input.name] = input.value;
    }
  });
  return values;
}

function applyMode(mode) {
  $$("#settings-form [data-mode]").forEach((f) => { f.hidden = f.dataset.mode !== mode; });
}

export async function open() {
  const s = await api("/api/settings");
  $$("#settings-form [name]").forEach((input) => {
    const value = s[input.name];
    if (value === undefined) return;
    if (input.type === "radio") input.checked = input.value === value;
    else if (input.type === "checkbox") input.checked = value === "true";
    else {
      if (input.name === "schedule.zone" && !zoneOption(value)) input.add(new Option(value));
      input.value = value;
    }
  });
  const password = $('#settings-form [name="api.password"]');
  password.value = "";
  password.placeholder = s["api.password-set"] === "true" ? t("settings.passwordSaved") : "";
  applyMode(s["ui.mode"]);
  showProblems([]);
  $("#settings-result").textContent = "";
}

function showProblems(problems) {
  const box = $("#problems");
  $$("#settings-form .invalid").forEach((el) => el.classList.remove("invalid"));
  box.hidden = problems.length === 0;
  if (!problems.length) return;
  box.innerHTML = "<strong></strong><ul></ul>";
  $("strong", box).textContent = t("settings.fix");
  problems.forEach((p) => {
    const key = p.split(/[ =]/)[0];
    const field = $(`#settings-form [name="${CSS.escape(key)}"]`);
    const li = document.createElement("li");
    li.textContent = readableProblem(p, key, field);
    $("ul", box).appendChild(li);
    if (field) field.classList.add("invalid");
  });
  box.scrollIntoView({ block: "nearest" }); // the buttons are at the other end of the form
}

/** "api.base-url is required (or set SDC_API_BASE_URL)" becomes “Base URL” is required (« URL de base » est obligatoire). */
function readableProblem(problem, key, field) {
  let text = problem.replace(/ \(or set SDC_[A-Z_]+\)$/, "");
  const label = field && field.closest("label");
  if (label) {
    const name = (label.querySelector("span") || label.firstChild).textContent.trim();
    text = text.replace(new RegExp(`^${key.replace(/[.]/g, "\\.")}(='[^']*')?`), t("settings.field", { name }));
  }
  return serverText(text);
}

async function saveSettings(event) {
  event.preventDefault();
  const result = $("#settings-result");
  try {
    await api("/api/settings", { method: "PUT", body: formValues() });
    showProblems([]);
    result.textContent = t("settings.saved");
    result.className = "result ok";
    await open();
    result.textContent = t("settings.saved");
    await loadStatus();
  } catch (e) {
    if (e.body && e.body.problems) showProblems(e.body.problems); else reportError(e);
    result.textContent = t("settings.notSaved");
    result.className = "result bad";
  }
}

async function testConnection() {
  const result = $("#settings-result");
  showProblems([]);
  result.textContent = t("settings.testing");
  result.className = "result";
  try {
    const r = await api("/api/settings/test", { method: "POST", body: formValues() });
    showProblems(r.problems);
    result.textContent = serverText(r.message);
    result.className = `result ${r.ok ? "ok" : "bad"}`;
  } catch (e) {
    result.textContent = serverText(e.message);
    result.className = "result bad";
  }
}

async function quit() {
  await api("/api/shutdown", { method: "POST" }).catch(() => {});
  if (state.window) return; // it closes by itself, or asks first while a collection is running
  state.leaving = true;
  state.requests.abort(); // the open ones and all that the timers would still send
  $$(".tabs, .language, main").forEach((e) => { e.hidden = true; });
  $("#stopped").hidden = false;
  $("#status").textContent = t("status.stopped");
}

export function start() {
  fillZones();
  $("#settings-form").addEventListener("submit", saveSettings);
  $("#test-button").addEventListener("click", testConnection);
  $("#quit-button").addEventListener("click", quit);
  $$('#settings-form [name="ui.mode"]').forEach((r) => r.addEventListener("change", () => applyMode(r.value)));
}
