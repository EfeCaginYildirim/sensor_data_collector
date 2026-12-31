package io.github.efecaginyildirim.collector.update;

import java.io.IOException;

/** Where new versions of the app are published. */
@FunctionalInterface
public interface Releases {

    /**
     * Asks for the latest release, which can take a while.
     *
     * @return its version
     * @throws IOException          if there is no answer, or none that names a version
     * @throws InterruptedException if the thread is interrupted while it waits
     */
    Version latest() throws IOException, InterruptedException;
}
