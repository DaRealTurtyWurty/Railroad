package dev.railroadide.railroad.ide.sst.impl.java.eval;

import org.jspecify.annotations.Nullable;

/**
 * Stands in for an object that only exists while the game runs. Its methods and fields give default values.
 *
 * @param type type the object would have, or null when it isn't known
 */
public record Placeholder(@Nullable String type) {
}
