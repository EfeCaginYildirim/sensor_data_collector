package io.github.efecaginyildirim.collector.ui;

import com.microsoft.playwright.Route;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LanguageUiTest extends AbstractUiTest {

    /** Everything the user can read or hear on the current tab, entries of drop-down lists included. */
    static final String SHOWN = """
        () => {
          const shown = [];
          const texts = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
          while (texts.nextNode()) {
            const parent = texts.currentNode.parentElement;
            const isPlace = parent.closest("optgroup"); // time zones, which are not translated
            if (!isPlace && (parent.closest("select") || parent).checkVisibility()) shown.push(texts.currentNode.data.trim());
          }
          for (const e of document.querySelectorAll("*")) {
            for (const name of ["placeholder", "aria-label", "title"]) if (e.checkVisibility() && e.hasAttribute(name)) shown.push(e.getAttribute(name));
          }
          return shown.filter(Boolean);
        }""";

    @Test
    void noEnglishIsLeftOnThePageInFrench() throws Exception {
        collect();
        open("Monitors");
        choose("Language", "Français");
        assertThat(page.locator("html")).hasAttribute("lang", "fr");
        assertThat(page.locator(".monitor").first()).containsText("362 échantillons");

        TranslationsTest texts = new TranslationsTest();
        List<Pattern> english = texts.english.entrySet().stream()
            .filter(e -> !e.getValue().equals(texts.french.get(e.getKey())))
            .map(e -> Pattern.compile(Pattern.quote(e.getValue()).replaceAll("\\{\\w+}", "\\\\E.+\\\\Q"))).toList();
        onEveryTab(tab -> {
            List<?> shown = (List<?>) page.evaluate(SHOWN);
            assertEquals(List.of(), shown.stream().filter(text -> english.stream().anyMatch(p -> p.matcher((String) text).matches())).toList(), tab);
        });
    }

    @Test
    void theLanguageIsRememberedAndTheServersMessagesAreTranslatedToo() {
        open("Settings");
        choose("Language", "Français");
        assertThat(tab("Paramètres")).hasAttribute("aria-selected", "true");
        page.reload();
        assertThat(tab("Paramètres")).isVisible();

        chooseVendorApi();
        button("Enregistrer les paramètres").click();
        assertThat(page.locator("#problems li").first()).hasText("« URL de base » est obligatoire");
    }

    @Test
    void aRequestCutOffByTheReloadIsNotTakenForAStoppedApp() throws Exception {
        collect();
        List<Route> held = new ArrayList<>();
        page.route("**/series*", held::add);
        open("Monitors");
        page.waitForCondition(() -> !held.isEmpty());

        choose("Language", "Français"); // reloads the page

        assertThat(tab("Capteurs")).isVisible();
    }

    @Test
    void anAnswerCutOffByTheReloadIsNotUsed() throws Exception {
        collect();
        page.addInitScript("""
            {
              const real = fetch;
              fetch = async (path, options) => path.includes("/series?") ? new Response(new ReadableStream({
                start(answer) { addEventListener("beforeunload", () => answer.error(new TypeError("cut off"))); }
              })) : real(path, options);
            }""");
        open("Monitors");
        assertThat(page.locator("#detail")).isVisible(); // the chart's answer has begun

        choose("Language", "Français"); // reloads the page

        assertThat(tab("Capteurs")).isVisible();
    }
}
