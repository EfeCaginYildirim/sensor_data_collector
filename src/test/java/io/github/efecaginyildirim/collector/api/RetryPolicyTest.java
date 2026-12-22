package io.github.efecaginyildirim.collector.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class RetryPolicyTest {

    @Test
    void jitterIsSharedSafelyByConcurrentRequests() throws Exception {
        RetryPolicy policy = RetryPolicy.defaults(3);
        Duration ceiling = policy.backoffCeiling(3);
        List<Future<long[]>> results = new ArrayList<>();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < 32; t++) {
                results.add(threads.submit(() -> {
                    long min = Long.MAX_VALUE;
                    long max = Long.MIN_VALUE;
                    for (int i = 0; i < 2_000; i++) {
                        long ms = policy.backoff(3, RetryPolicy.jitter()).toMillis();
                        min = Math.min(min, ms);
                        max = Math.max(max, ms);
                    }
                    return new long[] {min, max};
                }));
            }
        }
        for (Future<long[]> r : results) {
            long[] range = r.get();
            assertTrue(range[0] >= 0 && range[1] <= ceiling.toMillis(), "within [0, ceiling]");
            assertTrue(range[1] - range[0] > ceiling.toMillis() / 2, "spread over the range, not stuck");
        }
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"7, PT7S", "' 7 ', PT7S", "0, PT0S", "86400, PT1M", // never longer than a minute
        "-, -", "-1, -", "soon, -", "'Wed, 21 Oct 2026 07:28:00 GMT', -"})
    void onlyANumberOfSecondsReplacesTheUsualDelay(String retryAfter, Duration delay) {
        assertEquals(Optional.ofNullable(delay), RetryPolicy.defaults(3).retryAfter(retryAfter));
    }

    @ParameterizedTest
    @CsvSource({"408, true", "429, true", "500, true", "503, true", "400, false", "401, false", "404, false"})
    void onlyProblemsThatMayPassAreRetried(int status, boolean retried) {
        assertEquals(retried, RetryPolicy.isRetryableStatus(status));
    }

    @Test
    void jitterNeedsOnlyJavaBase() {
        assertSame(Object.class.getModule(), java.util.concurrent.ThreadLocalRandom.class.getModule());
        assertDoesNotThrow(() -> RetryPolicy.jitter().nextDouble());
    }
}
