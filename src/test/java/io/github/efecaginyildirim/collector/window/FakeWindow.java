package io.github.efecaginyildirim.collector.window;

import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** A window without a screen: records what the app does with it and answers dialogs as the test says. */
public final class FakeWindow implements AppWindow {

    public final CompletableFuture<URI> page = new CompletableFuture<>();
    public final CompletableFuture<String> failure = new CompletableFuture<>();
    public final CompletableFuture<String> suggestedName = new CompletableFuture<>();
    public final AtomicInteger broughtToFront = new AtomicInteger();
    public final AtomicInteger closeRequests = new AtomicInteger();
    public volatile Optional<Path> saveAs = Optional.empty();
    private final CountDownLatch closed = new CountDownLatch(1);

    /** @return the page the app loads into the window */
    public URI awaitPage() throws Exception {
        return page.get(20, TimeUnit.SECONDS);
    }

    @Override
    public void show(URI uri) {
        page.complete(uri);
    }

    @Override
    public void runUntilClosed() {
        try {
            closed.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void toFront() {
        broughtToFront.incrementAndGet();
    }

    @Override
    public Optional<Path> chooseSaveFile(String name) {
        suggestedName.complete(name);
        return saveAs;
    }

    @Override
    public void requestClose() {
        closeRequests.incrementAndGet();
        closed.countDown();
    }

    @Override
    public void close() {
        closed.countDown();
    }

    @Override
    public void fail(String message) {
        failure.complete(message);
        closed.countDown();
    }
}
