package dev.railroadide.railroad.minecraft.json;

import java.util.List;

/**
 * Tells a {@link SchemaType.Dispatch} which entry of its table to use.
 */
public sealed interface DispatchKey {
    /**
     * Always uses the same entry.
     *
     * @param name name of the entry, or {@code %fallback} for any entry of the table
     */
    record Fixed(String name) implements DispatchKey {
    }

    /**
     * Reads the name of the entry from the JSON.
     *
     * @param path names of the properties to follow. For members included in an object, they start at that object. For
     *            a value, they start at the object or array that contains it. The step {@code %parent} leads to the
     *            enclosing object or array instead, and {@code %key} to the name of the current property.
     */
    record Lookup(List<String> path) implements DispatchKey {
    }
}
