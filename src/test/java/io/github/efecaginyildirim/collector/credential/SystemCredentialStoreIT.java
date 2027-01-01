package io.github.efecaginyildirim.collector.credential;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The real store of this computer, with an entry of its own that it deletes afterwards. It is not part of the normal
 * build, because the system may ask to unlock the store, and it does not run by accident either:
 * <pre>
 * mvn test -Dtest=SystemCredentialStoreIT -Dreal-store=true
 * </pre>
 */
@EnabledIfSystemProperty(named = "real-store", matches = "true")
class SystemCredentialStoreIT {

    private final CredentialStore store = CredentialStore.find().orElseThrow();
    private final String name = "https://api.example.com " + UUID.randomUUID();

    @AfterEach
    void forget() {
        store.delete(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"s3cret", "a\"b", "a\\b", "žłΩ 密码 🔑", "0x4142", "$(id) `id` ;|& %PATH%", "-w --help"})
    void aPasswordComesBackAsItWasUntilItIsReplacedOrDeleted(String password) {
        assertEquals(Optional.empty(), store.read(name));
        store.write(name, "an older one");
        store.write(name, password);
        assertEquals(Optional.of(password), store.read(name));

        store.delete(name);

        assertEquals(Optional.empty(), store.read(name));
        assertDoesNotThrow(() -> store.delete(name));
    }
}
