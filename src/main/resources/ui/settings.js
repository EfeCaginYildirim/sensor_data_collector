// The Settings tab.

import { serverText, t } from "./i18n.js";
import { $, $$, api, el, loadStatus, reportError, sentence, setText, state } from "./page.js";

const inputs = () => $$("#settings-form [name]");
const input = (name) => inputs().find((i) => i.name === name);

/** Time zones by region, after this computer's own zone and UTC. */
function fillZones() {
  const own = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const list = input("schedule.zone");
  list.append(...Array.from(new Set([own, "UTC"]), (zone) => new Option(zone)));
  const regions = new Map();
  (Intl.supportedValuesOf ? Intl.supportedValuesOf("timeZone") : []).filter((zone) => zone.includes("/")).forEach((zone) => {
    const [region, ...place] = zone.split("/");
    if (!regions.has(region)) regions.set(region, el("optgroup", { label: region }));
    regions.get(region).append(new Option(place.join(", ").replaceAll("_", " "), zone));
  });
  list.append(...regions.values());
}

function formValues() {
  const values = {};
  inputs().forEach(({ name, type, value, checked }) => {
    if (type === "checkbox") values[name] = String(checked); else if (type !== "radio" || checked) values[name] = value;
  });
  return values;
}

function applyMode(mode) {
  $$("#settings-form [data-mode]").forEach((f) => { f.hidden = f.dataset.mode !== mode; });
}

/** Without a daily collection, there is nothing that could go on after the window is closed. */
function applyDaily() {
  input("ui.background").disabled = !input("schedule.enabled").checked;
}

export async function open() {
  const s = await api("/api/settings");
  const zones = input("schedule.zone");
  if (!Array.from(zones.options).some((o) => o.value === s["schedule.zone"])) zones.add(new Option(s["schedule.zone"]));
  inputs().forEach((i) => {
    const value = s[i.name];
    if (value === undefined) return;
    if (i.type === "radio") i.checked = i.value === value;
    else if (i.type === "checkbox") i.checked = value === "true";
    else i.value = value;
  });
  const password = input("api.password");
  password.value = "";
  password.placeholder = s["api.password-set"] === "true" ? t("settings.passwordSaved") : "";
  setText($("#password-place"), t(`kept.${s["api.password-place"]}`));
  applyMode(s["ui.mode"]);
  applyDaily();
  $("#background").hidden = !state.window; // in a browser, the app goes on by itself until somebody quits it
  showProblems([]);
  say("");
}

/** Says next to the buttons what came out. */
function say(text, failed = false) {
  setText($("#settings-result"), text);
  $("#settings-result").classList.toggle("bad", failed);
}

function showProblems(problems) {
  const box = $("#problems");
  const wrong = problems.map((p) => p.split(/[ =]/)[0]);
  inputs().forEach((i) => i.setAttribute("aria-invalid", wrong.includes(i.name)));
  box.hidden = problems.length === 0;
  if (!problems.length) return;
  box.replaceChildren(el("strong", { textContent: t("settings.fix") }),
    el("ul", {}, ...problems.map((p, i) => el("li", { textContent: readableProblem(p, wrong[i], input(wrong[i])) }))));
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
  say(t("settings.saving"));
  try {
    const values = formValues();
    await api("/api/settings", { method: "PUT", body: values });
    $("#dark").href = `/dark.css?${values["ui.colors"]}`; // has other styles now
    await open();
    say(t("settings.saved"));
    await loadStatus();
  } catch (e) {
    if (e.body && e.body.problems) showProblems(e.body.problems); else reportError(e);
    say(t("settings.notSaved"), true);
  }
}

async function testConnection() {
  showProblems([]);
  say(t("settings.testing"));
  try {
    const r = await api("/api/settings/test", { method: "POST", body: formValues() });
    const message = serverText(r.message); // empty if there are problems
    showProblems(r.problems);
    say(r.ok || !message ? message : sentence(message), !r.ok);
  } catch (e) {
    say(serverText(e.message), true);
  }
}

async function quit() {
  await api("/api/shutdown", { method: "POST" }).catch(() => {});
  if (state.window) return; // it closes by itself, or asks first while a collection is running
  state.leaving = true;
  state.requests.abort(); // the open ones and all that the timers would still send
  $$(".tabs, .language, .news, main").forEach((e) => { e.hidden = true; });
  $("#stopped").hidden = false;
  $("#status").textContent = t("status.stopped");
}

export function start() {
  fillZones();
  $("#settings-form").addEventListener("submit", saveSettings);
  $("#test-button").addEventListener("click", testConnection);
  $("#quit-button").addEventListener("click", quit);
  input("schedule.enabled").addEventListener("change", applyDaily);
  inputs().filter((i) => i.name === "ui.mode").forEach((r) => r.addEventListener("change", () => applyMode(r.value)));
}
