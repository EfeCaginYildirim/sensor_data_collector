package io.github.efecaginyildirim.collector.credential;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** The keyring with a fake of the {@code secret-tool} command; {@link SystemCredentialStoreIT} uses the real one. */
class SecretServiceTest {

    private static final String NAME = "https://api.example.com 3f2a6c1e";

    private final FakeSecretTool tool = new FakeSecretTool();
    private final CredentialStore keyring = new SecretService(tool);

    @ParameterizedTest
    @ValueSource(strings = {"s3cret", "a\"b", "a\\b", "žłΩ", " spaces ", "two\nlines\n"})
    void aPasswordComesBackAsItWas(String password) {
        keyring.write(NAME, password);

        assertEquals(Optional.of(password), keyring.read(NAME));
    }

    @Test
    void aNewPasswordReplacesTheOldOneAndOtherEntriesStay() {
        keyring.write(NAME, "old");
        keyring.write("other", "another");

        keyring.write(NAME, "new");

        assertEquals(Optional.of("new"), keyring.read(NAME));
        assertEquals(Optional.of("another"), keyring.read("other"));
    }

    @Test
    void anEntryThatIsNotThereIsNoFailure() {
        assertEquals(Optional.empty(), keyring.read(NAME));
        assertDoesNotThrow(() -> keyring.delete(NAME));

        keyring.write(NAME, "s3cret");
        keyring.delete(NAME);

        assertEquals(Optional.empty(), keyring.read(NAME));
    }

    @Test
    void thePasswordIsNeverAnArgumentThatOtherProgramsCouldSee() {
        keyring.write(NAME, "s3cret");
        keyring.read(NAME);
        keyring.delete(NAME);

        assertEquals(List.of("store", "lookup", "clear"), tool.commands.stream().map(command -> command.get(1)).toList());
        assertTrue(tool.commands.stream().flatMap(List::stream).noneMatch(argument -> argument.contains("s3cret")));
    }

    @Test
    void aComputerWithoutAKeyringSaysWhy() {
        tool.problem = "secret-tool: Cannot autolaunch D-Bus without X11 $DISPLAY\n";

        for (Runnable call : List.<Runnable>of(() -> keyring.write(NAME, "s3cret"), () -> keyring.read(NAME), () -> keyring.delete(NAME))) {
            CredentialException e = assertThrows(CredentialException.class, call::run);
            assertTrue(e.getMessage().contains("Cannot autolaunch D-Bus"), e.getMessage());
        }
    }

    /** Does what the source of secret-tool 0.21 says. */
    private static final class FakeSecretTool implements SystemTool {

        final Map<List<String>, String> entries = new HashMap<>();
        final List<List<String>> commands = new ArrayList<>();
        String problem = "";

        @Override
        public Result run(List<String> command, String input) {
            commands.add(command);
            assertEquals("secret-tool", command.get(0));
            boolean store = command.get(1).equals("store");
            assertEquals(store, command.get(2).startsWith("--label="));
            List<String> attributes = command.subList(store ? 3 : 2, command.size());
            assertEquals(0, attributes.size() % 2, "attributes and values in pairs");
            if (!problem.isEmpty()) {
                return new Result(1, "", problem);
            }
            return switch (command.get(1)) {
                case "store" -> {
                    entries.put(attributes, input);
                    yield new Result(0, "", "");
                }
                case "lookup" -> entries.containsKey(attributes) ? new Result(0, entries.get(attributes), "") : new Result(1, "", "");
                case "clear" -> new Result(entries.remove(attributes) == null ? 1 : 0, "", "");
                default -> new Result(2, "", "usage: secret-tool store ...");
            };
        }
    }
}
