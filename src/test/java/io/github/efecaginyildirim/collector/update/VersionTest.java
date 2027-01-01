package io.github.efecaginyildirim.collector.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Which of two versions is newer, and what is not a version at all. */
class VersionTest {

    @Test
    void theNumbersDecideAndABuildInDevelopmentIsOlderThanItsRelease() {
        List<String> inOrder = List.of("1.9.9", "2.2.0", "2.3.0-SNAPSHOT", "2.3.0", "2.3.1-SNAPSHOT", "2.3.1", "2.10.0", "10.0.0");

        assertEquals(inOrder, inOrder.reversed().stream().map(text -> Version.of(text).orElseThrow()).sorted().map(Version::toString).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "", "2.3", "2.3.0.1", "2.3.0-rc1", " 2.3.0", "2.3.0\n", "v2.3.0", "-2.3.0", "2.3.12345678901"})
    void anythingElseIsNoVersion(String text) {
        assertEquals(Optional.empty(), Version.of(text));
    }

    @Test
    void aReleaseHasATagWithAV() {
        assertEquals(Version.of("2.4.0"), Version.ofTag("v2.4.0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2.4.0", "v2.4", "v2.4.0-beta.1", "v2.4.0-SNAPSHOT", "vv2.4.0", "v2.4.0/../..", "v2.4.0\"><b>", "latest", "v", ""})
    void anyOtherTagIsNoRelease(String tag) {
        assertEquals(Optional.empty(), Version.ofTag(tag));
    }

    @Test
    void theReleasePageHasAnAddressOfItsOwn() {
        assertEquals(URI.create("https://github.com/EfeCaginYildirim/sensor_data_collector/releases/tag/v2.4.0"),
            GitHubReleases.page(Version.of("2.4.0").orElseThrow()));
    }
}
