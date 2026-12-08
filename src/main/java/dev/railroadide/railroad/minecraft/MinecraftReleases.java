package dev.railroadide.railroad.minecraft;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares the release numbers that Minecraft version IDs start with.
 */
public final class MinecraftReleases {
    private static final Pattern RELEASE = Pattern.compile("[0-9]{1,9}(?:[.][0-9]{1,9})+");

    private MinecraftReleases() {
    }

    /**
     * Returns whether a version ID starts with a release number.
     *
     * @param version ID of a version
     * @return true for releases and their previews, such as {@code 1.21.5} and {@code 1.21.5-pre1}, but false for
     *         snapshots such as {@code 25w09a}
     */
    public static boolean startsWithRelease(String version) {
        return RELEASE.matcher(version).lookingAt();
    }

    /**
     * Compares the release numbers of two versions. A preview is equal to its release.
     *
     * @param first ID of a release or preview
     * @param second ID of a release or preview
     * @return a negative value, zero, or a positive value as the first release is older than, equal to, or newer than
     *         the second
     * @throws IllegalArgumentException if either ID does not start with a release number
     */
    public static int compare(String first, String second) {
        return Arrays.compare(parts(first), parts(second));
    }

    private static int[] parts(String version) {
        Matcher matcher = RELEASE.matcher(version);
        if (!matcher.lookingAt())
            throw new IllegalArgumentException("Not a Minecraft release: " + version);

        return Arrays.stream(matcher.group().split("[.]")).mapToInt(Integer::parseInt).toArray();
    }
}
