package io.github.efecaginyildirim.collector.window;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** A window without a screen: records what the app does with it and answers dialogs as the test says. */
public final class FakeWindow implements AppWindow, WindowToolkit {

    public final CompletableFuture<Host> host = new CompletableFuture<>();
    public final CompletableFuture<URI> page = new CompletableFuture<>();
    public final CompletableFuture<String> failure = new CompletableFuture<>();
    public final CompletableFuture<String> suggestedName = new CompletableFuture<>();
    public final AtomicInteger broughtToFront = new AtomicInteger();
    public final AtomicInteger closeRequests = new AtomicInteger();
    public final AtomicInteger colorChanges = new AtomicInteger();
    public final List<URI> openedInBrowser = new CopyOnWriteArrayList<>();
    private volatile boolean inBackground;
    public volatile Optional<Path> saveAs = Optional.empty();
    /** A native dialog that keeps the window's thread busy, even after the window is closed. */
    public volatile CountDownLatch dialog = new CountDownLatch(0);
    private final CountDownLatch closed = new CountDownLatch(1);

    @Override
    public Optional<AppWindow> open(Host app) {
        host.complete(app);
        return Optional.of(this);
    }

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
            dialog.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void toFront() {
        inBackground = false;
        broughtToFront.incrementAndGet();
    }

    @Override
    public void colorsChanged() {
        colorChanges.incrementAndGet();
    }

    @Override
    public void openInBrowser(URI address) {
        openedInBrowser.add(address);
    }

    @Override
    public Optional<Path> chooseSaveFile(String name) {
        suggestedName.complete(name);
        return saveAs;
    }

    @Override
    public boolean inBackground() {
        return inBackground;
    }

    /** What the user does with the close button: it ends the app, or only puts it into the background. */
    public void pressCloseButton() {
        if (host.join().background().isPresent()) {
            inBackground = true;
        } else {
            close();
        }
    }

    @Override
    public void requestClose() {
        closeRequests.incrementAndGet();
        close();
    }

    @Override
    public void close() {
        if (host.isDone()) {
            host.join().closing();
        }
        closed.countDown();
    }

    @Override
    public void fail(String message) {
        failure.complete(message);
        close();
    }
}
