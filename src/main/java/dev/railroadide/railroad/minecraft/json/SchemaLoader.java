package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;

import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads the compiled form of the vanilla-mcdoc schemas, which Spyglass publishes as JSON.
 */
public final class SchemaLoader {
    private SchemaLoader() {
    }

    /**
     * Reads every type and dispatcher table. Kinds of types that are not supported become {@link SchemaType.Any}.
     *
     * @param reader source of the JSON, which is not closed
     * @return the schemas for all releases
     */
    public static MinecraftSchemas load(Reader reader) {
        JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();

        Map<String, Map<String, SchemaVariant>> dispatchers = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("mcdoc/dispatcher").entrySet()) {
            dispatchers.put(entry.getKey(), readVariants(entry.getValue().getAsJsonObject()));
        }

        return new MinecraftSchemas(readVariants(root.getAsJsonObject("mcdoc")), dispatchers);
    }

    private static Map<String, SchemaVariant> readVariants(JsonObject json) {
        Map<String, SchemaVariant> variants = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            variants.put(entry.getKey(), readVariant(entry.getValue().getAsJsonObject()));
        }

        return variants;
    }

    private static SchemaType readType(JsonObject json) {
        return switch (json.get("kind").getAsString()) {
            case "boolean" -> new SchemaType.Bool();
            case "reference" -> new SchemaType.Reference(json.get("path").getAsString());
            case "list" -> new SchemaType.ListOf(readType(json.getAsJsonObject("item")));
            case "struct" -> {
                List<SchemaMember> members = new ArrayList<>();
                for (JsonElement field : json.getAsJsonArray("fields")) {
                    members.add(readMember(field.getAsJsonObject()));
                }

                yield new SchemaType.Struct(members);
            }

            case "union" -> {
                List<SchemaVariant> variants = new ArrayList<>();
                for (JsonElement member : json.getAsJsonArray("members")) {
                    variants.add(readVariant(member.getAsJsonObject()));
                }

                yield new SchemaType.Union(variants);
            }

            case "byte", "short", "int", "long" -> readNumeric(json, true);
            case "float", "double" -> readNumeric(json, false);
            case "int_array" -> new SchemaType.ListOf(new SchemaType.Numeric(true, null, null));
            case "string" -> readText(json);
            case "literal" -> new SchemaType.Literal(json.getAsJsonObject("value").getAsJsonPrimitive("value"), null);

            case "enum" -> {
                List<SchemaVariant> variants = new ArrayList<>();
                for (JsonElement element : json.getAsJsonArray("values")) {
                    JsonObject value = element.getAsJsonObject();
                    var literal = new SchemaType.Literal(value.getAsJsonPrimitive("value"), readString(value, "desc"));
                    variants.add(new SchemaVariant(literal, readVersions(value)));
                }

                yield new SchemaType.Union(variants);
            }

            case "dispatcher" -> new SchemaType.Dispatch(json.get("registry").getAsString(),
                readDispatchKey(json.getAsJsonArray("parallelIndices").get(0).getAsJsonObject()));

            case "template" -> {
                List<String> parameters = new ArrayList<>();
                for (JsonElement parameter : json.getAsJsonArray("typeParams")) {
                    parameters.add(parameter.getAsJsonObject().get("path").getAsString());
                }

                yield new SchemaType.Template(parameters, readType(json.getAsJsonObject("child")));
            }

            case "concrete" -> {
                List<SchemaType> arguments = new ArrayList<>();
                for (JsonElement argument : json.getAsJsonArray("typeArgs")) {
                    arguments.add(readType(argument.getAsJsonObject()));
                }

                yield new SchemaType.Concrete(readType(json.getAsJsonObject("child")), arguments);
            }

            default -> new SchemaType.Any();
        };
    }

    private static SchemaVersionRange readVersions(JsonObject json) {
        if (!json.has("attributes"))
            return SchemaVersionRange.ALL;

        String since = null;
        String until = null;
        for (JsonElement element : json.getAsJsonArray("attributes")) {
            JsonObject attribute = element.getAsJsonObject();
            String name = attribute.get("name").getAsString();
            if (name.equals("since")) {
                since = readAttributeText(attribute);
            } else if (name.equals("until")) {
                until = readAttributeText(attribute);
            }
        }

        return new SchemaVersionRange(since, until);
    }

    private static String readAttributeText(JsonObject attribute) {
        return attribute.getAsJsonObject("value").getAsJsonObject("value").get("value").getAsString();
    }

    private static SchemaMember readMember(JsonObject json) {
        SchemaType type = readType(json.getAsJsonObject("type"));
        SchemaVersionRange versions = readVersions(json);

        if ("spread".equals(json.get("kind").getAsString()))
            return new SchemaMember.Spread(type, versions);

        JsonElement key = json.get("key");
        if (key.isJsonObject())
            return new SchemaMember.MapEntry(readType(key.getAsJsonObject()), type, versions);

        boolean optional = json.has("optional") && json.get("optional").getAsBoolean();
        String docs = readString(json, "desc");
        return new SchemaMember.Field(key.getAsString(), type, optional, docs, versions);
    }

    private static String readLiteral(JsonObject literal) {
        return literal.getAsJsonObject("value").get("value").getAsString();
    }

    private static SchemaType readText(JsonObject json) {
        if (!json.has("attributes"))
            return new SchemaType.Text(null);

        for (JsonElement element : json.getAsJsonArray("attributes")) {
            JsonObject attribute = element.getAsJsonObject();
            if (!attribute.get("name").getAsString().equals("id") || !attribute.has("value"))
                continue;

            JsonObject value = attribute.getAsJsonObject("value");
            if (!value.get("kind").getAsString().equals("tree"))
                return new SchemaType.Text(readLiteral(value));

            JsonObject values = value.getAsJsonObject("values");
            if (!values.has("registry") || values.has("definition") || values.has("path"))
                return new SchemaType.Text(null);

            return new SchemaType.Text(readLiteral(values.getAsJsonObject("registry")), values.has("tags")
                ? SchemaType.Tags.valueOf(readLiteral(values.getAsJsonObject("tags")).toUpperCase(Locale.ROOT))
                : SchemaType.Tags.NONE);
        }

        return new SchemaType.Text(null);
    }

    private static @Nullable String readString(JsonObject json, String name) {
        return json.has(name) ? json.get(name).getAsString() : null;
    }

    private static SchemaVariant readVariant(JsonObject json) {
        return new SchemaVariant(readType(json), readVersions(json));
    }

    private static SchemaType readNumeric(JsonObject json, boolean whole) {
        if (!json.has("valueRange"))
            return new SchemaType.Numeric(whole, null, null);

        JsonObject range = json.getAsJsonObject("valueRange");
        return new SchemaType.Numeric(whole, readDouble(range, "min"), readDouble(range, "max"));
    }

    private static @Nullable Double readDouble(JsonObject json, String name) {
        return json.has(name) ? json.get(name).getAsDouble() : null;
    }

    private static DispatchKey readDispatchKey(JsonObject json) {
        if (json.get("kind").getAsString().equals("static"))
            return new DispatchKey.Fixed(json.get("value").getAsString());

        List<String> path = new ArrayList<>();
        for (JsonElement step : json.getAsJsonArray("accessor")) {
            path.add(step.isJsonObject()
                ? "%" + step.getAsJsonObject().get("keyword").getAsString()
                : step.getAsString());
        }

        return new DispatchKey.Lookup(path);
    }
}
