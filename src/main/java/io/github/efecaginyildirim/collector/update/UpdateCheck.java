package io.github.efecaginyildirim.collector.update;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

/**
 * Looks for a newer version of the app, at most once a day and only if the user wants that. It only tells what it has
 * found: it neither downloads nor installs anything. If there is no answer, it says so in {@link #status()} and in the
 * log, and tries again a day later.
 */
public final class UpdateCheck implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(UpdateCheck.class.getName());
    private static final Duration INTERVAL = Duration.ofDays(1);
    private static final Duration PAUSE = Duration.ofMinutes(10); // short, because it gets longer while the computer sleeps

    /**
     * What there is to say about new versions.
     *
     * @param undecided whether the user has not said yet if the app may look for them
     * @param newer     the latest release, if it is newer than this app
     * @param hidden    whether the user does not want to read about that release any more
     * @param lookedAt  when the app last looked; empty as long as it waits for the answer
     * @param failed    whether that did not bring an answer
     */
    public record Status(boolean undecided, Optional<Version> newer, boolean hidden, Optional<Instant> lookedAt, boolean failed) { }

    private final Path file;
    private final Edition edition;
    private final Clock clock;
    private final BooleanSupplier wanted;
    private final ScheduledExecutorService executor =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("update-check").factory());
    private UpdateMemory memory;
    private boolean looking;

    /**
     * @param file    where it keeps what it has to know at the next start
     * @param edition the app that is running
     * @param clock   source of "now"
     * @param wanted  the setting: whether the user wants the app to look
     */
    public UpdateCheck(Path file, Edition edition, Clock clock, BooleanSupplier wanted) {
        this.file = file;
        this.edition = edition;
        this.clock = clock;
        this.wanted = wanted;
        this.memory = UpdateMemory.load(file);
    }

    /** Looks now if it is time for that, and from now on once a day. Call once. */
    public void start() {
        executor.scheduleWithFixedDelay(this::lookIfDue, 0, PAUSE.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Looks without waiting for the next time, because the user may just have agreed; still not twice a day. */
    public void lookSoon() {
        executor.execute(this::lookIfDue);
    }

    /** The user has answered the question, and the setting is saved. After a yes, this looks at once. */
    public void answered() {
        remember(UpdateMemory::withAnswer);
        lookSoon();
    }

    /** The user does not want to read about the latest release any more. */
    public void hide() {
        remember(UpdateMemory::withLatestHidden);
    }

    /** @return what there is to say now */
    public synchronized Status status() {
        boolean on = wanted.getAsBoolean();
        Optional<Version> newer = memory.latest().filter(latest -> on && latest.compareTo(edition.version()) > 0);
        return new Status(!on && !memory.answered(), newer, newer.isPresent() && newer.equals(memory.hidden()),
            memory.looked().filter(time -> on && !looking), on && memory.failed());
    }

    /** Ends the looks. One that still waits for its answer is given up. */
    @Override
    public void close() {
        executor.shutdownNow();
    }

    /** Looks if the user wants that and the last time was a day ago. */
    void lookIfDue() {
        try {
            if (begin()) {
                look();
            }
        } catch (RuntimeException e) { // which would end the schedule
            LOG.log(System.Logger.Level.WARNING, "the look for a new version failed unexpectedly", e);
        }
    }

    private void look() {
        try {
            Version latest = edition.releases().latest();
            remember(memory -> memory.withLatest(latest));
        } catch (IOException e) {
            LOG.log(System.Logger.Level.INFO, "GitHub did not say which version is the latest: {0}", e.getMessage());
        } catch (InterruptedException e) { // the app is closing
            Thread.currentThread().interrupt();
        } finally {
            end();
        }
    }

    /** @return whether to look now. This counts as a look even if the app ends before the answer is there. */
    private synchronized boolean begin() {
        Instant now = clock.instant();
        // a day in either direction: a clock that was years ahead does not stop the looks, and one that is put right starts none
        boolean due = memory.looked().map(last -> Duration.between(last, now).abs().compareTo(INTERVAL) >= 0).orElse(true);
        UpdateMemory before = memory;
        looking = due && wanted.getAsBoolean() && remember(memory -> memory.withLook(now));
        if (!looking) {
            memory = before; // nobody is asked, so nobody can fail to answer
        }
        return looking;
    }

    private synchronized void end() {
        looking = false;
    }

    /** @return whether that is in the file, too */
    private synchronized boolean remember(UnaryOperator<UpdateMemory> change) {
        memory = change.apply(memory);
        try {
            memory.save(file);
            return true;
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot write " + file, e);
            return false;
        }
    }
}
