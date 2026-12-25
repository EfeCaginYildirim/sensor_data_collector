package io.github.efecaginyildirim.collector.ui;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.DoubleStream;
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

    private static final long DAY = Duration.ofDays(1).toSeconds();
    private static final long WEEK = 7 * DAY;
    private static final long MONTH = 30 * DAY;
    /** How long before the start of the strips the change may need samples. */
    static final Duration LEAD = Duration.ofSeconds(MONTH + WEEK);
    /** Times to average over, in seconds. Each is a multiple of the one before, so that they suit the usual sampling intervals. */
    private static final long[] SPANS = {1, 60, 120, 600, 1800, 3600, 2 * 3600, 6 * 3600, 12 * 3600, DAY};

    /** The samples of one monitor. They are kept as plain numbers, because a long history has very many of them. */
    static final class Samples {
        private long[] times = new long[256]; // in epoch seconds
        private double[] values = new double[256]; // NaN where one is missing
        private int size;

        /**
         * @param time  when it was measured, later than the sample before
         * @param value the value, or {@code null} if it is missing
         */
        void add(Instant time, Double value) {
            if (size == times.length) {
                times = Arrays.copyOf(times, 2 * size);
                values = Arrays.copyOf(values, 2 * size);
            }
            times[size] = time.getEpochSecond();
            values[size++] = value == null ? Double.NaN : value;
        }

        /** @return the index of the first sample at this time or later */
        private int indexAt(long time) {
            int i = Arrays.binarySearch(times, 0, size, time);
            return i < 0 ? -i - 1 : i;
        }

        private DoubleStream measured(int from, int to) {
            return Arrays.stream(values, from, to).filter(v -> !Double.isNaN(v));
        }
    }

    /**
     * @param monitorIds the monitors, one strip each
     * @param samples    their samples, by monitor id
     * @param from       start of the strips; earlier samples only count for the change
     * @param maxPoints  about how many points a line may have at most
     * @return the strips, all averaged over the same time, so that none looks smoother than the others
     */
    static List<Strip> of(List<Integer> monitorIds, Map<Integer, Samples> samples, Instant from, int maxPoints) {
        long start = from.getEpochSecond();
        LongSummaryStatistics ends = samples.values().stream().filter(s -> s.indexAt(start) < s.size)
            .flatMapToLong(s -> LongStream.of(s.times[s.indexAt(start)], s.times[s.size - 1])).summaryStatistics();
        long least = ends.getCount() == 0 ? 1 : (ends.getMax() - ends.getMin()) / maxPoints;
        long span = LongStream.concat(LongStream.of(SPANS), LongStream.iterate(2 * DAY, s -> 2 * s))
            .filter(s -> s >= least).findFirst().orElseThrow();
        return monitorIds.stream().map(id -> of(id, samples.getOrDefault(id, new Samples()), start, span)).toList();
    }

    private static Strip of(int monitorId, Samples samples, long start, long span) {
        List<Long> times = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        int first = samples.indexAt(start);
        for (int i = first, next; i < samples.size; i = next) {
            next = samples.indexAt((Math.floorDiv(samples.times[i], span) + 1) * span);
            times.add(Math.round(Arrays.stream(samples.times, i, next).average().orElseThrow()));
            OptionalDouble mean = samples.measured(i, next).average();
            values.add(mean.isPresent() ? mean.getAsDouble() : null);
        }
        Optional<Double> latest = samples.measured(first, samples.size).boxed().reduce((earlier, later) -> later);
        Optional<Double> change = first == samples.size ? Optional.empty() : change(samples);
        return new Strip(monitorId, List.copyOf(times), Collections.unmodifiableList(values), latest, samples.size - first, change);
    }

    /** Compares the last week with the week that ended 30 days before. */
    private static Optional<Double> change(Samples samples) {
        long end = samples.times[samples.size - 1];
        double[] now = weekUntil(end, samples);
        double[] before = weekUntil(end - MONTH, samples);
        if (now.length == 0 || before.length == 0) {
            return Optional.empty();
        }
        double usual = mean(before);
        double change = mean(now) - usual;
        double scatter = Math.sqrt(mean(Arrays.stream(before).map(v -> Math.pow(v - usual, 2)).toArray()));
        boolean noticeable = Math.abs(change) >= Math.abs(usual) / 10 && Math.abs(change) > scatter;
        return Optional.of(noticeable ? change : 0.0);
    }

    private static double[] weekUntil(long end, Samples samples) {
        return samples.measured(samples.indexAt(end - WEEK + 1), samples.indexAt(end + 1)).toArray();
    }

    private static double mean(double[] values) {
        return Arrays.stream(values).average().orElseThrow();
    }
}
