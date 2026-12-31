package io.github.efecaginyildirim.collector.update;

import io.github.efecaginyildirim.collector.collect.MutableClock;
import io.github.efecaginyildirim.collector.update.UpdateCheck.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** When the app looks for a new version, and what it then knows. */
@Timeout(30)
class UpdateCheckTest {

    private static final Instant NOW = Instant.parse("2026-12-31T10:00:00Z");
    private static final Duration DAY = Duration.ofDays(1);

    @TempDir
    Path dir;
    private final MutableClock clock = new MutableClock(NOW);
    private final AtomicInteger asked = new AtomicInteger();
    private boolean wanted = true;
    private Releases github = () -> version("2.4.0");
    private UpdateCheck updates;

    @AfterEach
    void close() {
        if (updates != null) {
            updates.close();
        }
    }

    // ─── Only if the user has agreed ─────────────────────────────────────────────

    @Test
    void nobodyIsAskedBeforeTheUserHasAgreed() {
        wanted = false;
        open("2.3.0").lookIfDue();

        assertEquals(0, asked.get());
        assertEquals(new Status(true, Optional.empty(), false, Optional.empty(), false), updates.status());
        assertFalse(Files.exists(file()), "there is nothing to remember yet");
    }

    @Test
    void theQuestionComesOnlyOnce() {
        wanted = false;
        open("2.3.0").answered();
        assertFalse(updates.status().undecided());

        assertFalse(open("2.3.0").status().undecided(), "not after the next start either");
    }

    @Test
    void whoeverAgreesInTheSettingsNeedsNoQuestion() {
        assertFalse(open("2.3.0").status().undecided());
    }

    @Test
    void whoeverChangesTheirMindHearsNothingMore() {
        open("2.3.0").lookIfDue();
        assertEquals(Optional.of(version("2.4.0")), updates.status().newer());

        wanted = false;
        clock.advance(DAY);
        updates.lookIfDue();

        assertEquals(Optional.empty(), updates.status().newer());
        assertEquals(Optional.empty(), updates.status().lookedAt());
        assertEquals(1, asked.get());
    }

    // ─── At most once a day ──────────────────────────────────────────────────────

    @Test
    void onceADayIsEnough() {
        open("2.3.0").lookIfDue();
        clock.advance(DAY.minusSeconds(1));
        updates.lookIfDue();
        assertEquals(1, asked.get());
        assertEquals(Optional.of(NOW), updates.status().lookedAt());

        clock.advance(Duration.ofSeconds(1));
        updates.lookIfDue();
        assertEquals(2, asked.get());
        assertEquals(Optional.of(NOW.plus(DAY)), updates.status().lookedAt());
    }

    @Test
    void startingTheAppAgainMakesNoDifference() {
        open("2.3.0").lookIfDue();
        clock.advance(Duration.ofHours(5));

        open("2.3.0").lookIfDue();

        assertEquals(1, asked.get());
        assertEquals(new Status(false, Optional.of(version("2.4.0")), false, Optional.of(NOW), false), updates.status());
    }

    @Test
    void aFailureCountsToo() {
        github = () -> {
            throw new IOException("no network");
        };
        open("2.3.0").lookIfDue();
        updates.lookIfDue();
        open("2.3.0").lookIfDue();

        assertEquals(1, asked.get());
        assertEquals(new Status(false, Optional.empty(), false, Optional.of(NOW), true), updates.status());
    }

    @Test
    void aLookCountsBeforeTheAnswerIsThere() {
        github = () -> {
            open("2.3.0").lookIfDue(); // as if the app had been ended and started again meanwhile
            return version("2.4.0");
        };
        open("2.3.0").lookIfDue();

        assertEquals(1, asked.get());
    }

    @Test
    void aLookThatCannotBeRememberedDoesNotHappen() throws Exception {
        Files.createDirectory(file());

        open("2.3.0").lookIfDue();

        assertEquals(0, asked.get(), "otherwise there would be one with each start");
        assertEquals(new Status(false, Optional.empty(), false, Optional.empty(), false), updates.status(),
            "GitHub has not failed, because nobody has asked");

        Files.delete(file());
        updates.lookIfDue();
        assertEquals(1, asked.get());
    }

    @Test
    void aCrashWhileTheFileIsWrittenLeavesTheOldOne() throws Exception {
        open("2.3.0").lookIfDue();
        String text = Files.readString(file());
        Path old = Files.createLink(dir.resolve("old"), file()); // another name for the same content

        updates.hide();

        assertEquals(text, Files.readString(old), "it is replaced, not overwritten");
        assertNotEquals(text, Files.readString(file()));
    }

    @Test
    void aClockThatIsPutRightIsNoReasonToLookAgain() {
        open("2.3.0").lookIfDue();

        clock.set(NOW.minus(Duration.ofHours(1)));
        updates.lookIfDue();

        assertEquals(1, asked.get());
    }

    @Test
    void aClockThatWasWrongDoesNotStopTheLooksForLong() {
        clock.set(NOW.plus(Duration.ofDays(3650)));
        open("2.3.0").lookIfDue();

        clock.set(NOW);
        updates.lookIfDue();

        assertEquals(2, asked.get());
    }

    // ─── What the answer means ───────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"2.4.0", "2.4.1-SNAPSHOT", "3.0.0"})
    void theSameOrAnOlderReleaseIsNoNews(String own) {
        open(own).lookIfDue();

        assertEquals(new Status(false, Optional.empty(), false, Optional.of(NOW), false), updates.status());
    }

    @Test
    void afterTheUpdateTheNoticeIsGone() {
        open("2.3.0").lookIfDue();

        assertEquals(Optional.empty(), open("2.4.0").status().newer());
    }

    @Test
    void aReleaseThatWasTakenBackIsNoNewsAnyMore() {
        open("2.3.0").lookIfDue();
        github = () -> version("2.2.0");
        clock.advance(DAY);

        updates.lookIfDue();

        assertEquals(Optional.empty(), updates.status().newer());
    }

    @Test
    void aFailureDoesNotForgetWhatIsKnownAlready() {
        open("2.3.0").lookIfDue();
        github = () -> {
            throw new IllegalStateException("something unexpected");
        };
        clock.advance(DAY);

        updates.lookIfDue();

        assertEquals(new Status(false, Optional.of(version("2.4.0")), false, Optional.of(NOW.plus(DAY)), true), updates.status());
    }

    @Test
    void aHiddenNoticeStaysHiddenUntilTheNextRelease() {
        open("2.3.0").lookIfDue();
        updates.hide();
        assertTrue(updates.status().hidden());
        assertTrue(open("2.3.0").status().hidden(), "after the next start, too");

        github = () -> version("2.5.0");
        clock.advance(DAY);
        updates.lookIfDue();

        assertEquals(new Status(false, Optional.of(version("2.5.0")), false, Optional.of(NOW.plus(DAY)), false), updates.status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"looked=yesterday", "looked=\\u12", "latest=<b>", "\u0000", ""})
    void aDamagedFileIsLikeNone(String content) throws Exception {
        Files.writeString(file(), content);
        wanted = false;

        assertEquals(new Status(true, Optional.empty(), false, Optional.empty(), false), open("2.3.0").status());
    }

    // ─── In the background ───────────────────────────────────────────────────────

    @Test
    void looksByItselfOnceItIsStarted() throws Exception {
        CountDownLatch looked = new CountDownLatch(1);
        github = () -> {
            looked.countDown();
            return version("2.4.0");
        };

        open("2.3.0").start();

        looked.await();
    }

    @Test
    void looksAtOnceWhenTheUserAgrees() throws Exception {
        CountDownLatch looked = new CountDownLatch(1);
        github = () -> {
            looked.countDown();
            return version("2.4.0");
        };
        open("2.3.0");

        updates.answered();

        looked.await();
    }

    @Test
    void anUnreadableSettingDoesNotEndTheLooks() {
        updates = new UpdateCheck(file(), new Edition(version("2.3.0"), github), clock, () -> {
            throw new IllegalStateException("cannot read the settings");
        });

        assertDoesNotThrow(updates::lookIfDue);
    }

    @Test
    void whileItLooksThePageStillGetsItsAnswersAndClosingDoesNotWait() throws Exception {
        CountDownLatch looking = new CountDownLatch(1);
        CountDownLatch givenUp = new CountDownLatch(1);
        github = () -> {
            looking.countDown();
            try {
                new CountDownLatch(1).await(); // an answer that never comes
                return version("2.4.0");
            } catch (InterruptedException e) {
                givenUp.countDown();
                throw e;
            }
        };
        open("2.3.0").start();
        looking.await();

        assertEquals(Optional.empty(), updates.status().lookedAt(), "nothing to say yet");
        updates.close();

        givenUp.await();
    }

    private UpdateCheck open(String ownVersion) {
        close();
        updates = new UpdateCheck(file(), new Edition(version(ownVersion), () -> {
            asked.incrementAndGet();
            return github.latest();
        }), clock, () -> wanted);
        return updates;
    }

    private Path file() {
        return dir.resolve("update.properties");
    }

    private static Version version(String text) {
        return Version.of(text).orElseThrow();
    }
}
