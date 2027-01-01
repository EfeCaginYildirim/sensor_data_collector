package io.github.efecaginyildirim.collector.credential;

import io.github.efecaginyildirim.collector.credential.SystemTool.Result;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Keychain of macOS, through the system's own {@code security} command.
 *
 * <p>If the app made the entries itself, it would lose them with every update: macOS knows an app by its signature, and
 * without a certificate from Apple, each version has another one. What the command made stays readable for the command.
 *
 * <p>The command prints passwords to its error output, and also parts of its input that it did not understand. So
 * nothing that it prints may get into a message.
 */
final class MacKeychain implements CredentialStore {

    private static final List<String> COMMAND = List.of("/usr/bin/security", "-i"); // reads what to do from its input
    private static final int NOT_FOUND = 44;
    private static final int LONGEST_LINE = 4000; // it reads up to 4095 bytes, and takes the rest for another command

    /** {@code password: "s3cret"}, or {@code password: 0xC5BE  "\305\276"} if there is more to it than plain letters. */
    private static final Pattern PASSWORD = Pattern.compile("^password: (?:0x([0-9A-F]+)\\b.*|\"(.*)\")$", Pattern.MULTILINE);

    private final SystemTool tool;

    MacKeychain(SystemTool tool) {
        this.tool = tool;
    }

    @Override
    public Kind kind() {
        return Kind.KEYCHAIN;
    }

    @Override
    public void write(String name, String password) {
        check(run("add-generic-password -U", name, " -X " + HexFormat.of().formatHex(password.getBytes(StandardCharsets.UTF_8))));
    }

    @Override
    public Optional<String> read(String name) {
        Result result = run("find-generic-password", name, " -g");
        if (result.exitCode() == NOT_FOUND) {
            return Optional.empty();
        }
        check(result);
        Matcher password = PASSWORD.matcher(result.errors());
        if (!password.find()) {
            throw new CredentialException("the Keychain gave an answer that the app does not understand");
        }
        return Optional.of(password.group(1) == null ? password.group(2)
            : new String(HexFormat.of().parseHex(password.group(1)), StandardCharsets.UTF_8));
    }

    @Override
    public void delete(String name) {
        Result result = run("delete-generic-password", name, "");
        if (result.exitCode() != NOT_FOUND) {
            check(result);
        }
    }

    private Result run(String action, String name, String options) {
        String line = action + " -s " + quoted(SERVICE) + " -a " + quoted(name) + options;
        if (line.getBytes(StandardCharsets.UTF_8).length > LONGEST_LINE) {
            throw new CredentialException("the Keychain cannot take an entry that long");
        }
        return tool.run(COMMAND, line + "\n");
    }

    private static String quoted(String text) {
        if (text.contains("\n")) {
            throw new IllegalArgumentException("a line break would begin another command");
        }
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static void check(Result result) {
        if (result.exitCode() != 0) {
            throw new CredentialException("the Keychain refused with exit code " + result.exitCode());
        }
    }
}
