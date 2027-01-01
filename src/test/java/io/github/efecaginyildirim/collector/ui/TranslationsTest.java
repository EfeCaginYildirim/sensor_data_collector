package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.credential.CredentialStore;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** The page's English and French texts in {@code i18n.js}, against each other and against the page that uses them. */
class TranslationsTest {

    static final Pattern ENTRY = Pattern.compile("\\s*\"([^\"]+)\": \"((?:[^\"\\\\]|\\\\.)+)\",");
    /** Texts that a script looks up by a computed key, such as {@code t(`zone.${name}`)}. */
    static final Pattern COMPUTED = Pattern.compile("(feature|unit|zone|limit|result|kept)\\..+|funnel\\.(hourly|daily)\\..+");
    /** Texts that really are the same in both languages. */
    static final Set<String> SAME = Set.of("nav.sections", "zone.normal",
        "runs.seconds", "export.format", "field.time", "settings.version", "feature.KURTACCL", "feature.FTF",
        "unit.VRMS", "unit.GRMSACCL", "unit.LOAD");

    final String html = read("index.html");
    final String script = Stream.of("app", "page", "strips", "monitors", "collect", "data", "selection", "settings", "news")
        .map(module -> read(module + ".js")).collect(Collectors.joining());
    final Map<String, String> english = texts("en");
    final Map<String, String> french = texts("fr");

    @Test
    void everyTextExistsInBothLanguages() {
        assertEquals(Set.of(), without(english.keySet(), french.keySet()), "missing in French");
        assertEquals(Set.of(), without(french.keySet(), english.keySet()), "missing in English");
    }

    @Test
    void noTextWasForgottenInTranslation() {
        assertEquals(new TreeSet<>(SAME), find("(\\S+)", english.keySet().stream()
            .filter(key -> english.get(key).equals(french.get(key))).collect(Collectors.joining(" "))));
    }

    @Test
    void bothLanguagesFillInTheSameValues() {
        english.forEach((key, text) -> assertEquals(placeholders(text), placeholders(french.getOrDefault(key, "")), key));
    }

    @Test
    void thePageOnlyAsksForTextsThatExist() {
        Set<String> used = find("data-i18n[a-z-]*=\"([^\"]+)\"", html);
        used.addAll(find("\\bt\\(\"([^\"]+)\"", script));
        find("\\bplural\\(\"([^\"]+)\"", script).forEach(key -> used.addAll(List.of(key + ".one", key + ".other")));
        assertTrue(used.size() > 100, "found only " + used);
        assertEquals(Set.of(), without(used, english.keySet()));
    }

    @Test
    void noTextIsLeftOverFromAnEarlierPage() {
        Set<String> used = find("\"([^\"\\s]+)\"", html + script);
        find("\\bplural\\(\"([^\"]+)\"", script).forEach(key -> used.addAll(List.of(key + ".one", key + ".other")));
        english.keySet().stream().filter(key -> COMPUTED.matcher(key).matches()).forEach(used::add);
        assertEquals(Set.of(), without(english.keySet(), used));
    }

    @Test
    void theEnglishInThePageIsTheEnglishInTheTable() {
        Pattern.compile("data-i18n=\"([^\"]+)\"[^>]*>([^<]+)<").matcher(html).results()
            .forEach(m -> assertEquals(english.get(m.group(1)), m.group(2), m.group(1)));
    }

    @Test
    void thePageCanNameEveryPlaceOfThePassword() {
        Set<String> places = new TreeSet<>(Set.of("file"));
        for (CredentialStore.Kind store : CredentialStore.Kind.values()) {
            places.add(store.name().toLowerCase(Locale.ROOT));
            assertTrue(read("i18n.js").contains("  [/" + store.label() + "/, "), "its name in messages needs a translation: " + store);
        }
        assertEquals(places, find("^kept\\.(.+)", String.join("\n", english.keySet())));
    }

    /** One language's table. Every line must be understood, so that nothing escapes the checks above. */
    private static Map<String, String> texts(String language) {
        List<String> lines = read("i18n.js").lines()
            .dropWhile(line -> !line.equals("  " + language + ": {")).skip(1)
            .takeWhile(line -> !line.equals("  },"))
            .filter(line -> !line.isBlank()).toList();
        assertFalse(lines.isEmpty(), "no table for " + language);
        Map<String, String> texts = new LinkedHashMap<>();
        for (String line : lines) {
            Matcher entry = ENTRY.matcher(line);
            assertTrue(entry.matches(), "not a text: " + line);
            assertNull(texts.put(entry.group(1), entry.group(2)), "twice: " + line);
        }
        return texts;
    }

    private static Set<String> placeholders(String text) {
        return find("\\{(\\w+)}", text);
    }

    private static Set<String> find(String regex, String text) {
        return Pattern.compile(regex, Pattern.MULTILINE).matcher(text).results().map(m -> m.group(1)).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> without(Set<String> keys, Set<String> others) {
        Set<String> rest = new TreeSet<>(keys);
        rest.removeAll(others);
        return rest;
    }

    private static String read(String file) {
        try (InputStream in = TranslationsTest.class.getResourceAsStream("/ui/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
