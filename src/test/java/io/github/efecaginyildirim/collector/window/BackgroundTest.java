package io.github.efecaginyildirim.collector.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the app's icon says while the window is closed. */
class BackgroundTest {

    static final ZonedDateTime NEXT = ZonedDateTime.parse("2027-01-02T09:00:00Z[UTC]");

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        2027-01-02T08:59Z | en | Next collection today at 09:00
        2027-01-01T09:01Z | en | Next collection tomorrow at 09:00
        2027-01-02T08:59Z | fr | Prochaine collecte aujourd'hui à 09:00
        2027-01-01T09:01Z | fr | Prochaine collecte demain à 09:00
        2027-01-02T09:20Z | en | Next collection today at 09:00
        """)
    void saysWhenTheAppCollectsNext(ZonedDateTime now, String language, String text) {
        assertEquals(text, new Background(NEXT, Optional.empty()).next(language, now.withZoneSameInstant(ZoneId.of("UTC"))));
    }

    @Test
    void theTimeIsTheOneOfThisComputer() {
        ZonedDateTime evening = ZonedDateTime.parse("2027-01-01T20:00:00-05:00[America/New_York]");

        assertEquals("Next collection tomorrow at 04:00", new Background(NEXT, Optional.empty()).next("en", evening));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        SUCCESS          | en | Last collection: complete
        PARTIAL          | en | Last collection: incomplete
        FAILED           | en | Last collection: failed
        INVALID_SETTINGS | en | Last collection: failed
        SUCCESS          | fr | Dernière collecte : complète
        PARTIAL          | fr | Dernière collecte : incomplète
        FAILED           | fr | Dernière collecte : échouée
        """)
    void saysHowTheLastCollectionWent(String status, String language, String text) {
        assertEquals(Optional.of(text), new Background(NEXT, Optional.of(status)).last(language));
    }

    @Test
    void beforeTheFirstCollectionThereIsNothingToSayAboutIt() {
        assertEquals(Optional.empty(), new Background(NEXT, Optional.empty()).last("en"));
    }
}
