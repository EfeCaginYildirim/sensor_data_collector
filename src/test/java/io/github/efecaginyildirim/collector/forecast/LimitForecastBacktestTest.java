package io.github.efecaginyildirim.collector.forecast;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.efecaginyildirim.collector.fakeapi.SyntheticFleet;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.github.efecaginyildirim.collector.model.ComputedFeature.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Forecasts from the data up to a day, compared with the day on which the limit was really reached. The
 * README quotes these numbers, so change them there, too. They are about synthetic motors, whose wear is
 * more regular than that of real ones.
 */
class LimitForecastBacktestTest {

    static final Instant TODAY = Instant.parse("2025-06-01T10:00:00Z");
    static final int FIRST = -150; // the days around it that have samples
    static final int LAST = 160;
    static final int MOTORS = 100;
    static final int NEVER = Integer.MAX_VALUE;
    /** Of every three monitors in a fleet, the first one wears out. */
    static final int WEARING = 1;
    static final int HEALTHY = 2;

    static final List<ComputedFeature> VELOCITIES = List.of(VRMSX, VRMSY, VRMSZ);
    static final double[] VELOCITY_LIMITS = {2.8, 4.5, 7.1};

    /** A day on which the app looks for a forecast, and after how many days the limit was reached. */
    record Day(Optional<LimitForecast> forecast, int reached) {
        String outcome() {
            LimitForecast weeks = forecast.orElseThrow();
            return reached == NEVER ? "never" : reached < 7 * weeks.from() ? "before" : reached > 7 * weeks.to() ? "after" : "within";
        }
    }

    @Test
    void velocityOfWearingMotors() {
        List<Day> days = days(WEARING, VELOCITIES, VELOCITY_LIMITS);

        assertEquals("3567 forecasts: 72 % within, 1 % before, 1 % after, 26 % never", summary(days, 1, 8));
        assertEquals("1024 forecasts: 84 % within, 0 % before, 3 % after, 13 % never", summary(days, 1, 2));
        assertEquals("1018 forecasts: 72 % within, 0 % before, 1 % after, 27 % never", summary(days, 3, 4));
        assertEquals("890 forecasts: 65 % within, 0 % before, 1 % after, 34 % never", summary(days, 5, 6));
        assertEquals("635 forecasts: 63 % within, 2 % before, 0 % after, 34 % never", summary(days, 7, 8));
        assertEquals(77, percentForecastOneToFourWeeksAhead(days));
    }

    /** The motors stay below their real limits of 60, 70 and 80 °C. */
    @Test
    void temperatureOfWearingMotorsWithLowerLimits() {
        List<Day> days = days(WEARING, List.of(TA), 48, 51, 54);

        assertEquals("757 forecasts: 99 % within, 1 % before, 0 % after, 0 % never", summary(days, 1, 8));
        assertEquals(30, percentForecastOneToFourWeeksAhead(days));
    }

    @Test
    void healthyMotorsHaveNoForecast() {
        List<Day> days = Stream.concat(days(HEALTHY, VELOCITIES, VELOCITY_LIMITS).stream(), days(HEALTHY, List.of(TA), 48, 51, 54).stream()).toList();

        assertEquals(16_400, days.size());
        assertEquals(0, days.stream().filter(day -> day.forecast().isPresent()).count());
    }

    /** What came of the forecasts whose range ends after so many weeks. */
    private static String summary(List<Day> days, int fewest, int most) {
        Map<String, Long> outcomes = days.stream()
            .filter(day -> day.forecast().filter(weeks -> weeks.to() >= fewest && weeks.to() <= most).isPresent())
            .collect(Collectors.groupingBy(Day::outcome, Collectors.counting()));
        long all = outcomes.values().stream().mapToLong(n -> n).sum();
        return all + " forecasts: " + Stream.of("within", "before", "after", "never")
            .map(outcome -> Math.round(100.0 * outcomes.getOrDefault(outcome, 0L) / all) + " % " + outcome).collect(Collectors.joining(", "));
    }

    private static long percentForecastOneToFourWeeksAhead(List<Day> days) {
        List<Day> ahead = days.stream().filter(day -> day.reached() >= 7 && day.reached() <= 28).toList();
        return Math.round(100.0 * ahead.stream().filter(day -> day.forecast().isPresent()).count() / ahead.size());
    }

    /** Every fifth day of every motor on which there is a next limit. */
    private static List<Day> days(int monitor, List<ComputedFeature> features, double... limits) {
        return IntStream.range(0, MOTORS).boxed().flatMap(seed -> histories(seed, monitor, features).stream())
            .flatMap(history -> days(history, limits)).toList();
    }

    private static Stream<Day> days(NavigableMap<Instant, Double> history, double[] limits) {
        double[] medians = IntStream.rangeClosed(FIRST, LAST).mapToDouble(day -> median(history.subMap(at(day - 1), false, at(day), true).values())).toArray();
        return IntStream.rangeClosed(-90 / 5, 110 / 5).map(i -> 5 * i).boxed().flatMap(day -> {
            OptionalDouble next = Arrays.stream(limits).filter(limit -> limit > medians[day - FIRST]).findFirst();
            return next.stream().mapToObj(limit -> new Day(LimitForecast.of(history.headMap(at(day), true), limit, at(day)),
                IntStream.rangeClosed(1, LAST - day).filter(n -> medians[day - FIRST + n] >= limit).findFirst().orElse(NEVER)));
        });
    }

    /** What the collector would have stored: noisy, with some values missing. */
    private static List<NavigableMap<Instant, Double>> histories(int seed, int monitor, List<ComputedFeature> features) {
        SyntheticFleet fleet = SyntheticFleet.create(1, List.of(1, 2, 3), SyntheticFleet.Options.defaults(seed, TODAY));
        List<NavigableMap<Instant, Double>> histories = new ArrayList<>();
        features.forEach(feature -> histories.add(new TreeMap<>()));
        for (JsonNode sample : fleet.computedFeatures(monitor, at(FIRST), at(LAST))) {
            Instant time = Instant.parse(sample.get("timestamp").asText());
            for (int i = 0; i < features.size(); i++) {
                JsonNode value = sample.get(features.get(i).apiName());
                if (!value.isNull()) {
                    histories.get(i).put(time, value.asDouble());
                }
            }
        }
        return histories;
    }

    private static Instant at(int day) {
        return TODAY.plus(Duration.ofDays(day));
    }

    private static double median(Collection<Double> values) {
        double[] sorted = values.stream().mapToDouble(v -> v).sorted().toArray();
        return sorted.length == 0 ? Double.NaN : (sorted[(sorted.length - 1) / 2] + sorted[sorted.length / 2]) / 2;
    }
}
