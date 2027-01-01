package io.github.efecaginyildirim.collector.app;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Dependabot only changes {@code pom.xml}, and the notices that come with the app have to follow. */
class ThirdPartyNoticesTest {

    @ParameterizedTest
    @ValueSource(strings = {"jackson", "mssql-jdbc", "h2", "swt", "jna"})
    void theNoticesNameTheVersionThatComesWithTheApp(String library) throws IOException {
        Matcher version = Pattern.compile("<" + library + "\\.version>([\\d.]*\\d)")
            .matcher(Files.readString(Path.of("pom.xml")));
        assertTrue(version.find());

        assertTrue(Files.readString(Path.of("THIRD_PARTY_NOTICES.md")).contains("| " + version.group(1) + " |"),
            "THIRD_PARTY_NOTICES.md has to name version " + version.group(1));
    }
}
