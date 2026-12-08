package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.minecraft.MinecraftReleases;
import org.jspecify.annotations.Nullable;

/**
 * The Minecraft releases that part of a schema applies to.
 *
 * @param since first release in the range, or null if it has no lower limit
 * @param until first release after the range, or null if it has no upper limit
 */
public record SchemaVersionRange(@Nullable String since, @Nullable String until) {
    /**
     * Contains every release.
     */
    public static final SchemaVersionRange ALL = new SchemaVersionRange(null, null);

    /**
     * Returns whether a release is in this range.
     *
     * @param release ID of a release, or of a preview to treat as its release
     * @return true if the range contains the release
     * @throws IllegalArgumentException if this range has a limit and the ID does not start with a release number
     */
    public boolean contains(String release) {
        return (since == null || MinecraftReleases.compare(release, since) >= 0)
            && (until == null || MinecraftReleases.compare(release, until) < 0);
    }
}
