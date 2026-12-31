// What to export: the bar on the Data tab with its menus, and the selections that the user has saved.

import { formatCount, formatDay, plural, t } from "./i18n.js";
import { $, $$, api, el, featureName, monitorLabel, setContent, setText, showProblem, state } from "./page.js";

const AXES = ["X", "Y", "Z"];
const FAMILIES = ["VRMS", "GRMSACCL", "PPACCL", "CRESTACCL", "KURTACCL", "PPSW", "SWRMS"]; // measured along the three axes
const DEFAULT_COLUMNS = ["VRMSX", "VRMSY", "VRMSZ", "KURTACCLX", "BPFO", "RPM", "LOAD"];
const COMPARISONS = [[">", "rule.gt"], [">=", "rule.gte"], ["<", "rule.lt"], ["<=", "rule.lte"]];

let onChange;
let presets = [];
let used = {}; // the saved selection that was loaded or saved last: { name, key }
let samples = {}; // the times of the first and the last selected sample

const control = (name) => $("#filters").elements.namedItem(name);
const boxes = (name) => $$(`#filters [name="${name}"]`);
const checked = (name) => boxes(name).filter((box) => box.checked).map((box) => box.value);

// ── The selection ────────────────────────────────────────────────────────

/** The selection, as the server wants it. */
export function spec() {
  const columns = checked("column");
  const threshold = control("threshold").value;
  return {
    monitorIds: checked("monitor").map(Number),
    from: control("from").value || null,
    to: control("to").value || null,
    features: state.features.filter((f) => columns.includes(f)),
    rules: $$("#rules .rule").map((rule) => $$("select, input", rule).map((part) => part.value))
      .filter(([, , value]) => value !== "" && Number.isFinite(Number(value)))
      .map(([feature, op, value]) => ({ feature, op, value: Number(value) })),
    dropIncomplete: control("dropIncomplete").checked,
    sampling: control("sampling").value,
    changeFilter: control("changeOnly").checked && threshold !== "" ? { mode: control("mode").value, threshold: Number(threshold) } : null,
    applyManualExclusions: control("applyManualExclusions").checked,
  };
}

function apply(saved) {
  boxes("monitor").forEach((box) => { box.checked = saved.monitorIds.includes(Number(box.value)); });
  boxes("column").forEach((box) => { box.checked = saved.features.includes(box.value); });
  control("from").value = saved.from || "";
  control("to").value = saved.to || "";
  $("#rules").replaceChildren(...saved.rules.map(ruleRow));
  control("dropIncomplete").checked = saved.dropIncomplete;
  control("sampling").value = saved.sampling;
  control("applyManualExclusions").checked = saved.applyManualExclusions;
  control("changeOnly").checked = Boolean(saved.changeFilter);
  if (saved.changeFilter) {
    control("threshold").value = saved.changeFilter.threshold;
    control("mode").value = saved.changeFilter.mode;
  }
}

function change() {
  show();
  onChange();
}

/**
 * Not every web view has a date picker; where there is none, dates are typed. An incomplete one is
 * not an error yet: that is decided when the user leaves the field.
 */
const halfTyped = (input) => input.getAttribute("type") === "date" && input.value !== "" && !/^\d{4}-\d{2}-\d{2}$/.test(input.value);
export const isBeingTyped = () => [control("from"), control("to")].some(halfTyped);

// ── What the bar says ────────────────────────────────────────────────────

const day = (date) => (Number.isNaN(Date.parse(date)) ? date : formatDay(new Date(date), true));

function monitorsText({ monitorIds }) {
  return monitorIds.length === 1 ? monitorLabel(monitorIds[0]) : outOf(monitorIds.length, boxes("monitor").length);
}

const outOf = (count, total) => (count === total ? t("chosen.all", { count: formatCount(total) })
  : t("chosen.some", { count: formatCount(count), total: formatCount(total) }));

function rangeText({ from, to }) {
  if (from && to) return t("chosen.days", { first: day(from), last: day(to) });
  if (from) return t("chosen.from", { first: day(from) });
  if (to) return t("chosen.until", { last: day(to) });
  return samples.first ? t("chosen.allDays", { first: day(samples.first), last: day(samples.last) }) : t("range.all");
}

function rowsText({ rules, dropIncomplete, changeFilter }) {
  const sampling = control("sampling").selectedOptions[0].textContent;
  const count = rules.length + (dropIncomplete ? 1 : 0) + (changeFilter ? 1 : 0);
  return count ? plural("chosen.rules", count, { sampling }) : t("chosen.noRules", { sampling });
}

function presetText(selected) {
  if (used.key === JSON.stringify(selected)) return used.name;
  return presets.length ? plural("presets.count", presets.length) : t("presets.none");
}

/** Says in the bar what is selected; the statistics of a preview tell which time range that is. */
export function show(stats = samples) {
  samples = stats;
  const selected = spec();
  setText($("#chosen-monitors"), monitorsText(selected));
  setText($("#chosen-range"), rangeText(selected));
  setText($("#chosen-columns"), outOf(selected.features.length, state.features.length));
  setText($("#chosen-rows"), rowsText(selected));
  setText($("#chosen-preset"), presetText(selected));
  $("#change-options").hidden = !control("changeOnly").checked;
}

// ── Menus ────────────────────────────────────────────────────────────────

const openMenu = () => $("#selection details[open]");

/** Puts a menu below its part of the bar, which can have several rows. The style sheet keeps it inside the page. */
export function placeMenu(menu = openMenu()) {
  if (!menu) return;
  $("#selection").style.setProperty("--left", `${menu.offsetLeft}px`);
  $("#selection").style.setProperty("--top", `${menu.offsetTop + menu.offsetHeight}px`);
}

function closeMenu() {
  const menu = openMenu();
  if (!menu) return;
  menu.open = false;
  $("summary", menu).focus();
}

/** What is wrong with the selection stands below the bar, or in the open menu, which would cover it there. */
function placeProblem() {
  const menu = openMenu();
  if (menu) $(".menu", menu).append($("#data-problem")); else $("#selection").after($("#data-problem"));
}

/** A menu closes with its button, with Escape, and when the user goes on elsewhere. */
function startMenus() {
  const bar = $("#selection");
  const leaveFor = (place) => {
    const menu = openMenu();
    if (menu && place && !menu.contains(place)) menu.open = false;
  };
  $$("summary", bar).forEach((summary) => summary.addEventListener("click", () => placeMenu(summary.parentElement)));
  $$("[data-done]", bar).forEach((button) => button.addEventListener("click", closeMenu));
  bar.addEventListener("focusout", (event) => leaveFor(event.relatedTarget));
  bar.addEventListener("toggle", () => {
    placeProblem();
    const menu = openMenu();
    if (menu) $(".menu", menu).scrollIntoView({ block: "nearest" }); // a line above the bar can push it out of a small window
  }, true); // this event does not bubble
  document.addEventListener("pointerdown", (event) => leaveFor(event.target));
  document.addEventListener("keydown", (event) => { if (event.key === "Escape") closeMenu(); }); // WebKit does not focus a clicked button
}

function checkbox(name, value, text, isChecked) {
  return el("label", { className: "check" }, el("input", { type: "checkbox", name, value, checked: isChecked }), el("span", { textContent: text }));
}

/** Offers the monitors that there are now. What the user chose stays; who chose all of them gets the new ones, too. */
export function offerMonitors() {
  const before = new Map(boxes("monitor").map((box) => [Number(box.value), box.checked]));
  const isNew = !state.monitors.some((m) => before.has(m.monitorId)); // the first visit, or another data source
  const all = isNew || [...before.values()].every(Boolean);
  setContent($("#filter-monitors"), ...state.monitors.map(({ monitorId: id }) =>
    checkbox("monitor", id, `${monitorLabel(id)} (${id})`, before.get(id) ?? all)));
}

function buildColumns() {
  const column = (f) => el("label", {}, el("input", { type: "checkbox", name: "column", value: f, checked: DEFAULT_COLUMNS.includes(f), ariaLabel: featureName(f, true) }));
  /** Selects these columns, or none of them if they all are selected already. */
  const flip = (belongs) => {
    const some = boxes("column").filter((box) => belongs(box.value.slice(0, -1), box.value.slice(-1)));
    const on = !some.every((box) => box.checked);
    some.forEach((box) => { box.checked = on; });
    change();
  };
  $("#matrix tbody").append(...FAMILIES.map((name) => el("tr", {},
    el("th", { scope: "row" }, el("button", { type: "button", textContent: featureName(name, true), onclick: () => flip((family) => family === name) })),
    ...AXES.map((axis) => el("td", {}, column(name + axis))))));
  $("#matrix thead tr").append(...AXES.map((name) => el("th", { scope: "col" },
    el("button", { type: "button", className: "link", textContent: name, onclick: () => flip((family, axis) => FAMILIES.includes(family) && axis === name) }))));
  $("#single-columns").append(...state.features.filter((f) => !FAMILIES.includes(f.slice(0, -1)))
    .map((f) => checkbox("column", f, featureName(f, true), DEFAULT_COLUMNS.includes(f))));
}

function ruleRow({ feature = "IDLE", op = ">", value = "" } = {}) {
  const list = (label, options, choice) => {
    const select = el("select", { ariaLabel: label }, ...options.map(([v, text]) => new Option(text, v)));
    select.value = choice;
    return select;
  };
  const row = el("div", { className: "rule" }, el("span", { textContent: t("rule.lead") }),
    list(t("rule.column"), state.features.map((f) => [f, featureName(f, true)]), feature),
    list(t("rule.comparison"), COMPARISONS.map(([v, key]) => [v, t(key)]), op),
    el("input", { type: "number", step: "any", value, ariaLabel: t("rule.value") }),
    el("button", { type: "button", className: "link", textContent: t("rule.remove"), onclick: () => { row.remove(); change(); } }));
  return row;
}

// ── Saved selections ─────────────────────────────────────────────────────

export async function loadPresets() {
  presets = await api("/api/presets");
  const action = (textContent, ariaLabel, onclick) => el("button", { type: "button", className: "link", textContent, ariaLabel, onclick });
  setContent($("#presets"), ...presets.map(({ name }) => el("li", {},
    action(name, t("presets.load", { name }), () => load(name)),
    action(t("presets.delete"), t("presets.deleteName", { name }), () => remove(name)))));
  show();
}

function load(name) {
  apply(presets.find((p) => p.name === name).spec);
  used = { name, key: JSON.stringify(spec()) };
  closeMenu();
  change();
}

async function save(event) {
  event.preventDefault();
  const name = $("#preset-name").value.trim();
  const saved = spec();
  try {
    await api("/api/presets", { method: "POST", body: { name, spec: saved } });
  } catch (e) {
    if (e.status !== 400) throw e;
    showProblem($("#preset-problem"), e.message);
    return;
  }
  showProblem($("#preset-problem"), "");
  used = { name, key: JSON.stringify(saved) };
  $("#preset-name").value = "";
  closeMenu();
  await loadPresets();
}

async function remove(name) {
  $("#preset-name").focus(); // the button will be gone
  await api(`/api/presets?name=${encodeURIComponent(name)}`, { method: "DELETE" });
  if (used.name === name) used = {};
  await loadPresets();
}

/** @param listener called whenever something else has been selected */
export function start(listener) {
  onChange = listener;
  buildColumns();
  startMenus();
  $("#filters").addEventListener("input", (event) => { if (!halfTyped(event.target)) change(); });
  $("#filters").addEventListener("change", change);
  $("#filters").addEventListener("submit", (event) => event.preventDefault());
  $$("[data-check], [data-uncheck]").forEach((button) => button.addEventListener("click", () => {
    boxes(button.dataset.check || button.dataset.uncheck).forEach((box) => { box.checked = "check" in button.dataset; });
    change();
  }));
  $("#any-day").addEventListener("click", () => {
    control("from").value = control("to").value = "";
    change();
  });
  $("#add-rule").addEventListener("click", () => {
    $("#rules").append(ruleRow());
    $("#rules").lastChild.querySelector("input").focus();
  });
  $("#preset-form").addEventListener("submit", save);
}
