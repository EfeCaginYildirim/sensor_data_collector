package io.github.efecaginyildirim.collector.update;

import java.util.Comparator;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A version of the app.
 *
 * @param major    first number
 * @param minor    second number
 * @param patch    third number
 * @param released false for a build from the time before the release, which is older than the release
 */
public record Version(int major, int minor, int patch, boolean released) implements Comparable<Version> {

    private static final String DEVELOPMENT = "-SNAPSHOT";
    private static final Pattern NUMBERS = Pattern.compile("(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})(" + DEVELOPMENT + ")?");
    private static final Comparator<Version> BY_AGE = Comparator.comparingInt(Version::major).thenComparingInt(Version::minor)
        .thenComparingInt(Version::patch).thenComparing(Version::released);

    /**
     * @param text a version like "2.4.0" or "2.4.0-SNAPSHOT"
     * @return the version; empty if it is anything else
     */
    public static Optional<Version> of(String text) {
        Matcher m = NUMBERS.matcher(text);
        return m.matches() ? Optional.of(new Version(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
            Integer.parseInt(m.group(3)), m.group(4) == null)) : Optional.empty();
    }

    /**
     * @param tag the tag of a release like "v2.4.0"
     * @return the version that was released; empty if the tag is anything else
     */
    static Optional<Version> ofTag(String tag) {
        return tag.startsWith("v") ? of(tag.substring(1)).filter(Version::released) : Optional.empty();
    }

    @Override
    public int compareTo(Version other) {
        return BY_AGE.compare(this, other);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch + (released ? "" : DEVELOPMENT);
    }
}
