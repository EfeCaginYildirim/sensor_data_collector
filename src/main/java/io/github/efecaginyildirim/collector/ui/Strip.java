package io.github.efecaginyildirim.collector.ui;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One monitor's line on the strip chart, for one measurement.
 *
 * @param monitorId  monitor id
 * @param times      times in epoch seconds
 * @param values     one value per time; {@code null} where it is missing
 * @param latest     the last value that was measured
 * @param sourceRows samples the line was made from (before averaging)
 * @param change     how much the values changed in 30 days: 0 if not noticeably, empty without enough history
 */
public record Strip(int monitorId, List<Long> times, List<Double> values, Optional<Double> latest, int sourceRows,
                    Optional<Double> change) {

    static final Duration WEEK = Duration.ofDays(7);
    private static final Duration MONTH = Duration.ofDays(30);

    /**
     * @param time  when it was measured
     * @param value the value, or {@code null} if it is missing
     */
    record Sample(Instant time, Double value) { }

    /**
     * @param monitorId monitor id
     * @param samples   samples in time order
     * @param from      start of the strip; earlier samples only count for the change
     * @param maxPoints upper bound on points; more samples are averaged in groups of neighbours
     * @return the strip
     */
    static Strip of(int monitorId, List<Sample> samples, Instant from, int maxPoints) {
        List<Sample> shown = samples.stream().filter(s -> !s.time().isBefore(from)).toList();
        int group = Math.max(1, (shown.size() + maxPoints - 1) / maxPoints);
        List<Long> times = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        for (int start = 0; start < shown.size(); start += group) {
            List<Sample> part = shown.subList(start, Math.min(shown.size(), start + group));
            times.add(Math.round(part.stream().mapToLong(s -> s.time().getEpochSecond()).average().orElseThrow()));
            List<Double> present = part.stream().map(Sample::value).filter(Objects::nonNull).toList();
            values.add(present.isEmpty() ? null : mean(present));
        }
        Optional<Double> latest = shown.reversed().stream().map(Sample::value).filter(Objects::nonNull).findFirst();
        return new Strip(monitorId, List.copyOf(times), Collections.unmodifiableList(values), latest, shown.size(), change(samples));
    }

    /** Compares the last week with the week that ended 30 days before. */
    private static Optional<Double> change(List<Sample> samples) {
        if (samples.isEmpty()) {
            return Optional.empty();
        }
        Instant end = samples.get(samples.size() - 1).time();
        List<Double> now = weekUntil(end, samples);
        List<Double> before = weekUntil(end.minus(MONTH), samples);
        if (now.isEmpty() || before.isEmpty()) {
            return Optional.empty();
        }
        double change = mean(now) - mean(before);
        double scatter = Math.sqrt(mean(before.stream().map(v -> Math.pow(v - mean(before), 2)).toList()));
        boolean noticeable = Math.abs(change) >= Math.abs(mean(before)) / 10 && Math.abs(change) > scatter;
        return Optional.of(noticeable ? change : 0.0);
    }

    private static List<Double> weekUntil(Instant end, List<Sample> samples) {
        return samples.stream().filter(s -> s.value() != null && s.time().isAfter(end.minus(WEEK)) && !s.time().isAfter(end))
            .map(Sample::value).toList();
    }

    private static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
    }
}
