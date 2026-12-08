package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Describes the JSON that Minecraft accepts in one place, for every release the schemas cover.
 */
public sealed interface SchemaType {
    /**
     * A JSON object.
     *
     * @param members what the object can contain
     */
    record Struct(List<SchemaMember> members) implements SchemaType {
    }

    /**
     * A JSON array.
     *
     * @param item type of every element
     */
    record ListOf(SchemaType item) implements SchemaType {
    }

    /**
     * A value of any one of several types.
     *
     * @param variants accepted types, each with the releases that accept it
     */
    record Union(List<SchemaVariant> variants) implements SchemaType {
    }

    /**
     * A string.
     *
     * @param registry registry that the string names an entry of, such as {@code item}, or null for any text
     * @param tags whether the string can name a tag of the registry
     */
    record Text(@Nullable String registry, Tags tags) implements SchemaType {
        /**
         * Creates a string that cannot name a tag.
         *
         * @param registry registry that the string names an entry of, or null for any text
         */
        public Text(@Nullable String registry) {
            this(registry, Tags.NONE);
        }
    }

    /**
     * Says whether a string can name a tag.
     */
    enum Tags {
        /**
         * The string names an entry of the registry.
         */
        NONE,
        /**
         * The string names an entry, or a tag after a {@code #}.
         */
        ALLOWED,
        /**
         * The string names a tag after a {@code #}.
         */
        REQUIRED,
        /**
         * The string names a tag without a {@code #}.
         */
        IMPLICIT
    }

    /**
     * A number.
     *
     * @param whole whether the number cannot have a fraction
     * @param min smallest accepted number, or null if there is none
     * @param max largest accepted number, or null if there is none
     */
    record Numeric(boolean whole, @Nullable Double min, @Nullable Double max) implements SchemaType {
    }

    /**
     * Either {@code true} or {@code false}.
     */
    record Bool() implements SchemaType {
    }

    /**
     * One exact string, number or boolean.
     *
     * @param value the only accepted value
     * @param docs Markdown description of the value, or null if it has none
     */
    record Literal(JsonPrimitive value, @Nullable String docs) implements SchemaType {
    }

    /**
     * A named type of {@link MinecraftSchemas#types()}, or a parameter inside the body of a {@link Template}.
     *
     * @param path name of the type or parameter
     */
    record Reference(String path) implements SchemaType {
    }

    /**
     * A type that is chosen from a table of {@link MinecraftSchemas#dispatchers()}.
     *
     * @param registry name of the table
     * @param key where to find the name of the table's entry
     */
    record Dispatch(String registry, DispatchKey key) implements SchemaType {
    }

    /**
     * A type with parameters, which a {@link Concrete} replaces with other types.
     *
     * @param parameters names that a {@link Reference} in the body uses for the parameters
     * @param body the type containing the parameters
     */
    record Template(List<String> parameters, SchemaType body) implements SchemaType {
    }

    /**
     * A use of a {@link Template}.
     *
     * @param template a type that leads to the template
     * @param arguments types that replace the template's parameters, in the same order
     */
    record Concrete(SchemaType template, List<SchemaType> arguments) implements SchemaType {
    }

    /**
     * Any JSON value, which also stands for types that Railroad does not understand.
     */
    record Any() implements SchemaType {
    }
}
