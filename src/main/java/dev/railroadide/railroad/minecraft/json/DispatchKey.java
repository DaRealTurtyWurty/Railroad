package dev.railroadide.railroad.minecraft.json;

import java.util.List;

/**
 * Tells a {@link SchemaType.Dispatch} which entry of its table to use.
 */
public sealed interface DispatchKey {
    /**
     * Always uses the same entry.
     *
     * @param name name of the entry
     */
    record Fixed(String name) implements DispatchKey {
    }

    /**
     * Reads the name of the entry from the JSON.
     *
     * @param path names of the properties to follow, starting at the object that contains the dispatched type. The step
     *            {@code %parent} leads to the enclosing object instead, and {@code %key} to the name of the current
     *            property.
     */
    record Lookup(List<String> path) implements DispatchKey {
    }
}
