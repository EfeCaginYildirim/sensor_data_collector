package io.github.efecaginyildirim.collector.credential;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * The operating system's own store for passwords, which keeps them encrypted for the user who is signed in.
 *
 * <p>Any call can take a while, because the system may ask the user to unlock the store first, and any call can fail
 * with a {@link CredentialException}.
 */
public interface CredentialStore {

    /** The stores that the app can use. */
    enum Kind {
        /** On macOS. */
        KEYCHAIN("macOS Keychain"),
        /** On Windows. */
        CREDENTIAL_MANAGER("Windows Credential Manager"),
        /** On Linux: the one of the desktop, such as GNOME's or KDE's. */
        KEYRING("system keyring");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        /** @return its name in messages */
        public String label() {
            return label;
        }
    }

    /** What all entries of this app are called in the store. */
    String SERVICE = "Sensor Data Collector";

    /** Long enough to unlock the store, but a daily collection must not wait forever for a user who is not there. */
    Duration PATIENCE = Duration.ofSeconds(60);

    /** @return which store it is */
    Kind kind();

    /**
     * Keeps a password, in place of the one that had this name before.
     *
     * @param name     name of the entry
     * @param password the password
     */
    void write(String name, String password);

    /**
     * @param name name of the entry
     * @return its password; empty if there is no such entry, or if the user did not unlock the store
     */
    Optional<String> read(String name);

    /**
     * Deletes a password, if there is one.
     *
     * @param name name of the entry
     */
    void delete(String name);

    /** @return the store of this computer; empty if it has none that the app can use */
    static Optional<CredentialStore> find() {
        return find(System.getProperty("os.name", ""), System.getenv().getOrDefault("PATH", ""), CredentialStore.class.getClassLoader());
    }

    /**
     * Looks for the store of an operating system; separated from {@link #find()} for testing.
     *
     * @param osName  value of {@code os.name}
     * @param path    the folders in which the system looks for commands
     * @param classes finds JNA, which only the package for Windows brings
     */
    static Optional<CredentialStore> find(String osName, String path, ClassLoader classes) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            return hasJna(classes) ? Optional.of(new WindowsCredentialManager()) : Optional.empty();
        }
        SystemTool tool = SystemTool.withTimeLimit(PATIENCE);
        if (os.startsWith("mac") || os.startsWith("darwin")) {
            return Optional.of(new MacKeychain(tool));
        }
        boolean installed = Arrays.stream(path.split(File.pathSeparator))
            .anyMatch(folder -> Files.isExecutable(Path.of(folder, SecretService.COMMAND)));
        return installed ? Optional.of(new SecretService(tool)) : Optional.empty();
    }

    private static boolean hasJna(ClassLoader classes) {
        try {
            Class.forName("com.sun.jna.Native", false, classes);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
