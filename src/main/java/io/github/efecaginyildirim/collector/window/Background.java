package io.github.efecaginyildirim.collector.window;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * What the app's icon can say while the window is closed and the daily collection goes on.
 *
 * @param nextRun    when the app collects by itself the next time
 * @param lastStatus how the last collection went; empty if there was none
 */
public record Background(ZonedDateTime nextRun, Optional<String> lastStatus) {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    /** @return when the app collects next, in the time zone of {@code now}; that is never later than tomorrow */
    String next(String language, ZonedDateTime now) {
        ZonedDateTime here = nextRun.withZoneSameInstant(now.getZone());
        boolean today = !here.toLocalDate().isAfter(now.toLocalDate());
        return (today ? WindowText.NEXT_TODAY : WindowText.NEXT_TOMORROW).in(language, CLOCK.format(here));
    }

    /** @return how the last collection went, if there was one */
    Optional<String> last(String language) {
        return lastStatus.map(status -> switch (status) {
            case "SUCCESS" -> WindowText.LAST_COMPLETE;
            case "PARTIAL" -> WindowText.LAST_INCOMPLETE;
            default -> WindowText.LAST_FAILED;
        }).map(text -> text.in(language));
    }
}
