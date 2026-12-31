package io.github.efecaginyildirim.collector.forecast;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * When a rising measurement reaches a limit, as a range of weeks from now.
 *
 * <p>This compares the typical values of the last four weeks. The typical value of a week is the median
 * of its daily medians: whole weeks cancel out the daily and weekly cycles of a machine, and medians
 * ignore outliers. There is only a forecast if every week was higher than the one before, which noise
 * alone manages in 1 of 24 cases. The range covers two ways to go on:
 * <ul>
 *   <li>at the latest, the typical value keeps rising by the same amount, that of the slowest of these weeks;</li>
 *   <li>at the earliest, the highest day of the last week keeps rising by the same percentage, that of the
 *       fastest of them, because wear tends to accelerate.</li>
 * </ul>
 *
 * @param from weeks until then at the earliest; 0 if it may be any day
 * @param to   weeks until then at the latest, always more than {@code from}
 */
public record LimitForecast(int from, int to) {

    private static final int WEEKS = 4;
    private static final Duration DAY = Duration.ofDays(1);
    private static final Duration WEEK = Duration.ofDays(7);
    /** A week with values on fewer days says too little. */
    private static final int LEAST_DAYS = 4;
    /** Anything later would be a guess: the longer the range, the more often it is wrong. */
    private static final int MOST_WEEKS = 8;

    /** How far back from now a forecast may need samples: the newest one can be a week old. */
    public static final Duration LEAD = WEEK.multipliedBy(WEEKS + 1);

    /**
     * @param history the measured values by time, without those that must not be used
     * @param limit   the limit
     * @param now     when the weeks of the range start
     * @return the forecast; empty if the values are too few or too old, if they did not rise every week, or
     *     if the limit has been reached already or is too far away
     */
    public static Optional<LimitForecast> of(NavigableMap<Instant, Double> history, double limit, Instant now) {
        if (history.isEmpty() || history.lastKey().isBefore(now.minus(WEEK))) {
            return Optional.empty();
        }
        Instant newest = history.lastKey();
        List<double[]> weeks = IntStream.rangeClosed(1, WEEKS) // the last week comes last
            .mapToObj(i -> dailyMedians(history, newest.minus(WEEK.multipliedBy(WEEKS - i)))).toList();
        if (weeks.stream().anyMatch(days -> days.length < LEAST_DAYS)) {
            return Optional.empty();
        }
        double[] typical = weeks.stream().mapToDouble(LimitForecast::median).toArray();
        double last = typical[WEEKS - 1];
        double slowest = IntStream.range(1, WEEKS).mapToDouble(i -> typical[i] - typical[i - 1]).min().orElseThrow();
        if (slowest <= 0 || last >= limit || typical[0] <= 0) { // from 0 or less, nothing rises by a percentage
            return Optional.empty();
        }
        double fastest = IntStream.range(1, WEEKS).mapToDouble(i -> typical[i] / typical[i - 1]).max().orElseThrow();
        double highestDay = Arrays.stream(weeks.getLast()).max().orElseThrow();

        double age = Math.max(0, (double) Duration.between(newest, now).toSeconds() / WEEK.toSeconds());
        double latest = (limit - last) / slowest - 0.5 - age; // half a week, because the median is from the middle of it
        double earliest = Math.log(limit / highestDay) / Math.log(fastest) - age;
        int to = Math.max(1, (int) Math.ceil(latest));
        int from = Math.max(0, Math.min(to - 1, (int) Math.floor(earliest)));
        return to <= MOST_WEEKS ? Optional.of(new LimitForecast(from, to)) : Optional.empty();
    }

    /** The medians of the days in the week that ends at this time, without the days that have no values. */
    private static double[] dailyMedians(NavigableMap<Instant, Double> history, Instant end) {
        return IntStream.range(0, 7).mapToObj(i -> end.minus(DAY.multipliedBy(i)))
            .map(endOfDay -> history.subMap(endOfDay.minus(DAY), false, endOfDay, true).values())
            .filter(values -> !values.isEmpty())
            .mapToDouble(values -> median(values.stream().mapToDouble(Double::doubleValue).toArray())).toArray();
    }

    private static double median(double[] values) {
        double[] sorted = Arrays.stream(values).sorted().toArray();
        return (sorted[(sorted.length - 1) / 2] + sorted[sorted.length / 2]) / 2;
    }
}
