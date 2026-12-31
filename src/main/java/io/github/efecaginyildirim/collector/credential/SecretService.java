package io.github.efecaginyildirim.collector.credential;

import io.github.efecaginyildirim.collector.credential.SystemTool.Result;

import java.util.List;
import java.util.Optional;

/**
 * The keyring of a Linux desktop, through {@code secret-tool}. That command speaks to the Secret Service, which GNOME,
 * KDE and others have in common.
 *
 * <p>Unlike the one of macOS, it never prints what it got as a password, so its error messages can be passed on.
 */
final class SecretService implements CredentialStore {

    static final String COMMAND = "secret-tool";

    private final SystemTool tool;

    SecretService(SystemTool tool) {
        this.tool = tool;
    }

    @Override
    public Kind kind() {
        return Kind.KEYRING;
    }

    @Override
    public void write(String name, String password) {
        run(List.of(COMMAND, "store", "--label=" + SERVICE, "service", SERVICE, "account", name), password);
    }

    @Override
    public Optional<String> read(String name) {
        Result result = run(List.of(COMMAND, "lookup", "service", SERVICE, "account", name), "");
        return result.exitCode() == 0 ? Optional.of(result.output()) : Optional.empty();
    }

    @Override
    public void delete(String name) {
        run(List.of(COMMAND, "clear", "service", SERVICE, "account", name), "");
    }

    /** An entry that is not there and a real problem have the same exit code, but only the problem has a message. */
    private Result run(List<String> command, String input) {
        Result result = tool.run(command, input);
        if (result.exitCode() != 0 && !result.errors().isBlank()) {
            throw new CredentialException("the keyring refused: " + result.errors().strip());
        }
        return result;
    }
}
