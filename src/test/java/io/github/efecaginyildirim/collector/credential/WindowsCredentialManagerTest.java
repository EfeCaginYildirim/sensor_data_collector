package io.github.efecaginyildirim.collector.credential;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.PointerByReference;
import io.github.efecaginyildirim.collector.credential.WindowsCredentialManager.Advapi32;
import io.github.efecaginyildirim.collector.credential.WindowsCredentialManager.Credential;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** The Credential Manager with a fake of its functions; {@link SystemCredentialStoreIT} uses the real ones. */
class WindowsCredentialManagerTest {

    private static final String NAME = "https://api.example.com 3f2a6c1e";

    private final FakeAdvapi32 windows = new FakeAdvapi32();
    private final CredentialStore manager = new WindowsCredentialManager(() -> windows);

    @ParameterizedTest
    @ValueSource(strings = {"s3cret", "a\"b\\c", "žłΩ 密码 🔑"})
    void aPasswordComesBackAsItWas(String password) {
        manager.write(NAME, password);

        assertEquals(Optional.of(password), manager.read(NAME));
        assertEquals(List.of(), windows.lent, "the memory with the password is given back");
    }

    @Test
    void aNewPasswordReplacesTheOldOneAndOtherEntriesStay() {
        manager.write(NAME, "old");
        manager.write("other", "another");

        manager.write(NAME, "new");

        assertEquals(Optional.of("new"), manager.read(NAME));
        assertEquals(Optional.of("another"), manager.read("other"));
    }

    @Test
    void anEntryThatIsNotThereIsNoFailure() {
        assertEquals(Optional.empty(), manager.read(NAME));
        assertDoesNotThrow(() -> manager.delete(NAME));

        manager.write(NAME, "s3cret");
        manager.delete(NAME);

        assertEquals(Optional.empty(), manager.read(NAME));
    }

    @Test
    void anEntryWhosePasswordSomebodyDeletedHasNone() {
        windows.entries.put("Sensor Data Collector: " + NAME, new byte[0]);

        assertEquals(Optional.empty(), manager.read(NAME));
    }

    @Test
    void theListOfWindowsShowsWhoseEntryItIs() {
        manager.write(NAME, "s3cret");

        assertEquals("[Sensor Data Collector: " + NAME + "]", windows.entries.keySet().toString());
    }

    @Test
    void aRefusalNamesTheErrorOfWindows() {
        windows.refuseWith = 1312; // "A specified logon session does not exist"

        for (Runnable call : List.<Runnable>of(() -> manager.write(NAME, "s3cret"), () -> manager.read(NAME), () -> manager.delete(NAME))) {
            CredentialException e = assertThrows(CredentialException.class, call::run);
            assertTrue(e.getMessage().contains("1312"), e.getMessage());
        }
    }

    @Test
    void aLibraryThatDoesNotLoadIsAProblemOfTheStore() {
        CredentialStore blocked = new WindowsCredentialManager(() -> {
            throw new UnsatisfiedLinkError("blocked by the administrator");
        });

        assertThrows(CredentialException.class, () -> blocked.read(NAME));
    }

    /**
     * Keeps entries like {@code advapi32.dll}. It looks at the memory where Windows does, at the offsets that the
     * structure CREDENTIALW has on every 64-bit Windows.
     */
    private static final class FakeAdvapi32 implements Advapi32 {

        private static final int SIZE = 80;
        private static final int NOT_FOUND = 1168;

        final Map<String, byte[]> entries = new HashMap<>();
        final List<Pointer> lent = new ArrayList<>();
        int refuseWith;

        @Override
        public boolean CredWriteW(Credential credential, int flags) {
            credential.write(); // as JNA does before it calls the real function
            Pointer memory = credential.getPointer();
            assertEquals(SIZE, credential.size());
            assertEquals(1, memory.getInt(4), "CRED_TYPE_GENERIC");
            assertEquals(2, memory.getInt(48), "CRED_PERSIST_LOCAL_MACHINE");
            if (refuseWith != 0) {
                return fail(refuseWith);
            }
            entries.put(memory.getPointer(8).getWideString(0), memory.getPointer(40).getByteArray(0, memory.getInt(32)));
            return true;
        }

        @Override
        public boolean CredReadW(WString name, int type, int flags, PointerByReference credential) {
            byte[] password = entries.get(name.toString());
            if (refuseWith != 0 || password == null || type != 1) {
                return fail(refuseWith != 0 ? refuseWith : NOT_FOUND);
            }
            Memory memory = new Memory(SIZE + password.length);
            memory.clear();
            memory.setInt(4, type);
            memory.setInt(32, password.length);
            memory.setPointer(40, password.length == 0 ? null : memory.share(SIZE));
            memory.write(SIZE, password, 0, password.length);
            lent.add(memory);
            credential.setValue(memory);
            return true;
        }

        @Override
        public boolean CredDeleteW(WString name, int type, int flags) {
            return refuseWith != 0 ? fail(refuseWith) : entries.remove(name.toString()) != null || fail(NOT_FOUND);
        }

        @Override
        public void CredFree(Pointer credential) {
            assertTrue(lent.removeIf(memory -> memory.equals(credential)));
        }

        private static boolean fail(int error) {
            Native.setLastError(error);
            return false;
        }
    }
}
