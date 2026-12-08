package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Answers questions about the schemas for one release of Minecraft.
 */
public final class SchemaResolver {
    private final MinecraftSchemas schemas;
    private final String release;

    /**
     * Creates a resolver for a release.
     *
     * @param schemas schemas to look in
     * @param release ID of a release, or of a preview to treat as its release
     */
    public SchemaResolver(MinecraftSchemas schemas, String release) {
        this.schemas = schemas;
        this.release = release;
    }

    /**
     * Lists the properties that an object can have. If the object can take several forms, this includes the properties
     * of
     * each of them, so a name can occur more than once.
     *
     * @param type type of the object
     * @param json the object as written so far, which can decide what else it can contain
     * @return properties in the order of the schema, or an empty list if none are known
     * @throws IllegalArgumentException if the schema limits a part to some releases and the ID of this resolver's
     *             release
     *             does not start with a release number
     */
    public List<SchemaMember.Field> fields(SchemaType type, JsonObject json) {
        List<SchemaMember.Field> fields = new ArrayList<>();
        collectFields(type, json, fields);
        return fields;
    }

    private void collectFields(SchemaType type, JsonObject json, List<SchemaMember.Field> fields) {
        switch (type) {
            case SchemaType.Struct struct -> {
                for (SchemaMember member : struct.members()) {
                    collectMember(member, json, fields);
                }
            }

            case SchemaType.Reference reference -> collectVariant(schemas.types().get(reference.path()), json, fields);
            case SchemaType.Dispatch dispatch -> collectVariant(findDispatched(dispatch, json), json, fields);
            case SchemaType.Union union -> {
                for (SchemaVariant variant : union.variants()) {
                    collectVariant(variant, json, fields);
                }
            }

            case SchemaType.Concrete concrete -> {
                SchemaType.Template template = findTemplate(concrete.template(), json);
                if (template != null) {
                    collectFields(fillIn(template, concrete.arguments()), json, fields);
                }
            }

            default -> {
            }
        }
    }

    private void collectMember(SchemaMember member, JsonObject json, List<SchemaMember.Field> fields) {
        switch (member) {
            case SchemaMember.Field field -> {
                if (field.versions().contains(release)) {
                    fields.add(field);
                }
            }

            case SchemaMember.Spread spread -> {
                if (spread.versions().contains(release)) {
                    collectFields(spread.type(), json, fields);
                }
            }

            case SchemaMember.MapEntry _ -> {
            }
        }
    }

    private void collectVariant(
        @Nullable SchemaVariant variant,
        JsonObject json,
        List<SchemaMember.Field> fields
    ) {
        if (variant != null && variant.versions().contains(release)) {
            collectFields(variant.type(), json, fields);
        }
    }

    private @Nullable SchemaVariant findDispatched(SchemaType.Dispatch dispatch, JsonObject json) {
        Map<String, SchemaVariant> table = schemas.dispatchers().get(dispatch.registry());
        if (table == null)
            return null;

        String key = switch (dispatch.key()) {
            case DispatchKey.Fixed fixed -> fixed.name();
            case DispatchKey.Lookup lookup -> findValue(lookup.path(), json);
        };

        if (key == null)
            return table.get("%none");

        SchemaVariant target = table.get(key);
        return target == null ? table.get("%unknown") : target;
    }

    private static @Nullable String findValue(List<String> path, JsonObject json) {
        JsonElement current = json;
        for (String step : path) {
            if (!(current instanceof JsonObject object))
                return null;

            current = object.get(step);
        }

        if (!(current instanceof JsonPrimitive primitive) || !primitive.isString())
            return null;

        String value = primitive.getAsString();
        return value.startsWith("minecraft:") ? value.substring("minecraft:".length()) : value;
    }

    private SchemaType.@Nullable Template findTemplate(SchemaType type, JsonObject json) {
        SchemaVariant target = switch (type) {
            case SchemaType.Reference reference -> schemas.types().get(reference.path());
            case SchemaType.Dispatch dispatch -> findDispatched(dispatch, json);
            default -> null;
        };

        if (target == null || !target.versions().contains(release))
            return null;

        return target.type() instanceof SchemaType.Template template ? template : null;
    }

    private static SchemaType fillIn(SchemaType.Template template, List<SchemaType> arguments) {
        Map<String, SchemaType> values = new HashMap<>();
        for (int i = 0; i < Math.min(template.parameters().size(), arguments.size()); i++) {
            values.put(template.parameters().get(i), arguments.get(i));
        }

        return replace(template.body(), values);
    }

    private static SchemaType replace(SchemaType type, Map<String, SchemaType> values) {
        return switch (type) {
            case SchemaType.Reference reference -> values.getOrDefault(reference.path(), reference);
            case SchemaType.ListOf list -> new SchemaType.ListOf(replace(list.item(), values));
            case SchemaType.Struct struct -> new SchemaType.Struct(struct.members().stream()
                .map(member -> replaceMember(member, values)).toList());
            case SchemaType.Union union -> new SchemaType.Union(union.variants().stream()
                .map(variant -> new SchemaVariant(replace(variant.type(), values), variant.versions())).toList());
            case SchemaType.Concrete concrete -> new SchemaType.Concrete(replace(concrete.template(), values),
                concrete.arguments().stream().map(argument -> replace(argument, values)).toList());
            default -> type;
        };
    }

    private static SchemaMember replaceMember(SchemaMember member, Map<String, SchemaType> values) {
        return switch (member) {
            case SchemaMember.Field field -> new SchemaMember.Field(field.key(), replace(field.type(), values),
                field.optional(), field.docs(), field.versions());
            case SchemaMember.Spread spread ->
                new SchemaMember.Spread(replace(spread.type(), values), spread.versions());
            case SchemaMember.MapEntry entry -> new SchemaMember.MapEntry(replace(entry.key(), values),
                replace(entry.value(), values), entry.versions());
        };
    }
}
