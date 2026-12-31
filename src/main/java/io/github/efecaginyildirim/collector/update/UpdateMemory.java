package io.github.efecaginyildirim.collector.update;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;

/**
 * What has to be known at the next start, kept in a file.
 *
 * @param answered whether the user has decided if the app may look for new versions
 * @param looked   when it last did
 * @param failed   whether that time did not bring an answer
 * @param latest   the latest release according to the last answer
 * @param hidden   the release about which the user does not want to read any more
 */
record UpdateMemory(boolean answered, Optional<Instant> looked, boolean failed, Optional<Version> latest, Optional<Version> hidden) {

    static final UpdateMemory NOTHING = new UpdateMemory(false, Optional.empty(), false, Optional.empty(), Optional.empty());

    /** @return what the file says; {@link #NOTHING} if there is none, or a damaged one */
    static UpdateMemory load(Path file) {
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(file)) {
            p.load(in);
            return new UpdateMemory(Boolean.parseBoolean(p.getProperty("answered")),
                Optional.of(p.getProperty("looked", "")).filter(time -> !time.isEmpty()).map(Instant::parse),
                Boolean.parseBoolean(p.getProperty("failed")),
                Version.of(p.getProperty("latest", "")), Version.of(p.getProperty("hidden", "")));
        } catch (IOException | IllegalArgumentException | DateTimeException e) {
            return NOTHING;
        }
    }

    /** Replaces the file in one step. If a crash cut it off, the app would ask the user again. */
    void save(Path file) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, """
            answered=%b
            looked=%s
            failed=%b
            latest=%s
            hidden=%s
            """.formatted(answered, text(looked), failed, text(latest), text(hidden)));
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
    }

    private static String text(Optional<?> value) {
        return value.map(Object::toString).orElse("");
    }

    UpdateMemory withAnswer() {
        return new UpdateMemory(true, looked, failed, latest, hidden);
    }

    /** A look counts as failed until its answer is there. There is none unless the user has agreed, maybe in the settings. */
    UpdateMemory withLook(Instant now) {
        return new UpdateMemory(true, Optional.of(now), true, latest, hidden);
    }

    UpdateMemory withLatest(Version version) {
        return new UpdateMemory(answered, looked, false, Optional.of(version), hidden);
    }

    UpdateMemory withLatestHidden() {
        return new UpdateMemory(answered, looked, failed, latest, latest);
    }
}
