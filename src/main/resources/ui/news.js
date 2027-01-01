// New versions: the question whether the app may look for them, the line about one, and what the settings say.

import { t } from "./i18n.js";
import { $, $$, api, formatTime, setText, state } from "./page.js";

/** Shows what the last status says about new versions. */
export function show() {
  const news = state.status.updates; // missing if the app does not know its own version
  $("#updates").hidden = !news;
  if (!news) return;

  const available = news.newer ? t("news.available", { version: news.newer }) : "";
  showLine(news.question ? t("news.question") : news.hidden ? "" : available, news.question);
  showResult(news, available);
  $$("[data-release]").forEach((link) => { link.href = news.page || ""; });
}

/** The line under the tabs, which has buttons for either the question or the release. */
function showLine(text, isQuestion) {
  setText($("#news-text"), text);
  $("#news").classList.toggle("idle", !text);
  const focused = document.activeElement;
  $("#news-question").hidden = !isQuestion;
  $("#news-release").hidden = isQuestion || !text;
  if (focused && focused.closest("#news [hidden]")) $(".tabs [aria-selected=true]").focus(); // the button is gone
}

/** When the app last looked and what came out. Only the settings mention a failure. */
function showResult({ lookedAt, failed }, available) {
  const looked = lookedAt ? t(failed ? "settings.lookFailed" : "settings.looked", { time: formatTime(lookedAt) }) : "";
  const newest = lookedAt && !failed ? t("settings.newest") : "";
  setText($("#updates-result"), [looked, available || newest].filter(Boolean).join(" "));
  $("#updates-link").hidden = !available;
}

async function answer(enabled) {
  state.status = await api("/api/updates", { method: "PUT", body: { enabled: String(enabled) } });
  $("[name='updates.enabled']").checked = enabled; // or saving the settings would take the answer back
  show();
}

async function hide() {
  state.status = await api("/api/updates/hide", { method: "POST" });
  show();
}

/** The app's window shows no other pages, so the app has to ask the browser. */
function openRelease(event) {
  if (!state.window) return;
  event.preventDefault();
  api("/api/updates/open", { method: "POST" });
}

export function start() {
  $("#news-yes").addEventListener("click", () => answer(true));
  $("#news-no").addEventListener("click", () => answer(false));
  $("#news-hide").addEventListener("click", hide);
  $$("[data-release]").forEach((link) => link.addEventListener("click", openRelease));
}
