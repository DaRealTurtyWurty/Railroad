package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import java.util.List;

public sealed interface SchemaType {
    record Struct(List<SchemaMember> members) implements SchemaType {
    }

    record ListOf(SchemaType item) implements SchemaType {
    }

    record Union(List<SchemaVariant> variants) implements SchemaType {
    }

    record Text(@Nullable String registry) implements SchemaType {
    }

    record Numeric(boolean whole, @Nullable Double min, @Nullable Double max) implements SchemaType {
    }

    record Bool() implements SchemaType {
    }

    record Literal(JsonPrimitive value, @Nullable String docs) implements SchemaType {
    }

    record Reference(String path) implements SchemaType {
    }

    record Dispatch(String registry, DispatchKey key) implements SchemaType {
    }

    record Template(List<String> parameters, SchemaType body) implements SchemaType {
    }

    record Concrete(SchemaType template, List<SchemaType> arguments) implements SchemaType {
    }

    record Any() implements SchemaType {
    }
}
