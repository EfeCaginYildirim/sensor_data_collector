package io.github.efecaginyildirim.collector.credential;

/** The system's credential store did not do what it was asked. The message never contains a password. */
public final class CredentialException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param message what went wrong */
    public CredentialException(String message) {
        super(message);
    }

    /**
     * @param message what went wrong
     * @param cause   why
     */
    public CredentialException(String message, Throwable cause) {
        super(message, cause);
    }
}
