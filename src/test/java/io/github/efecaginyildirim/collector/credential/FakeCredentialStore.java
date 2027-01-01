package io.github.efecaginyildirim.collector.credential;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.function.UnaryOperator;

/** A credential store in memory, which also refuses, and loses or changes what it gets, if a test wants that. */
public final class FakeCredentialStore implements CredentialStore {

    /** The passwords by the names of their entries. */
    public final Map<String, String> entries = new ConcurrentHashMap<>();

    /** Happens first in every call, for example a question to the user. */
    public volatile Runnable beforeEachCall = () -> { };

    /** What it gives back of a password; {@code null} if nothing. */
    public volatile UnaryOperator<String> givesBack = password -> password;

    /** From now on, it refuses everything. */
    public void refuse() {
        beforeEachCall = () -> {
            throw new CredentialException("the fake refused");
        };
    }

    /** From now on, it is locked, and every call waits for the user to unlock it. */
    public Lock lock() {
        Lock lock = new Lock();
        beforeEachCall = lock::waitForTheUser;
        return lock;
    }

    /** What the system shows to the user. */
    public static final class Lock {
        private final CountDownLatch asked = new CountDownLatch(1);
        private final CountDownLatch unlocked = new CountDownLatch(1);
        private final CountDownLatch givenUp = new CountDownLatch(1);

        private void waitForTheUser() {
            asked.countDown();
            try {
                unlocked.await();
            } catch (InterruptedException e) {
                givenUp.countDown();
                Thread.currentThread().interrupt();
                throw new CredentialException("interrupted", e);
            }
        }

        /** Waits until the app has asked for a password. */
        public void awaitQuestion() throws InterruptedException {
            asked.await();
        }

        /** Waits until the app no longer waits for the user. */
        public void awaitGivingUp() throws InterruptedException {
            givenUp.await();
        }

        /** Lets all calls go on. */
        public void unlock() {
            unlocked.countDown();
        }
    }

    /** From now on, it works. */
    public void work() {
        beforeEachCall = () -> { };
        givesBack = password -> password;
    }

    @Override
    public Kind kind() {
        return Kind.KEYCHAIN;
    }

    @Override
    public void write(String name, String password) {
        beforeEachCall.run();
        entries.put(name, password);
    }

    @Override
    public Optional<String> read(String name) {
        beforeEachCall.run();
        return Optional.ofNullable(entries.get(name)).map(givesBack);
    }

    @Override
    public void delete(String name) {
        beforeEachCall.run();
        entries.remove(name);
    }
}
