package io.github.efecaginyildirim.collector.ui;

/** An error that maps to an HTTP status. */
final class HttpError extends RuntimeException {

    private static final long serialVersionUID = 1L;
    final int status;

    HttpError(int status, String message) {
        super(message);
        this.status = status;
    }
}
