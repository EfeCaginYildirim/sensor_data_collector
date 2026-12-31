package io.github.efecaginyildirim.collector.forecast;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class LimitForecastTest {

    static final Instant NOW = Instant.parse("2025-06-01T10:00:00Z");
    static final double LIMIT = 4.5;
    /** 4.0 now, and 0.15 more every week, so that it reaches the limit after 3.3 weeks. */
    static final DoubleUnaryOperator RISING = weeks -> 4.0 + 0.15 * weeks;

    // ─── The range ───────────────────────────────────────────────────────────────

    @Test
    void aRiseByTheSameAmountEveryWeekEndsInTheRange() {
        assertEquals(Optional.of(new LimitForecast(2, 4)), forecast(RISING), "after 3.3 weeks");
        assertEquals(Optional.of(new LimitForecast(2, 3)), forecast(weeks -> 4.0 + 0.2 * weeks), "after 2.5 weeks");
    }

    @Test
    void aRiseByTheSamePercentageEveryWeekEndsInTheRange() {
        assertEquals(Optional.of(new LimitForecast(2, 4)), forecast(weeks -> 4.0 * Math.pow(1.05, weeks)), "after 2.4 weeks");
    }

    @Test
    void anUnevenRiseMakesTheRangeWider() {
        assertEquals(Optional.of(new LimitForecast(2, 3)), forecast(weekly(3.25, 3.45, 3.65, 3.85)));
        assertEquals(Optional.of(new LimitForecast(1, 3)), forecast(weekly(3.05, 3.25, 3.65, 3.85)));
    }

    @Test
    void aLimitThatMayBeReachedAnyDayIsAtMostAWeekAway() {
        assertEquals(Optional.of(new LimitForecast(0, 1)), forecast(weeks -> 4.45 + 0.1 * weeks));
        assertEquals(Optional.of(new LimitForecast(0, 1)), forecast(weekly(4.19, 4.29, 4.39, 4.49)), "practically there");
    }

    @Test
    void aLimitThatWasReachedOnASingleDayMayBeReachedAgainAnyDay() {
        assertEquals(Optional.of(new LimitForecast(0, 4)), forecast(weeks -> weeks > -1 / 7.0 ? 4.6 : RISING.applyAsDouble(weeks)));
    }

    @Test
    void theRangeIsNeverShorterThanAWeek() {
        assertEquals(Optional.of(new LimitForecast(0, 1)), forecast(weekly(4.08, 4.18, 4.28, 4.38)));
    }

    @Test
    void theWeeksCountFromNowAndNotFromTheNewestValue() {
        NavigableMap<Instant, Double> rising = history(28, RISING);
        assertEquals(Optional.of(new LimitForecast(1, 3)), LimitForecast.of(rising, LIMIT, NOW.plus(Duration.ofDays(6))));
        assertEquals(Optional.of(new LimitForecast(2, 4)), LimitForecast.of(rising, LIMIT, NOW.minusSeconds(3600)), "a slow clock");
    }

    // ─── No forecast ─────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0} a week")
    @ValueSource(doubles = {0, -0.1})
    void aReadingThatStaysOrFallsHasNoForecast(double rise) {
        assertEquals(Optional.empty(), forecast(weeks -> 4.0 + rise * weeks));
    }

    @Test
    void aLimitMoreThanEightWeeksAwayIsTooFar() {
        assertEquals(Optional.of(new LimitForecast(7, 8)), forecast(weeks -> 4.0 + 0.0625 * weeks), "after 8 weeks");
        assertEquals(Optional.empty(), forecast(weeks -> 4.0 + 0.061 * weeks), "after 8.2 weeks");
    }

    @Test
    void everyWeekHasToBeHigherThanTheOneBefore() {
        assertEquals(Optional.empty(), forecast(weekly(3.6, 3.8, 3.8, 4.0)));
        assertEquals(Optional.empty(), forecast(weekly(3.6, 3.9, 3.8, 4.0)));
    }

    @Test
    void aSingleStepIsNotATrend() { // as after the sensor was mounted again
        Random noise = new Random(1);
        assertEquals(Optional.empty(), forecast(weeks -> (weeks < -1.5 ? 3.0 : 4.0) + 0.01 * noise.nextGaussian()));
    }

    @ParameterizedTest(name = "limit {0}")
    @ValueSource(doubles = {3.9, 3.0, 0})
    void aLimitThatHasBeenReachedHasNoForecast(double limit) {
        assertEquals(Optional.empty(), LimitForecast.of(history(28, RISING), limit, NOW));
        assertEquals(Optional.empty(), LimitForecast.of(history(28, weekly(1, 2, 3, 4)), 4, NOW), "exactly");
    }

    @Test
    void aForecastNeedsFourWeeksWithValuesOnFourDaysEach() {
        assertEquals(Optional.empty(), LimitForecast.of(new TreeMap<>(), LIMIT, NOW));
        assertEquals(Optional.empty(), LimitForecast.of(history(24, RISING), LIMIT, NOW), "3 days of the first week");
        assertTrue(LimitForecast.of(history(25, RISING), LIMIT, NOW).isPresent(), "4 days of the first week");
    }

    @Test
    void aForecastNeedsAValueOfTheLastSevenDays() {
        Instant later = NOW.plus(Duration.ofDays(7));
        assertTrue(LimitForecast.of(history(28, RISING), LIMIT, later).isPresent());
        assertEquals(Optional.empty(), LimitForecast.of(history(28, RISING), LIMIT, later.plusSeconds(1)));
    }

    @Test
    void aReadingAroundZeroHasNoForecastBecauseItCannotGrowByAPercentage() {
        assertEquals(Optional.empty(), LimitForecast.of(history(28, weeks -> 12 + 4 * weeks), 20, NOW), "from -2 °C");
    }

    // ─── Noise ───────────────────────────────────────────────────────────────────

    @Test
    void outliersMissingValuesAndStandstillsDoNotMatter() {
        Optional<LimitForecast> expected = Optional.of(new LimitForecast(2, 4)); // as without them

        assertEquals(expected, forecast(weeks -> RISING.applyAsDouble(weeks) * (Math.round(-28 * weeks) % 23 == 0 ? 10 : 1)));
        assertEquals(expected, forecast(weeks -> isStill(weeks) ? 0.01 : RISING.applyAsDouble(weeks)));

        NavigableMap<Instant, Double> gaps = history(28, RISING);
        gaps.keySet().removeIf(time -> Duration.between(time, NOW).toHours() / 6 % 3 == 0);
        assertEquals(expected, LimitForecast.of(gaps, LIMIT, NOW));
    }

    @ParameterizedTest(name = "{0} %")
    @ValueSource(ints = {1, 3, 10, 30})
    void noiseAloneRarelyLooksLikeATrend(int percent) {
        Random noise = new Random(percent);
        int forecasts = 0;
        for (int i = 0; i < 1000; i++) {
            forecasts += forecast(weeks -> 4.2 * (1 + percent / 100.0 * noise.nextGaussian())).isPresent() ? 1 : 0;
        }
        assertTrue(forecasts < 1000 / 24, forecasts + " of 1000"); // four weeks have 24 orders, and only one of them rises
    }

    // ─── helpers ─────────────────────────────────────────────────────────────────

    /** @param value the reading at a time in weeks from now, which is 0 or negative */
    static Optional<LimitForecast> forecast(DoubleUnaryOperator value) {
        return LimitForecast.of(history(28, value), LIMIT, NOW);
    }

    /** Four samples a day; the last one is from now. */
    static NavigableMap<Instant, Double> history(int days, DoubleUnaryOperator value) {
        NavigableMap<Instant, Double> history = new TreeMap<>();
        for (int i = 0; i < 4 * days; i++) {
            history.put(NOW.minus(Duration.ofHours(6 * i)), value.applyAsDouble(-i / 28.0));
        }
        return history;
    }

    /** The same value during a whole week, from the first of the four to the last. */
    static DoubleUnaryOperator weekly(double... values) {
        return weeks -> values[(int) Math.ceil(weeks) + 3];
    }

    /** Two days of every week. */
    static boolean isStill(double weeks) {
        return Math.floorMod((int) Math.ceil(7 * weeks), 7) > 4;
    }
}
