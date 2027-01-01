package io.github.efecaginyildirim.collector.forecast;

import io.github.efecaginyildirim.collector.model.ComputedFeature;
import io.github.efecaginyildirim.collector.model.MonitorInfo.MonitorStatus;
import io.github.efecaginyildirim.collector.model.MonitorInfo.Reading;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The next limit that makes the state of a monitor worse, and when it is reached. The state is that of the
 * worst measurement, so one of them is enough: this is the one whose range ends first. Another one with a
 * wider range, or without a forecast, can still get there sooner.
 *
 * @param monitorId monitor id
 * @param feature   the measurement
 * @param limit     the limit that it reaches
 * @param weeks     when
 */
public record MonitorForecast(int monitorId, ComputedFeature feature, Limit limit, LimitForecast weeks) {

    /** The limits of a reading, from the lowest to the highest. */
    public enum Limit {
        /** The upper bound of normal operation. */
        ELEVATED(Reading::operational),
        /** The caution threshold. */
        CAUTION(Reading::caution),
        /** The warning threshold. */
        WARNING(Reading::warning);

        private final Function<Reading, Double> threshold;

        Limit(Function<Reading, Double> threshold) {
            this.threshold = threshold;
        }

        private Optional<Double> of(Reading reading) {
            return Optional.ofNullable(threshold.apply(reading));
        }

        private boolean isReachedBy(Reading reading) {
            return reading.value() != null && of(reading).filter(limit -> reading.value() >= limit).isPresent();
        }
    }

    private static final Map<ComputedFeature, Function<MonitorStatus, Reading>> READINGS = new EnumMap<>(Map.of(
        ComputedFeature.VRMSX, MonitorStatus::velocityX,
        ComputedFeature.VRMSY, MonitorStatus::velocityY,
        ComputedFeature.VRMSZ, MonitorStatus::velocityZ,
        ComputedFeature.TA, MonitorStatus::temperature));
    private static final Comparator<MonitorForecast> BY_TIME = Comparator
        .comparing((MonitorForecast forecast) -> forecast.weeks().to()).thenComparing(forecast -> forecast.weeks().from());

    /** The measurements that have limits. */
    public static final List<ComputedFeature> FEATURES = List.copyOf(READINGS.keySet());

    /**
     * @param monitorId monitor id
     * @param status    the monitor's current readings and their limits, some of which may be unknown
     * @param histories the values of each measurement by time, without those that must not be used
     * @param now       when the weeks of the forecast start
     * @return the forecast, or empty if there is none for any measurement
     */
    public static Optional<MonitorForecast> of(int monitorId, MonitorStatus status,
                                               Map<ComputedFeature, NavigableMap<Instant, Double>> histories, Instant now) {
        int state = READINGS.values().stream().mapToInt(reading -> limitsReached(reading.apply(status))).max().orElse(0);
        List<MonitorForecast> forecasts = new ArrayList<>();
        histories.forEach((feature, history) -> {
            Reading reading = READINGS.get(feature).apply(status);
            Stream.of(Limit.values()).skip(state).forEach(limit -> limit.of(reading)
                .flatMap(value -> LimitForecast.of(history, value, now))
                .ifPresent(weeks -> forecasts.add(new MonitorForecast(monitorId, feature, limit, weeks))));
        });
        return forecasts.stream().min(BY_TIME);
    }

    /** How many limits the reading has reached; an unknown one below the highest of them counts, too. */
    private static int limitsReached(Reading reading) {
        return Stream.of(Limit.values()).filter(limit -> limit.isReachedBy(reading)).mapToInt(limit -> limit.ordinal() + 1).max().orElse(0);
    }
}
