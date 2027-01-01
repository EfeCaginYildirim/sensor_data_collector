package io.github.efecaginyildirim.collector.update;

import java.util.Optional;

/**
 * The app that is running, and where its newer versions are.
 *
 * @param version  its version
 * @param releases where new versions are published
 */
public record Edition(Version version, Releases releases) {

    /** @return this app; empty if it does not come from a build and therefore has no version */
    public static Optional<Edition> current() {
        return Optional.ofNullable(Edition.class.getPackage().getImplementationVersion()).flatMap(Version::of)
            .map(version -> new Edition(version, new GitHubReleases()));
    }
}
