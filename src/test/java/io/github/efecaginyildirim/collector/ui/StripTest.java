package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.ui.Strip.Samples;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntToDoubleFunction;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StripTest {

    static final Instant T0 = Instant.parse("2025-01-01T00:00:00Z");

    private record Sample(Instant time, Double value) { }

    /** Two samples a day, 12 hours apart. */
    static List<Sample> samples(int days, IntToDoubleFunction value) {
        return IntStream.range(0, 2 * days).mapToObj(i -> new Sample(T0.plus(Duration.ofHours(12L * i)), value.applyAsDouble(i))).toList();
    }

    private static Samples collected(List<Sample> samples) {
        Samples s = new Samples();
        samples.forEach(sample -> s.add(sample.time(), sample.value()));
        return s;
    }

    private static Strip strip(List<Sample> samples, Instant from, int maxPoints) {
        return Strip.of(List.of(7), Map.of(7, collected(samples)), from, maxPoints).get(0);
    }

    @Test
    void fewSamplesAreShownAsTheyAre() {
        Strip s = strip(List.of(new Sample(T0, 1.5), new Sample(T0.plusSeconds(60), null)), Instant.EPOCH, 10);
        assertEquals(7, s.monitorId());
        assertEquals(List.of(T0.getEpochSecond(), T0.getEpochSecond() + 60), s.times());
        assertEquals(Arrays.asList(1.5, null), s.values(), "a missing value stays missing");
        assertEquals(Optional.of(1.5), s.latest(), "the last one that is there");
        assertEquals(2, s.sourceRows());
    }

    @Test
    void manySamplesAreAveragedIntoAtMostMaxPoints() {
        List<Sample> thousand = IntStream.range(0, 1000)
            .mapToObj(i -> new Sample(T0.plusSeconds(60L * i), i < 10 || i % 2 == 0 ? null : (double) i)).toList();
        Strip s = strip(thousand, Instant.EPOCH, 100);

        assertEquals(100, s.times().size());
        assertEquals(T0.getEpochSecond() + 270, s.times().get(0), "mean time of the group");
        assertNull(s.values().get(0), "nothing was measured");
        assertEquals(15.0, s.values().get(1), 1e-9, "mean of 11, 13, 15, 17, 19: missing values do not count as zero");
        assertEquals(Optional.of(999.0), s.latest(), "not a mean");
        assertEquals(1000, s.sourceRows());
    }

    @Test
    void allStripsAreAveragedOverTheSameTimeSoThatNoneLooksSmootherThanTheOthers() {
        List<Sample> all = samples(100, i -> i % 2);
        List<Strip> strips = Strip.of(List.of(1, 2), Map.of(1, collected(all), 2, collected(all.subList(0, 100))), Instant.EPOCH, 150);

        assertEquals(Collections.nCopies(100, 0.5), strips.get(0).values(), "200 samples are too many");
        assertEquals(Collections.nCopies(50, 0.5), strips.get(1).values(), "100 are not, but the strips are on the same paper");
    }

    @Test
    void anAverageDoesNotReachAcrossTimesWithoutSamples() {
        List<Sample> samples = new ArrayList<>(samples(20, i -> i));
        samples.subList(5, 31).clear();
        List<Long> hours = strip(samples, Instant.EPOCH, 20).times().stream().map(t -> (t - T0.getEpochSecond()) / 3600).toList();
        assertEquals(List.of(6L, 30L, 48L, 372L, 390L, 414L, 438L, 462L), hours);
    }

    @Test
    void theChangeComparesTheLastWeekWithTheWeekOneMonthBefore() {
        List<Sample> rising = samples(60, i -> 1 + i * 0.05); // by 0.1 per day
        assertEquals(3.0, strip(rising, Instant.EPOCH, 10).change().orElseThrow(), 1e-9);

        Instant lastMonth = T0.plus(Duration.ofDays(30));
        Strip s = strip(rising, lastMonth, 1000);
        assertEquals(lastMonth.getEpochSecond(), s.times().get(0));
        assertEquals(60, s.sourceRows());
        assertEquals(3.0, s.change().orElseThrow(), 1e-9, "samples from before the strip count, too");
    }

    @Test
    void whatIsNotNoticeableIsNoChange() {
        assertEquals(Optional.of(0.0), strip(samples(60, i -> i < 60 ? 2.0 : 2.19), Instant.EPOCH, 10).change(), "less than a tenth");
        assertEquals(Optional.of(0.0), strip(samples(60, i -> i % 2 + (i < 60 ? 0 : 0.3)), Instant.EPOCH, 10).change(),
            "less than the values scatter anyway");
    }

    @Test
    void withoutAMonthOfHistoryNoChangeIsKnown() {
        assertEquals(Optional.empty(), strip(samples(29, i -> i), Instant.EPOCH, 10).change());
        assertEquals(Optional.empty(), strip(List.of(), Instant.EPOCH, 10).change());
        assertEquals(Optional.empty(), strip(List.of(), Instant.EPOCH, 10).latest());
        assertEquals(Optional.empty(), strip(samples(60, i -> i), T0.plus(Duration.ofDays(60)), 10).change(), "the strip is empty");
    }
}
