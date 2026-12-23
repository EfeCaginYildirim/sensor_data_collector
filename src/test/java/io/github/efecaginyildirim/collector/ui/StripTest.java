package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.ui.Strip.Sample;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.IntToDoubleFunction;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StripTest {

    static final Instant T0 = Instant.parse("2025-01-01T00:00:00Z");

    /** Two samples a day, 12 hours apart. */
    static List<Sample> samples(int days, IntToDoubleFunction value) {
        return IntStream.range(0, 2 * days).mapToObj(i -> new Sample(T0.plus(Duration.ofHours(12L * i)), value.applyAsDouble(i))).toList();
    }

    @Test
    void fewSamplesAreShownAsTheyAre() {
        Strip s = Strip.of(7, List.of(new Sample(T0, 1.5), new Sample(T0.plusSeconds(60), null)), Instant.EPOCH, 10);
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
        Strip s = Strip.of(1, thousand, Instant.EPOCH, 100);

        assertEquals(100, s.times().size());
        assertEquals(T0.getEpochSecond() + 270, s.times().get(0), "mean time of the group");
        assertNull(s.values().get(0), "nothing was measured");
        assertEquals(15.0, s.values().get(1), 1e-9, "mean of 11, 13, 15, 17, 19: missing values do not count as zero");
        assertEquals(Optional.of(999.0), s.latest(), "not a mean");
        assertEquals(1000, s.sourceRows());
    }

    @Test
    void theChangeComparesTheLastWeekWithTheWeekOneMonthBefore() {
        List<Sample> rising = samples(60, i -> 1 + i * 0.05); // by 0.1 per day
        assertEquals(3.0, Strip.of(1, rising, Instant.EPOCH, 10).change().orElseThrow(), 1e-9);

        Instant lastMonth = T0.plus(Duration.ofDays(30));
        Strip s = Strip.of(1, rising, lastMonth, 1000);
        assertEquals(lastMonth.getEpochSecond(), s.times().get(0));
        assertEquals(60, s.sourceRows());
        assertEquals(3.0, s.change().orElseThrow(), 1e-9, "samples from before the strip count, too");
    }

    @Test
    void whatIsNotNoticeableIsNoChange() {
        assertEquals(Optional.of(0.0), Strip.of(1, samples(60, i -> i < 60 ? 2.0 : 2.19), Instant.EPOCH, 10).change(), "less than a tenth");
        assertEquals(Optional.of(0.0), Strip.of(1, samples(60, i -> i % 2 + (i < 60 ? 0 : 0.3)), Instant.EPOCH, 10).change(),
            "less than the values scatter anyway");
    }

    @Test
    void withoutAMonthOfHistoryNoChangeIsKnown() {
        assertEquals(Optional.empty(), Strip.of(1, samples(29, i -> i), Instant.EPOCH, 10).change());
        assertEquals(Optional.empty(), Strip.of(1, List.of(), Instant.EPOCH, 10).change());
        assertEquals(Optional.empty(), Strip.of(1, List.of(), Instant.EPOCH, 10).latest());
    }
}
