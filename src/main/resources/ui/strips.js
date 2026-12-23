// Strip charts: many lines over one time axis, like the paper of a chart recorder.
// Times are in epoch seconds. Positions are in percent, so that a chart stretches with the window.

import { formatClock, formatDate, formatMoment, formatNumber } from "./i18n.js";
import { el, svg } from "./page.js";

const HOUR = 3600;
const DAY = 24 * HOUR;

// ── Scales ───────────────────────────────────────────────────────────────

/** A scale with round ends and some room for all these values. It starts at 0 unless that would waste half of the height. */
export function valueScale(values) {
  let min = Infinity;
  let max = -Infinity;
  values.forEach((v) => {
    if (typeof v !== "number") return;
    min = Math.min(min, v);
    max = Math.max(max, v);
  });
  if (min > max) return { low: 0, high: 1, digits: 2, ends: [0, 1].map((v) => formatNumber(v, 0)) }; // no values
  const room = (max - min) / 25;
  if (min >= 0 && min <= max / 2) min = 0; else min -= room;
  max += room;
  const least = (max - min || Math.abs(max) || 1) / 4;
  const power = 10 ** Math.floor(Math.log10(least));
  const step = power * ([1, 2, 5].find((n) => n * power >= least) || 10);
  const low = Math.floor(min / step) * step;
  const high = Math.max(low + step, Math.ceil(max / step) * step);
  const size = Math.floor(Math.log10(0.999 * Math.max(-low, high))); // of the largest numbers below the end
  const endDigits = Math.max(0, -Math.floor(Math.log10(step) + 1e-9));
  return { low, high, digits: Math.min(3, Math.max(0, 2 - size)), ends: [low, high].map((v) => formatNumber(v, endDigits)) };
}

const STEPS = [["hour", 1], ["hour", 3], ["hour", 6], ["hour", 12], ["day", 1], ["day", 2], ["day", 7], ["day", 14],
  ["month", 1], ["month", 3], ["month", 6], ["year", 1], ["year", 2], ["year", 5], ["year", 10]];
const LENGTHS = { hour: HOUR, day: DAY, month: 30.4 * DAY, year: 365.25 * DAY };
const LARGER = { hour: "day", day: "month", month: "year" };

/** The start of every n-th hour, day, month or year in this time range. Days are counted from a Monday. */
function starts(unit, step, from, to, utc) {
  if (!(to > from)) return [];
  const make = (...parts) => (utc ? Date.UTC(...parts) : new Date(...parts).getTime()) / 1000;
  const d = new Date(from * 1000);
  const [year, month, day, hour] = utc
    ? [d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(), d.getUTCHours()]
    : [d.getFullYear(), d.getMonth(), d.getDate(), d.getHours()];
  const days = Date.UTC(year, month, day) / 1000 / DAY - 4; // since Monday, January 5, 1970
  const start = {
    hour: (i) => make(year, month, day, hour - (hour % step) + i * step),
    day: (i) => make(year, month, day - (days % step) + i * step),
    month: (i) => make(year, month - (month % step) + i * step),
    year: (i) => make(year - (year % step) + i * step, 0),
  }[unit];
  const times = [];
  for (let i = 0; start(i) < to; i += 1) if (start(i) > from) times.push(start(i));
  return times;
}

function label(unit, time, utc) {
  const date = new Date(time * 1000);
  const [month, hour] = utc ? [date.getUTCMonth(), date.getUTCHours()] : [date.getMonth(), date.getHours()];
  if (unit === "hour" && hour > 0) return formatClock(date, utc);
  if (unit === "hour" || unit === "day") return formatDate(date, { month: "short", day: "numeric" }, utc);
  return formatDate(date, unit === "month" && month > 0 ? { month: "short" } : { year: "numeric" }, utc);
}

// ── Sheets ───────────────────────────────────────────────────────────────

/** Gives a list these children, without moving the ones that stay: they would lose the focus. */
function place(list, children) {
  Array.from(list.children).filter((c) => !children.includes(c)).forEach((c) => c.remove());
  children.forEach((c, i) => { if (list.children[i] !== c) list.insertBefore(c, list.children[i]); });
}

/** A sheet of recorder paper: a row of dates and any number of strips. */
export class Sheet {
  /**
   * @param root      an empty element
   * @param utc       whether the dates are in UTC instead of local time
   * @param timeLabel names the way through time for screen readers; without it, only the current values are shown
   * @param onSelect  called with a strip and a time range when the user has dragged across that strip
   */
  constructor(root, { utc = false, timeLabel = null, onSelect = null } = {}) {
    Object.assign(this, { root, utc, from: 0, to: 1, strips: [], past: null, dragging: false });
    root.classList.toggle("selectable", onSelect !== null);
    this.scale = el("span", { className: "scale" });
    this.when = el("span", { className: "when", hidden: true });
    this.axis = el("div", { className: "axis" }, this.when);
    this.thin = svg("path", {});
    this.strong = svg("path", { class: "strong" });
    this.cursor = el("span", { className: "cursor", hidden: true });
    this.list = el("ul", { className: "strips" });
    this.list.setAttribute("role", "list"); // WebKit forgets it for lists without bullets
    root.append(
      el("div", { className: "dates" }, this.scale, this.axis),
      el("div", { className: "paper" },
        el("div", { className: "under" }, svg("svg", { viewBox: "0 0 100 1", preserveAspectRatio: "none", "aria-hidden": "true" }, this.thin, this.strong)),
        this.list, el("div", { className: "over" }, this.cursor)));
    new ResizeObserver(() => this.rule()).observe(this.axis);
    if (timeLabel) this.letLookBack(timeLabel);
    if (onSelect) this.letSelect(onSelect);
  }

  /** Draws these strips from top to bottom. The lead speaks for all when the user moves through time by keyboard. */
  show(from, to, strips, lead = strips[0]) {
    Object.assign(this, { from, to, strips, lead });
    place(this.list, strips.map((s) => s.element));
    strips.forEach((s) => s.draw(this));
    this.width = 0;
    this.rule();
    this.lookAt(this.past === null ? null : Math.min(to, Math.max(from, this.past)));
  }

  /** Draws one of the strips again. */
  redraw(strip) {
    strip.draw(this);
    strip.lookAt(this.past);
  }

  x(time) {
    return ((time - this.from) / (this.to - this.from)) * 100;
  }

  /** The same, but never beyond the ends of the paper. */
  xWithin(time) {
    return Math.min(100, Math.max(0, this.x(time)));
  }

  timeAt(event) {
    const box = this.axis.getBoundingClientRect();
    return this.from + ((event.clientX - box.left) / box.width) * (this.to - this.from);
  }

  /** Draws the lines and dates of the paper, as many as fit into the width. */
  rule() {
    const width = this.axis.clientWidth;
    if (!width || width === this.width) return; // the tab is not open, or nothing changed
    this.width = width;
    const { from, to, utc } = this;
    const space = ([unit, step]) => (step * LENGTHS[unit] * width) / (to - from);
    const [unit, step] = STEPS.find((s) => space(s) >= 42) || STEPS[STEPS.length - 1];
    const lines = (times) => times.map((time) => `M${this.x(time).toFixed(3)} 0V1`).join("");
    this.thin.setAttribute("d", lines(starts(unit, step, from, to, utc)));
    this.strong.setAttribute("d", LARGER[unit] ? lines(starts(LARGER[unit], 1, from, to, utc)) : "");
    const margin = this.axis.offsetLeft ? 16 : 28; // the first date may reach over to the names, if they are there
    const dates = starts(unit, space([unit, step]) >= 84 ? step : 2 * step, from, to, utc)
      .filter((time) => (this.x(time) / 100) * width > margin && (1 - this.x(time) / 100) * width > 10);
    this.axis.replaceChildren(...dates.map((time) => {
      const date = el("span", { textContent: label(unit, time, utc) });
      date.style.left = `${this.x(time)}%`;
      return date;
    }), this.when);
    this.placeNotes();
  }

  /** Puts each note into its box, or beside it, or leaves it out where there is no room. */
  placeNotes() {
    const notes = this.strips.flatMap((strip) => strip.notes.map((entry) => ({ strip, ...entry })));
    const sizes = notes.map(({ note }) => note.offsetWidth + 8);
    notes.forEach(({ strip, note, from, to, beside }, i) => {
      const [left, right] = [from, to].map((time) => (this.xWithin(time) / 100) * this.width);
      const inside = right - left >= sizes[i] + 8;
      const start = inside ? left + 8 : right + sizes[i] <= this.width ? right + 8 : left - sizes[i];
      const times = [start, start + sizes[i]].map((x) => this.from + (x / this.width) * (this.to - this.from));
      note.style.left = `${start}px`;
      note.style.top = `${strip.freeHeight(...times)}%`;
      note.style.visibility = inside || (beside && start >= 0) ? "" : "hidden";
    });
  }

  // ── Looking back ────────────────────────────────────────────────────

  /** Shows the values of this time instead of the current ones, or those again. */
  lookAt(time) {
    this.past = time;
    const past = time !== null;
    this.root.classList.toggle("past", past);
    this.cursor.hidden = !past;
    this.when.hidden = !past;
    this.strips.forEach((s) => s.lookAt(time));
    const date = formatMoment(new Date((past ? time : this.to) * 1000), this.utc);
    if (past) {
      this.cursor.style.left = `${this.x(time)}%`;
      this.when.style.left = `${this.x(time)}%`;
      this.when.style.transform = `translate(-${this.x(time)}%, -50%)`; // never beyond the ends of the axis
      this.when.textContent = date;
    }
    if (this.axis.hasAttribute("role")) {
      Object.entries({ min: this.from, max: this.to, now: past ? time : this.to, text: `${date}. ${this.lead ? this.lead.says() : ""}` })
        .forEach(([name, value]) => this.axis.setAttribute(`aria-value${name}`, value));
    }
  }

  letLookBack(timeLabel) {
    this.axis.setAttribute("role", "slider");
    this.axis.setAttribute("aria-label", timeLabel);
    this.axis.tabIndex = 0;
    const point = (event) => {
      const time = this.timeAt(event);
      const over = this.axis.contains(event.target) || this.strips.some((s) => s.track.contains(event.target));
      this.lookAt(over && time >= this.from && time <= this.to ? time : null);
    };
    [this.axis, this.list].forEach((area) => {
      area.addEventListener("pointermove", point);
      area.addEventListener("pointerdown", point);
      area.addEventListener("pointerleave", () => this.lookAt(null));
    });
    this.axis.addEventListener("blur", () => this.lookAt(null));
    this.axis.addEventListener("keydown", (event) => {
      if (event.key === "Escape") this.lookAt(null);
      const steps = { ArrowLeft: -1, ArrowDown: -1, ArrowRight: 1, ArrowUp: 1, PageDown: -20, PageUp: 20, Home: -Infinity, End: Infinity }[event.key];
      if (!steps) return;
      event.preventDefault();
      const pace = Math.max(this.lead ? this.lead.pace : 0, (this.to - this.from) / 1000);
      this.lookAt(Math.min(this.to, Math.max(this.from, (this.past ?? this.to) + steps * pace)));
    });
  }

  // ── Selecting ───────────────────────────────────────────────────────

  letSelect(onSelect) {
    let strip = null;
    let start = 0;
    let range = null;
    const end = () => { this.dragging = false; strip = null; range = null; };
    this.list.addEventListener("pointerdown", (event) => {
      strip = (event.button === 0 && this.strips.find((s) => s.track.contains(event.target))) || null;
      if (!strip) return;
      this.dragging = true;
      start = this.timeAt(event);
      strip.track.setPointerCapture(event.pointerId);
    });
    this.list.addEventListener("pointermove", (event) => {
      if (!strip) return;
      const time = Math.min(this.to, Math.max(this.from, this.timeAt(event)));
      if (!range && Math.abs(this.x(time) - this.x(start)) * this.width < 400) return; // 4 pixels: still a click
      range = [Math.floor(Math.min(start, time) / 60) * 60, Math.ceil(Math.max(start, time) / 60) * 60]; // whole minutes
      strip.select(...range);
    });
    this.list.addEventListener("pointerup", () => {
      const [selected, times] = [strip, range];
      end();
      if (selected && times) onSelect(selected, ...times);
    });
    this.list.addEventListener("pointercancel", () => { if (strip) strip.select(null); end(); });
  }
}

// ── Strips ───────────────────────────────────────────────────────────────

/** Where the line has to stop: at these times, and at pauses, which are much longer than the distances next to them. */
function stops(times, breaks, pauses) {
  const distance = (i) => (i > 0 && i < times.length ? times[i] - times[i - 1] : 0);
  return times.map((time, i) => i > 0 && (breaks.some((b) => b > times[i - 1] && b <= time)
    || (pauses && distance(i) > 3 * (Math.max(distance(i - 1), distance(i + 1)) || Infinity))));
}

let gradients = 0;

/** One line on the paper, with a name on its left and a reading on its right. */
export class Strip {
  constructor(name, reading) {
    this.gradient = `zones-${gradients += 1}`;
    this.zones = svg("linearGradient", { id: this.gradient, gradientUnits: "userSpaceOnUse", x1: 0, x2: 0, y1: 0, y2: 100 });
    this.area = svg("path", { fill: `url(#${this.gradient})` });
    this.limitLines = svg("path", { class: "limits" });
    this.line = svg("path", { class: "line" });
    this.num = el("span", { className: "num" });
    this.then = el("span", { className: "then" });
    this.value = el("span", { className: "value" }, this.num, this.then); // for the reading, if it has one
    this.limitNames = el("div", {});
    this.severity = el("span", { className: "severity", hidden: true });
    this.boxes = el("div", { className: "boxes" });
    this.selection = el("span", { className: "selection", hidden: true });
    this.dot = el("span", { className: "dot", hidden: true });
    this.pen = el("span", { className: "pen", hidden: true });
    this.track = el("div", { className: "track" }, this.boxes,
      svg("svg", { viewBox: "0 0 1000 100", preserveAspectRatio: "none", "aria-hidden": "true" }, this.zones, this.area, this.limitLines, this.line),
      this.limitNames, this.severity, this.selection, this.dot, this.pen);
    this.element = el("li", { className: "strip" }, name, this.track, reading);
    this.notes = [];
    this.set({});
  }

  /**
   * What to draw the next time.
   *
   * @param times  in ascending order
   * @param values one per time, null where it is missing
   * @param scale  from valueScale()
   * @param now    the current value, if there is one
   * @param limits [{ zone, value, line, text }] in ascending order: where each zone starts, whether a line shows it, and its name
   * @param marks  boxes over time ranges: [{ from, to, className, text, beside }]
   * @param breaks times that the line must not run across
   * @param pauses whether the line also stops where nothing was recorded for a while
   * @param text   what it is, for screen readers
   */
  set({ times = [], values = [], scale = valueScale([]), now = null, limits = [], marks = [], breaks = [], pauses = true, text = "" }) {
    Object.assign(this, { times, values, scale, now, limits, marks, breaks, pauses, text });
  }

  y(value) {
    return 100 - ((value - this.scale.low) / (this.scale.high - this.scale.low)) * 100;
  }

  draw(sheet) {
    this.sheet = sheet;
    this.drawLine();
    this.drawLimits();
    this.pen.hidden = this.now === null;
    if (this.now !== null) this.pen.style.top = `${this.y(this.now)}%`;
    this.num.textContent = formatNumber(this.now, this.scale.digits);
    const count = this.times.length;
    this.pace = count > 1 ? (this.times[count - 1] - this.times[0]) / (count - 1) : 0;
    this.notes = [];
    this.boxes.replaceChildren(...this.marks.flatMap(({ from, to, className, text, beside = false }) => {
      const box = el("span", { className: `box ${className}`, title: text || "" });
      this.lay(box, from, to);
      if (!text) return [box];
      const note = el("span", { className: "note", textContent: text });
      this.notes.push({ note, from, to, beside });
      return [box, note];
    }));
  }

  drawLine() {
    const stop = stops(this.times, this.breaks, this.pauses);
    const points = this.times.map((time, i) => (this.values[i] === null ? null
      : `${(10 * this.sheet.x(time)).toFixed(1)} ${this.y(this.values[i]).toFixed(2)}`));
    let line = "";
    let area = "";
    let piece = []; // what is below the line has no gaps where single values are missing
    const endPiece = () => {
      if (piece.length > 1) area += `M${piece[0].split(" ")[0]} 100L${piece.join("L")}L${piece[piece.length - 1].split(" ")[0]} 100Z`;
      piece = [];
    };
    points.forEach((point, i) => {
      if (stop[i]) endPiece();
      if (point === null) return;
      piece.push(point);
      const starting = stop[i] || i === 0 || points[i - 1] === null;
      const alone = starting && (i === points.length - 1 || points[i + 1] === null || stop[i + 1]);
      line += alone ? `M${point}h.1` : `${starting ? "M" : "L"}${point}`; // a value between two gaps is a dot
    });
    endPiece();
    this.line.setAttribute("d", line);
    this.area.setAttribute("d", this.limits.length ? area : "");
  }

  drawLimits() {
    const zones = [...this.limits].reverse().map(({ zone, value }) => ({ zone, end: Math.max(0, this.y(value)) }));
    this.zones.replaceChildren(...zones.flatMap(({ zone, end }, i) =>
      [i ? zones[i - 1].end : 0, end].map((at) => svg("stop", { offset: at / 100, class: zone }))),
      ...zones.slice(-1).map(({ end }) => svg("stop", { offset: end / 100, class: "normal" })));
    this.limitLines.setAttribute("d", this.limits.filter(({ line }) => line).map(({ value }) => `M0 ${this.y(value).toFixed(2)}H1000`).join(""));
    this.limitNames.replaceChildren();
    let above = -Infinity;
    [...this.limits].reverse().filter(({ text }) => text).forEach(({ value, text }) => {
      const y = this.y(value);
      if (y - above < 10) return; // no room for the text; the scale at the end still shows the zone
      above = y;
      const name = el("span", { className: y < 10 ? "limit under-line" : "limit", textContent: text });
      name.style.top = `${y}%`;
      this.limitNames.append(name);
    });
    this.severity.hidden = !this.limits.some(({ text }) => text);
    this.severity.style.background = `linear-gradient(${zones.map(({ zone, end }) => `var(--${zone}) 0 ${end}%`).concat("var(--normal) 0").join(", ")})`;
  }

  /** Lays a box over a time range. */
  lay(box, from, to) {
    const [left, right] = [from, to].map((time) => this.sheet.xWithin(time));
    Object.assign(box.style, { left: `${left}%`, width: `${right - left}%` });
  }

  /** Where a text does not cover the line during this time, in percent of the height. */
  freeHeight(from, to) {
    const values = this.values.filter((v, i) => v !== null && this.times[i] >= from && this.times[i] <= to);
    if (!values.length) return 50;
    return this.y(values.reduce((sum, v) => sum + v) / values.length) < 50 ? 75 : 25;
  }

  /** Shows the value of this time instead of the current one, or that again. */
  lookAt(time) {
    let nearest = -1;
    if (time !== null) {
      this.times.forEach((t, i) => { if (nearest < 0 || Math.abs(t - time) < Math.abs(this.times[nearest] - time)) nearest = i; });
      const reach = Math.max(1.5 * this.pace, (this.sheet.to - this.sheet.from) / 100);
      if (nearest >= 0 && Math.abs(this.times[nearest] - time) > reach) nearest = -1; // nothing was recorded then
    }
    const value = nearest < 0 ? null : this.values[nearest];
    this.then.textContent = time === null ? "" : formatNumber(value, this.scale.digits);
    this.dot.hidden = value === null;
    if (value !== null) Object.assign(this.dot.style, { left: `${this.sheet.x(this.times[nearest])}%`, top: `${this.y(value)}%` });
  }

  says() {
    return `${this.text}: ${this.then.textContent || this.num.textContent}`;
  }

  /** Marks a time range that the user is choosing, or none if from is null. */
  select(from, to) {
    this.selection.hidden = from === null;
    if (from !== null) this.lay(this.selection, from, to);
  }
}
