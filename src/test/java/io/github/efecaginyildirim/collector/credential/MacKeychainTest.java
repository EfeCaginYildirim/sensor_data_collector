package io.github.efecaginyildirim.collector.credential;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** The Keychain with a fake of the {@code security} command; {@link SystemCredentialStoreIT} uses the real one. */
class MacKeychainTest {

    private static final String NAME = "https://api.example.com 3f2a6c1e";

    private final FakeSecurity security = new FakeSecurity();
    private final CredentialStore keychain = new MacKeychain(security);

    @ParameterizedTest
    @ValueSource(strings = {"s3cret", "a\"b", "\"", "a\\b", "a'b", "žłΩ", "0x4142", "4142", "two words ", "$(id) `id` ;|&", "tab\there"})
    void aPasswordComesBackAsItWas(String password) {
        keychain.write(NAME, password);

        assertEquals(Optional.of(password), keychain.read(NAME));
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '\0', value = {
        "s3cret,    password: \"s3cret\"",
        "a\"b,      password: \"a\"b\"",
        "a\\b,      password: 0x615C62  \"a\\134b\"",
        "pässword,  password: 0x70C3A47373776F7264  \"p\\303\\244ssword\"",
        "0x4142,    password: \"0x4142\""})
    void theAnswersOfTheRealCommandAreUnderstood(String password, String recorded) {
        CredentialStore answering = new MacKeychain((command, input) -> new SystemTool.Result(0, "keychain: \"login\"\n", recorded + "\n"));

        assertEquals(Optional.of(password), answering.read(NAME));
    }

    @Test
    void aNewPasswordReplacesTheOldOneAndOtherEntriesStay() {
        keychain.write(NAME, "old");
        keychain.write("other", "another");

        keychain.write(NAME, "new");

        assertEquals(Optional.of("new"), keychain.read(NAME));
        assertEquals(Optional.of("another"), keychain.read("other"));
    }

    @Test
    void anEntryThatIsNotThereIsNoFailure() {
        assertEquals(Optional.empty(), keychain.read(NAME));
        assertDoesNotThrow(() -> keychain.delete(NAME));

        keychain.write(NAME, "s3cret");
        keychain.delete(NAME);

        assertEquals(Optional.empty(), keychain.read(NAME));
    }

    @Test
    void otherProgramsSeeNothingButTheCommandItself() {
        keychain.write(NAME, "s3cret");
        keychain.read(NAME);
        keychain.delete(NAME);

        assertEquals(List.of("/usr/bin/security", "-i"), security.arguments.stream().distinct().toList());
    }

    @Test
    void aRefusalNamesTheExitCodeButNothingThatTheCommandPrinted() {
        security.refuseWith = 36; // "User interaction is not allowed", as on a locked screen

        for (Runnable call : List.<Runnable>of(() -> keychain.write(NAME, "s3cret"), () -> keychain.read(NAME), () -> keychain.delete(NAME))) {
            CredentialException e = assertThrows(CredentialException.class, call::run);
            assertTrue(e.getMessage().contains("36"), e.getMessage());
            assertFalse(e.getMessage().contains("printed"), e.getMessage());
        }
    }

    @Test
    void aPasswordThatIsTooLongForTheCommandIsRefusedAndNotRepeatedInTheMessage() {
        CredentialException e = assertThrows(CredentialException.class, () -> keychain.write(NAME, "k".repeat(3000)));

        assertFalse(e.getMessage().contains("6b6b"), e.getMessage());
        assertEquals(List.of(), security.arguments, "the command would take the end of the line for another command");
        String longest = "k".repeat(1900);
        keychain.write(NAME, longest);
        assertEquals(Optional.of(longest), keychain.read(NAME));
    }

    @Test
    void anUnknownAnswerIsNotTakenForAPassword() {
        CredentialStore strange = new MacKeychain((command, input) -> new SystemTool.Result(0, "", "secret is s3cret"));

        CredentialException e = assertThrows(CredentialException.class, () -> strange.read(NAME));

        assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
    }

    @Test
    void aNameCannotAddACommand() {
        keychain.write("x\" -s \"other", "s3cret");
        assertEquals(Optional.of("s3cret"), keychain.read("x\" -s \"other"));

        assertThrows(IllegalArgumentException.class, () -> keychain.delete("x\ndelete-keychain"));
    }

    /** Does what the command did on macOS 27.3, also with a line of more than 4095 characters: the rest is the next command. */
    private static final class FakeSecurity implements SystemTool {

        private static final Pattern LINE = Pattern.compile(
            "(add-generic-password -U|find-generic-password|delete-generic-password) -s \"Sensor Data Collector\" -a \"((?:[^\"\\\\]|\\\\.)*)\""
                + "(?: -X ([0-9a-f]+)| -g)?");

        final Map<String, String> entries = new HashMap<>();
        final List<String> arguments = new ArrayList<>();
        int refuseWith;

        @Override
        public Result run(List<String> command, String input) {
            arguments.addAll(command);
            assertTrue(input.endsWith("\n") && input.indexOf('\n') == input.length() - 1, "one line");
            if (refuseWith != 0) {
                return new Result(refuseWith, "", "printed: " + input);
            }
            Result result = execute(input.substring(0, Math.min(input.length() - 1, 4095)));
            return input.length() <= 4096 ? result
                : new Result(1, "", "security: unknown command \"" + input.substring(4095).strip() + "\"");
        }

        private Result execute(String line) {
            Matcher m = LINE.matcher(line);
            assertTrue(m.matches(), line);
            String account = m.group(2).replaceAll("\\\\(.)", "$1");
            if (m.group(1).startsWith("add")) {
                String hex = m.group(3).substring(0, m.group(3).length() / 2 * 2);
                entries.put(account, new String(HexFormat.of().parseHex(hex), StandardCharsets.UTF_8));
                return new Result(0, "", "");
            }
            String password = m.group(1).startsWith("delete") ? entries.remove(account) : entries.get(account);
            if (password == null) {
                return new Result(44, "", "security: SecKeychainSearchCopyNext: The specified item could not be found in the keychain.\n");
            }
            return new Result(0, "keychain: \"login\"\n", "password: " + (password.matches("[ -~&&[^\\\\]]*") ? "\"" + password + "\""
                : "0x" + HexFormat.of().withUpperCase().formatHex(password.getBytes(StandardCharsets.UTF_8)) + "  \"...\"") + "\n");
        }
    }
}
