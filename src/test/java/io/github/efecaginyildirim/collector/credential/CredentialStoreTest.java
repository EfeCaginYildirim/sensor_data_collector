package io.github.efecaginyildirim.collector.credential;

import io.github.efecaginyildirim.collector.credential.CredentialStore.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Which store an operating system has. */
class CredentialStoreTest {

    @Test
    void macOsAlwaysHasTheKeychain() {
        assertEquals(Optional.of(Kind.KEYCHAIN), find("Mac OS X", ""));
    }

    @Test
    void linuxHasAKeyringIfTheCommandForItIsInstalled(@TempDir Path dir) throws Exception {
        String path = dir.resolve("missing") + File.pathSeparator + dir;
        assertEquals(Optional.empty(), find("Linux", path));
        assertEquals(Optional.empty(), find("Linux", ""));

        Path tool = Files.createFile(dir.resolve("secret-tool"));
        assertTrue(tool.toFile().setExecutable(true));

        assertEquals(Optional.of(Kind.KEYRING), find("Linux", path));
    }

    @Test
    void windowsNeedsTheLibraryThatItsPackageBrings() {
        assertEquals(Optional.of(Kind.CREDENTIAL_MANAGER), find("Windows 11", ""));

        ClassLoader plainJar = new ClassLoader(ClassLoader.getPlatformClassLoader()) { };
        assertEquals(Optional.empty(), CredentialStore.find("Windows 11", "", plainJar));
        assertEquals(Kind.KEYCHAIN, CredentialStore.find("Mac OS X", "", plainJar).orElseThrow().kind());
    }

    private static Optional<Kind> find(String osName, String path) {
        return CredentialStore.find(osName, path, CredentialStoreTest.class.getClassLoader()).map(CredentialStore::kind);
    }
}
