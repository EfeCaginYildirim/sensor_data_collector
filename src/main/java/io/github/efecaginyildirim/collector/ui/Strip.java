package io.github.efecaginyildirim.collector.ui;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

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

    private static final Duration WEEK = Duration.ofDays(7);
    private static final Duration MONTH = Duration.ofDays(30);
    /** How long before the start of the strips the change may need samples. */
    static final Duration LEAD = MONTH.plus(WEEK);
    private static final long DAY = Duration.ofDays(1).toSeconds();
    /** Times to average over, in seconds. Each is a multiple of the one before, so that they suit the usual sampling intervals. */
    private static final long[] SPANS = {1, 60, 120, 600, 1800, 3600, 2 * 3600, 6 * 3600, 12 * 3600, DAY};

    /**
     * @param time  when it was measured
     * @param value the value, or {@code null} if it is missing
     */
    record Sample(Instant time, Double value) { }

    /**
     * @param monitorIds the monitors, one strip each
     * @param samples    their samples in time order, by monitor id
     * @param from       start of the strips; earlier samples only count for the change
     * @param maxPoints  about how many points a line may have at most
     * @return the strips, all averaged over the same time, so that none looks smoother than the others
     */
    static List<Strip> of(List<Integer> monitorIds, Map<Integer, List<Sample>> samples, Instant from, int maxPoints) {
        LongSummaryStatistics times = samples.values().stream().flatMap(List::stream).filter(s -> !s.time().isBefore(from))
            .mapToLong(s -> s.time().getEpochSecond()).summaryStatistics();
        long least = times.getCount() == 0 ? 1 : (times.getMax() - times.getMin()) / maxPoints;
        long span = LongStream.concat(LongStream.of(SPANS), LongStream.iterate(2 * DAY, s -> 2 * s))
            .filter(s -> s >= least).findFirst().orElseThrow();
        return monitorIds.stream().map(id -> of(id, samples.getOrDefault(id, List.of()), from, span)).toList();
    }

    private static Strip of(int monitorId, List<Sample> samples, Instant from, long span) {
        List<Sample> shown = samples.stream().filter(s -> !s.time().isBefore(from)).toList();
        List<Long> times = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        shown.stream().collect(Collectors.groupingBy(s -> Math.floorDiv(s.time().getEpochSecond(), span), TreeMap::new, Collectors.toList()))
            .values().forEach(group -> {
                times.add(Math.round(group.stream().mapToLong(s -> s.time().getEpochSecond()).average().orElseThrow()));
                List<Double> present = group.stream().map(Sample::value).filter(Objects::nonNull).toList();
                values.add(present.isEmpty() ? null : mean(present));
            });
        Optional<Double> latest = shown.reversed().stream().map(Sample::value).filter(Objects::nonNull).findFirst();
        Optional<Double> change = shown.isEmpty() ? Optional.empty() : change(samples);
        return new Strip(monitorId, List.copyOf(times), Collections.unmodifiableList(values), latest, shown.size(), change);
    }

    /** Compares the last week with the week that ended 30 days before. */
    private static Optional<Double> change(List<Sample> samples) {
        Instant end = samples.get(samples.size() - 1).time();
        List<Double> now = weekUntil(end, samples);
        List<Double> before = weekUntil(end.minus(MONTH), samples);
        if (now.isEmpty() || before.isEmpty()) {
            return Optional.empty();
        }
        double usual = mean(before);
        double change = mean(now) - usual;
        double scatter = Math.sqrt(mean(before.stream().map(v -> Math.pow(v - usual, 2)).toList()));
        boolean noticeable = Math.abs(change) >= Math.abs(usual) / 10 && Math.abs(change) > scatter;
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
