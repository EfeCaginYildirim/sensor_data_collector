package io.github.efecaginyildirim.collector.credential;

import com.sun.jna.LastErrorException;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The Credential Manager of Windows, through JNA, because no command of Windows gives a saved password back. The
 * entries are among the generic credentials there and stay on this computer.
 */
final class WindowsCredentialManager implements CredentialStore {

    private static final int GENERIC = 1;
    private static final int LOCAL_MACHINE = 2;
    private static final int NOT_FOUND = 1168;

    /** The functions of {@code advapi32.dll} that it needs. */
    interface Advapi32 extends StdCallLibrary {

        boolean CredWriteW(Credential credential, int flags);

        boolean CredReadW(WString name, int type, int flags, PointerByReference credential);

        boolean CredDeleteW(WString name, int type, int flags);

        void CredFree(Pointer credential);
    }

    /** The structure CREDENTIALW. */
    @Structure.FieldOrder({"flags", "type", "targetName", "comment", "lastWrittenLow", "lastWrittenHigh", "credentialBlobSize",
        "credentialBlob", "persist", "attributeCount", "attributes", "targetAlias", "userName"})
    public static final class Credential extends Structure {
        public int flags;
        public int type;
        public WString targetName;
        public WString comment;
        public int lastWrittenLow;
        public int lastWrittenHigh;
        public int credentialBlobSize;
        public Pointer credentialBlob;
        public int persist;
        public int attributeCount;
        public Pointer attributes;
        public WString targetAlias;
        public WString userName;

        /** An empty one, to be filled in. */
        public Credential() { }

        private Credential(Pointer memory) {
            super(memory);
            read();
        }
    }

    private final Supplier<Advapi32> library;

    WindowsCredentialManager() {
        this(() -> Native.load("advapi32", Advapi32.class));
    }

    /** With other functions than those of Windows; for tests. */
    WindowsCredentialManager(Supplier<Advapi32> library) {
        this.library = library;
    }

    @Override
    public Kind kind() {
        return Kind.CREDENTIAL_MANAGER;
    }

    @Override
    public void write(String name, String password) {
        byte[] text = password.getBytes(StandardCharsets.UTF_16LE); // as Windows itself writes it
        Advapi32 windows = load();
        try (Memory memory = new Memory(text.length)) {
            memory.write(0, text, 0, text.length);
            Credential credential = new Credential();
            credential.type = GENERIC;
            credential.targetName = target(name);
            credential.credentialBlobSize = text.length;
            credential.credentialBlob = memory;
            credential.persist = LOCAL_MACHINE;
            if (!windows.CredWriteW(credential, 0)) {
                throw failure();
            }
        }
    }

    @Override
    public Optional<String> read(String name) {
        Advapi32 windows = load();
        PointerByReference found = new PointerByReference();
        if (!windows.CredReadW(target(name), GENERIC, 0, found)) {
            if (Native.getLastError() == NOT_FOUND) {
                return Optional.empty();
            }
            throw failure();
        }
        try {
            Credential credential = new Credential(found.getValue());
            return Optional.ofNullable(credential.credentialBlob) // null if somebody has deleted the password there
                .map(blob -> new String(blob.getByteArray(0, credential.credentialBlobSize), StandardCharsets.UTF_16LE));
        } finally {
            windows.CredFree(found.getValue());
        }
    }

    @Override
    public void delete(String name) {
        if (!load().CredDeleteW(target(name), GENERIC, 0) && Native.getLastError() != NOT_FOUND) {
            throw failure();
        }
    }

    private Advapi32 load() {
        try {
            return library.get();
        } catch (LinkageError e) { // for example if an administrator does not allow it
            throw new CredentialException("the library for the Credential Manager could not be loaded", e);
        }
    }

    private static WString target(String name) {
        return new WString(SERVICE + ": " + name);
    }

    private static CredentialException failure() {
        int error = Native.getLastError();
        return new CredentialException("the Credential Manager refused: " + new LastErrorException(error).getMessage());
    }
}
