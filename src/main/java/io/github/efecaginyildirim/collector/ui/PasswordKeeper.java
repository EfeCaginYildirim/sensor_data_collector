package io.github.efecaginyildirim.collector.ui;

import io.github.efecaginyildirim.collector.credential.CredentialException;
import io.github.efecaginyildirim.collector.credential.CredentialStore;

import java.util.Optional;

/** Hands passwords to the credential store of the system, and trusts it only with those that it gives back. */
final class PasswordKeeper {

    private static final System.Logger LOG = System.getLogger(PasswordKeeper.class.getName());

    private final CredentialStore store;

    PasswordKeeper(CredentialStore store) {
        this.store = store;
    }

    /** @return which store it is */
    CredentialStore.Kind kind() {
        return store.kind();
    }

    /**
     * @param name     a new name for the entry
     * @param password the password
     * @return whether the store has it now and gives it back as it was; if not, no entry is left there
     */
    boolean keep(String name, String password) {
        try {
            store.write(name, password);
            if (store.read(name).equals(Optional.of(password))) {
                return true;
            }
            warn("did not give a password back as it was", null);
        } catch (CredentialException e) {
            warn("did not take a password", e);
        }
        forget(name);
        return false;
    }

    /**
     * @param name name of the entry
     * @return its password
     * @throws CredentialException if the store does not give it, with a message for the user
     */
    String read(String name) {
        try {
            Optional<String> password = store.read(name);
            if (password.isPresent()) {
                return password.get();
            }
            warn("has no entry " + name + ", or is locked", null);
        } catch (CredentialException e) {
            warn("did not give a password", e);
        }
        throw new CredentialException("the password could not be read from the " + kind().label()
            + "; try again, or enter it again in the settings");
    }

    /** @param name name of an entry that is no longer needed */
    void forget(String name) {
        try {
            store.delete(name);
        } catch (CredentialException e) {
            warn("did not delete the entry " + name, e);
        }
    }

    private void warn(String problem, CredentialException cause) {
        LOG.log(System.Logger.Level.WARNING, () -> "the " + kind().label() + " " + problem, cause);
    }
}
