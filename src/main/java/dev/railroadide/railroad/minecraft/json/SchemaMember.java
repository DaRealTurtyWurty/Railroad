package dev.railroadide.railroad.minecraft.json;

import org.jspecify.annotations.Nullable;

/**
 * Part of what a JSON object can contain.
 */
public sealed interface SchemaMember {
    /**
     * A property with a fixed name.
     *
     * @param key name of the property
     * @param type type of its value
     * @param optional whether the property can be left out
     * @param docs Markdown description of the property, or null if it has none
     * @param versions releases that have the property
     */
    record Field(String key, SchemaType type, boolean optional, @Nullable String docs, SchemaVersionRange versions)
        implements SchemaMember {
    }

    /**
     * The members of another object type, which are part of the same object.
     *
     * @param type a type that leads to the other object type
     * @param versions releases in which the members are included
     */
    record Spread(SchemaType type, SchemaVersionRange versions) implements SchemaMember {
    }

    /**
     * Any number of properties whose names are chosen by the author of the JSON.
     *
     * @param key type that every name has to match
     * @param value type of every value
     * @param versions releases that have these properties
     */
    record MapEntry(SchemaType key, SchemaType value, SchemaVersionRange versions) implements SchemaMember {
    }
}
