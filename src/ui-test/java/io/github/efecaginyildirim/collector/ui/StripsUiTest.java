package io.github.efecaginyildirim.collector.ui;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The strip charts themselves, drawn by the page's own module without any tab around them. */
class StripsUiTest extends AbstractUiTest {

    /** Draws one strip and returns the pieces of its line, each from its first to its last point, with values from 0 to 10. */
    private static final String PIECES = """
        async ({ from, to, ...line }) => {
          const { Sheet, Strip } = await import("/strips.js");
          const strip = new Strip("", "");
          strip.set({ scale: { low: 0, high: 10, digits: 0 }, ...line });
          new Sheet(document.createElement("div")).show(from, to, [strip]);
          const point = (text) => text.split(" ").map(Number).map((n, i) => (i ? (100 - n) / 10 : from + (n / 1000) * (to - from))).join(":");
          return strip.line.getAttribute("d").split("M").slice(1).map((piece) => {
            const points = piece.split("L");
            return piece.includes("h") ? point(piece.split("h")[0]) : `${point(points[0])} to ${point(points[points.length - 1])}`;
          }).join(", ");
        }""";

    /** Draws an empty sheet of this width and returns its dates. */
    private static final String DATES = """
        async ({ from, to, width, utc }) => {
          const { Sheet } = await import("/strips.js");
          const root = document.createElement("div");
          root.className = "sheet";
          root.style.width = `calc(${width}px + var(--name) + var(--reading))`;
          document.body.append(root);
          const sheet = new Sheet(root, { utc });
          sheet.show(from, to, []);
          const dates = [...sheet.axis.querySelectorAll("span:not([hidden])")].map((date) => date.textContent.replace(/\\s/g, " "));
          root.remove();
          return dates.join(", ");
        }""";

    @BeforeEach
    void openThePage() {
        open("Settings");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        [0.4, 7.1]       | 0 to 8
        [0.2, null, 0.6] | 0.0 to 0.8
        [2950, 1474]     | 0 to 4,000
        [60, 100]        | 40 to 120
        [-3, 5]          | -5 to 10
        [5]              | 4 to 6
        [0]              | 0.0 to 0.5
        [null]           | 0 to 1
        """)
    void aScaleHasRoundEndsAndRoomForEveryValue(String values, String ends) {
        assertEquals(ends, page.evaluate("async values => (await import('/strips.js')).valueScale(JSON.parse(values)).ends.join(' to ')", values));
    }

    @Test
    void aLineStopsWhereAValueIsMissing() {
        assertEquals("0:1 to 1:2, 3:4 to 4:5", pieces(List.of(0, 1, 2, 3, 4), "[1, 2, null, 4, 5]", Map.of()));
    }

    @Test
    void aSingleValueBetweenTwoGapsIsADot() {
        assertEquals("0:1 to 1:2, 3:4, 5:5 to 6:6", pieces(List.of(0, 1, 2, 3, 4, 5, 6), "[1, 2, null, 4, null, 5, 6]", Map.of()));
    }

    @Test
    void aLineStopsWhereNothingWasRecordedForAWhile() {
        List<Integer> times = List.of(0, 1, 2, 8, 9, 10);
        assertEquals("0:1 to 2:1, 8:1 to 10:1", pieces(times, "[1, 1, 1, 1, 1, 1]", Map.of()));
        assertEquals("0:1 to 10:1", pieces(times, "[1, 1, 1, 1, 1, 1]", Map.of("pauses", false)));
    }

    @Test
    void aLineDoesNotRunAcrossWhatWasLeftOut() {
        assertEquals("0:1 to 1:1, 3:1 to 4:1", pieces(List.of(0, 1, 3, 4), "[1, 1, 1, 1]", Map.of("breaks", List.of(2))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        2025-03-03 | 2025-06-01 | 750 | Mar 17, Mar 31, Apr 14, Apr 28, May 12, May 26
        2025-03-03 | 2025-06-01 | 250 | Apr, May
        2025-05-29 | 2025-06-01 | 750 | 12:00 PM, May 30, 12:00 PM, May 31, 12:00 PM
        2022-06-01 | 2025-06-01 | 750 | Jul, 2023, Jul, 2024, Jul, 2025
        2015-06-01 | 2025-06-01 | 300 | 2016, 2020, 2024
        """)
    void thePaperHasAsManyDatesAsFit(String from, String to, int width, String dates) {
        assertEquals(dates, dates(from, to, width, true));
    }

    @Test
    void theDatesAreInTheRightTimeZone() {
        assertEquals("May 31, 6:00 AM, 12:00 PM, 6:00 PM", dates("2025-05-30T20:00", "2025-05-31T20:00", 400, true));
        assertEquals("6:00 AM, 12:00 PM, 6:00 PM, Jun 1", dates("2025-05-30T20:00", "2025-05-31T20:00", 400, false)); // Tokyo is 9 hours ahead
    }

    private Object pieces(List<Integer> times, String values, Map<String, Object> options) {
        return page.evaluate("([line, values, options, draw]) => (0, eval)(draw)({ ...line, values: JSON.parse(values), ...options })",
            List.of(Map.of("from", 0, "to", 10, "times", times), values, options, PIECES));
    }

    private Object dates(String from, String to, int width, boolean utc) {
        return page.evaluate(DATES, Map.of("from", seconds(from), "to", seconds(to), "width", width, "utc", utc));
    }

    private static double seconds(String utc) {
        return Instant.parse(utc + (utc.contains("T") ? ":00Z" : "T00:00:00Z")).getEpochSecond();
    }
}
