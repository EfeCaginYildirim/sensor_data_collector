package io.github.efecaginyildirim.collector.forecast;

import io.github.efecaginyildirim.collector.forecast.MonitorForecast.Limit;
import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.model.MonitorInfo.MonitorStatus;
import io.github.efecaginyildirim.collector.model.MonitorInfo.Reading;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;

import static io.github.efecaginyildirim.collector.forecast.LimitForecastTest.NOW;
import static io.github.efecaginyildirim.collector.forecast.LimitForecastTest.history;
import static io.github.efecaginyildirim.collector.forecast.LimitForecastTest.weekly;
import static io.github.efecaginyildirim.collector.model.ComputedFeature.*;
import static org.junit.jupiter.api.Assertions.*;

class MonitorForecastTest {

    static final Reading COOL = temperature(45.0);

    final Map<ComputedFeature, NavigableMap<Instant, Double>> histories = new EnumMap<>(ComputedFeature.class);

    @Test
    void theNextLimitOfAMeasurementIsForecast() {
        rising(VRMSX, 2.5, 0.1); // 2.8 after 3 weeks
        assertEquals(forecast(VRMSX, Limit.ELEVATED, 2, 3), of(velocity(2.5), velocity(1.0), velocity(1.0), COOL));

        rising(VRMSX, 4.0, 0.15);
        assertEquals(forecast(VRMSX, Limit.CAUTION, 2, 4), of(velocity(4.0), velocity(1.0), velocity(1.0), COOL));

        rising(VRMSX, 6.5, 0.2);
        assertEquals(forecast(VRMSX, Limit.WARNING, 2, 3), of(velocity(6.5), velocity(1.0), velocity(1.0), COOL));
    }

    @Test
    void theMeasurementThatGetsThereFirstIsTheOneToAnnounce() {
        rising(VRMSX, 2.5, 0.1);
        rising(TA, 59, 1.5);
        assertEquals(forecast(TA, Limit.ELEVATED, 0, 1), of(velocity(2.5), velocity(1.0), velocity(1.0), temperature(59.0)));

        rising(TA, 55, 1);
        assertEquals(forecast(VRMSX, Limit.ELEVATED, 2, 3), of(velocity(2.5), velocity(1.0), velocity(1.0), temperature(55.0)));

        histories.put(VRMSY, history(28, weekly(1.35, 1.55, 1.95, 2.15))); // no later than the X axis, but maybe earlier
        assertEquals(forecast(VRMSY, Limit.ELEVATED, 1, 3), of(velocity(2.5), velocity(2.15), velocity(1.0), temperature(55.0)));
    }

    @Test
    void aLimitCountsOnlyIfItMakesTheStateOfTheMonitorWorse() {
        rising(VRMSY, 4.0, 0.15); // to the caution limit, but the X axis is there already
        rising(VRMSZ, 2.7, 0.1);
        assertEquals(Optional.empty(), of(velocity(5.0), velocity(4.0), velocity(2.7), COOL));

        rising(VRMSX, 6.0, 0.3);
        assertEquals(forecast(VRMSX, Limit.WARNING, 2, 4), of(velocity(6.0), velocity(4.0), velocity(2.7), COOL));
    }

    @Test
    void aSingleReadingAtALimitIsEnoughForTheState() {
        rising(VRMSX, 4.4, 0.1); // the page shows "Caution" already, so it must not say that this is still to come
        assertEquals(Optional.empty(), of(velocity(4.5), velocity(1.0), velocity(1.0), COOL));
    }

    @Test
    void aLimitBelowTheTypicalValueIsNotAnnouncedDuringAStandstill() {
        rising(VRMSX, 4.0, 0.15);
        assertEquals(forecast(VRMSX, Limit.CAUTION, 2, 4), of(velocity(0.01), velocity(0.01), velocity(0.01), COOL));
    }

    @Test
    void unknownLimitsAreSkipped() {
        rising(VRMSX, 4.0, 0.15);
        assertEquals(forecast(VRMSX, Limit.CAUTION, 2, 4), of(new Reading(4.0, null, 4.5, null), velocity(1.0), velocity(1.0), COOL));
        assertEquals(forecast(VRMSX, Limit.WARNING, 2, 4), of(new Reading(4.0, 2.8, null, 4.5), velocity(1.0), velocity(1.0), COOL));
        assertEquals(forecast(VRMSX, Limit.CAUTION, 2, 4), of(new Reading(null, 2.8, 4.5, 7.1), Reading.UNKNOWN, Reading.UNKNOWN, Reading.UNKNOWN));
        assertEquals(Optional.empty(), of(new Reading(4.0, 2.8, null, null), velocity(1.0), velocity(1.0), COOL));
        assertEquals(Optional.empty(), MonitorForecast.of(1001, MonitorStatus.UNKNOWN, histories, NOW));
    }

    @Test
    void withoutValuesThereIsNoForecast() {
        assertEquals(Optional.empty(), of(velocity(4.0), velocity(4.0), velocity(4.0), COOL));
    }

    // ─── helpers ─────────────────────────────────────────────────────────────────

    /** Four weeks that end at a value now, after rising by the same amount every week. */
    void rising(ComputedFeature feature, double now, double perWeek) {
        histories.put(feature, history(28, weeks -> now + perWeek * weeks));
    }

    Optional<MonitorForecast> of(Reading x, Reading y, Reading z, Reading temperature) {
        return MonitorForecast.of(1001, new MonitorStatus(90, 1, 0, 0, 1485.0, x, y, z, temperature), histories, NOW);
    }

    static Optional<MonitorForecast> forecast(ComputedFeature feature, Limit limit, int from, int to) {
        return Optional.of(new MonitorForecast(1001, feature, limit, new LimitForecast(from, to)));
    }

    static Reading velocity(double value) {
        return new Reading(value, 2.8, 4.5, 7.1);
    }

    static Reading temperature(double value) {
        return new Reading(value, 60.0, 70.0, 80.0);
    }
}
