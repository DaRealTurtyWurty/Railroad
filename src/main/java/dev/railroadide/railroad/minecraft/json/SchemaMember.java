package dev.railroadide.railroad.minecraft.json;

import org.jspecify.annotations.Nullable;

public sealed interface SchemaMember {
    record Field(String key, SchemaType type, boolean optional, @Nullable String docs, SchemaVersionRange versions)
        implements SchemaMember {
    }

    record Spread(SchemaType type, SchemaVersionRange versions) implements SchemaMember {
    }

    record MapEntry(SchemaType key, SchemaType value, SchemaVersionRange versions) implements SchemaMember {
    }
}
