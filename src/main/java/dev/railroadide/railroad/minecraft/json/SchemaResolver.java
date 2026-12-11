package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * Answers questions about the schemas for one release of Minecraft.
 */
public final class SchemaResolver {
    private static final DispatchKey EVERY_ENTRY = new DispatchKey.Fixed("%fallback");
    private static final Set<String> PACK_REGISTRIES = Set.of("structure", "texture");

    private final MinecraftSchemas schemas;
    private final Map<String, Set<String>> registries;
    private final String release;

    /**
     * Creates a resolver for a release whose IDs are not known.
     *
     * @param schemas schemas to look in
     * @param release ID of a release, or of a preview to treat as its release
     */
    public SchemaResolver(MinecraftSchemas schemas, String release) {
        this(schemas, Map.of(), release);
    }

    /**
     * Creates a resolver for a release.
     *
     * @param schemas schemas to look in
     * @param registries IDs in each registry of the release, without their {@code minecraft} namespace
     * @param release ID of a release, or of a preview to treat as its release
     */
    public SchemaResolver(MinecraftSchemas schemas, Map<String, Set<String>> registries, String release) {
        this.schemas = schemas;
        this.registries = registries;
        this.release = release;
    }

    /**
     * Returns the Minecraft release ID used to resolve this file's schema.
     */
    public String release() {
        return release;
    }

    /**
     * Lists the named properties that an object can have. If the object can take several forms, this includes the
     * properties of each of them, so a name can occur more than once.
     *
     * @param rootType type of the whole document
     * @param path nodes from the root of the document to the object, which can decide what else it can contain
     * @return properties in the order of the schema, or an empty list if none are known or the path does not end at an
     *         object
     * @throws IllegalArgumentException if a part of the schema is limited to some releases and the ID given to this
     *             resolver does not start with a release number
     */
    public List<SchemaMember.Field> fields(SchemaType rootType, List<JsonNode> path) {
        List<SchemaMember.Field> fields = new ArrayList<>();
        for (SchemaMember member : members(typeAt(rootType, path), path)) {
            if (member instanceof SchemaMember.Field field) {
                fields.add(field);
            }
        }

        return fields;
    }

    /**
     * Finds the type of a node in a document. For the name of a property, this is the type of the names that the author
     * can choose, which does not include the properties listed by {@link #fields}.
     *
     * @param rootType type of the whole document
     * @param path nodes from the root of the document to the node, such as from {@link JsonNode#pathTo}
     * @return the root type if the path has no more than one node, otherwise a union of every form the node can take,
     *         which is empty if none are known
     * @throws IllegalArgumentException if a part of the schema is limited to some releases and the ID given to this
     *             resolver does not start with a release number
     */
    public SchemaType typeAt(SchemaType rootType, List<JsonNode> path) {
        SchemaType type = rootType;
        for (int length = 2; length <= path.size(); length++) {
            type = childType(type, path.subList(0, length));
        }

        return type;
    }

    /**
     * Lists the forms that a node can take, with everything that they refer to looked up.
     *
     * @param rootType type of the whole document
     * @param path nodes from the root of the document to the node
     * @return types other than references, dispatches, unions and filled in templates, or an empty list if none are
     *         known
     * @throws IllegalArgumentException if a part of the schema is limited to some releases and the ID given to this
     *             resolver does not start with a release number
     */
    public List<SchemaType> formsAt(SchemaType rootType, List<JsonNode> path) {
        return forms(typeAt(rootType, path), new Position(path, nameOf(path)));
    }

    /**
     * Lists the known strings that a node can be. These are the fixed values in the schema, the IDs and tags that fit,
     * and the IDs of the types if the node decides what the rest of its object contains, such as the type of a recipe.
     * For the name of a property, these are the names that the author can choose, which does not include the properties
     * listed by {@link #fields}.
     *
     * @param rootType type of the whole document
     * @param path nodes from the root of the document to the node
     * @return strings, which can repeat and do not have to be the only ones allowed, or an empty list if none are known
     * @throws IllegalArgumentException if a part of the schema is limited to some releases and the ID given to this
     *             resolver does not start with a release number
     */
    public List<String> choices(SchemaType rootType, List<JsonNode> path) {
        List<String> choices = new ArrayList<>();
        for (SchemaType form : formsAt(rootType, path)) {
            if (form instanceof SchemaType.Literal literal && literal.value().isString()) {
                choices.add(literal.value().getAsString());
            } else if (form instanceof SchemaType.Text text && text.registry() != null) {
                choices.addAll(registryIds(text));
                choices.addAll(typeIds(rootType, path));
            }
        }

        return choices;
    }

    private List<String> registryIds(SchemaType.Text text) {
        List<String> ids = new ArrayList<>();
        if (text.tags() == SchemaType.Tags.NONE || text.tags() == SchemaType.Tags.ALLOWED) {
            registries.getOrDefault(text.registry(), Set.of()).forEach(id -> ids.add("minecraft:" + id));
        }

        if (text.tags() != SchemaType.Tags.NONE) {
            String prefix = text.tags() == SchemaType.Tags.IMPLICIT ? "minecraft:" : "#minecraft:";
            registries.getOrDefault("tag/" + text.registry(), Set.of()).forEach(id -> ids.add(prefix + id));
        }

        return ids;
    }

    /**
     * Checks whether a registry lacks a vanilla ID. This only knows the registries that are part of the game's code,
     * because data packs and resource packs can add IDs to the others.
     *
     * @param registry name of a registry, such as {@code item}
     * @param id ID to look for, with or without a namespace
     * @return whether the ID has the {@code minecraft} namespace or none, and is not in the registry
     */
    public boolean isMissingId(String registry, String id) {
        Set<String> ids = registries.get(registry);
        String name = withoutNamespace(id);
        return ids != null && !ids.isEmpty() && !name.contains(":") && !ids.contains(name)
            && !PACK_REGISTRIES.contains(registry)
            && !schemas.dispatchers().getOrDefault("minecraft:resource", Map.of()).containsKey(registry);
    }

    /**
     * Finds the properties of an object that the schema does not have. If the object can have names that the schema
     * does not list, such as when its type is not known, this does not report any.
     *
     * @param rootType type of the whole document
     * @param path nodes from the root of the document to the object
     * @return unknown properties in the order of the document, or an empty list if the path does not end at an object
     * @throws IllegalArgumentException if a part of the schema is limited to some releases and the ID given to this
     *             resolver does not start with a release number
     */
    public List<JsonNode.Property> unknownProperties(SchemaType rootType, List<JsonNode> path) {
        if (path.isEmpty() || !(path.getLast() instanceof JsonNode.ObjectNode object)
            || acceptsAnyName(typeAt(rootType, path), new Position(path, nameOf(path))))
            return List.of();

        Set<String> names = new HashSet<>();
        for (SchemaMember.Field field : fields(rootType, path)) {
            names.add(field.key());
        }

        return object.properties().stream().filter(property -> !names.contains(property.key().value())).toList();
    }

    /**
     * Finds the required properties that an object does not have. If the object can take several forms, these are only
     * the ones that all of them require.
     *
     * @param rootType type of the whole document
     * @param path nodes from the root of the document to the object
     * @return names in the order of the schema, or an empty list if the path does not end at an object
     * @throws IllegalArgumentException if a part of the schema is limited to some releases and the ID given to this
     *             resolver does not start with a release number
     */
    public List<String> missingProperties(SchemaType rootType, List<JsonNode> path) {
        if (path.isEmpty() || !(path.getLast() instanceof JsonNode.ObjectNode object))
            return List.of();

        Set<String> present = new HashSet<>();
        for (JsonNode.Property property : object.properties()) {
            present.add(property.key().value());
        }

        return requiredNames(typeAt(rootType, path), new Position(path, nameOf(path))).stream()
            .filter(name -> !present.contains(name)).toList();
    }

    private Set<String> requiredNames(SchemaType type, Position position) {
        Set<String> shared = null;
        for (SchemaType form : forms(type, position)) {
            if (form instanceof SchemaType.Any)
                return Set.of();

            if (form instanceof SchemaType.Struct(List<SchemaMember> members)) {
                Set<String> names = requiredNames(members, position);
                if (shared == null) {
                    shared = names;
                } else {
                    shared.retainAll(names);
                }
            }
        }

        return shared == null ? Set.of() : shared;
    }

    private Set<String> requiredNames(List<SchemaMember> members, Position position) {
        Set<String> names = new LinkedHashSet<>();
        for (SchemaMember member : members) {
            if (member instanceof SchemaMember.Field field && !field.optional() && field.versions().contains(release)) {
                names.add(field.key());
            } else if (member instanceof SchemaMember.Spread spread && spread.versions().contains(release)) {
                names.addAll(requiredNames(spread.type(), position));
            }
        }

        return names;
    }

    private boolean acceptsAnyName(SchemaType type, Position position) {
        boolean hasNames = false;
        for (SchemaType form : forms(type, position)) {
            if (form instanceof SchemaType.Any)
                return true;

            if (form instanceof SchemaType.Struct(List<SchemaMember> members)) {
                if (members.isEmpty() || members.stream().anyMatch(member -> addsAnyName(member, position)))
                    return true;

                hasNames = true;
            }
        }

        return !hasNames;
    }

    private boolean addsAnyName(SchemaMember member, Position position) {
        return switch (member) {
            case SchemaMember.Field _ -> false;
            case SchemaMember.MapEntry entry -> entry.versions().contains(release);
            case SchemaMember.Spread spread ->
                spread.versions().contains(release) && acceptsAnyName(spread.type(), position);
        };
    }

    private List<String> typeIds(SchemaType rootType, List<JsonNode> path) {
        String name = nameOf(path);
        if (name == null)
            return List.of();

        List<JsonNode> objectPath = path.subList(0, path.size() - 1);
        var typeKey = new DispatchKey.Lookup(List.of(name));
        List<String> ids = new ArrayList<>();
        for (SchemaType form : forms(typeAt(rootType, objectPath), new Position(objectPath, nameOf(objectPath)))) {
            if (!(form instanceof SchemaType.Struct(List<SchemaMember> members)))
                continue;

            for (SchemaMember member : members) {
                SchemaType type = switch (member) {
                    case SchemaMember.Spread spread when spread.versions().contains(release) -> spread.type();
                    case SchemaMember.Field field when field.versions().contains(release) -> field.type();
                    default -> null;
                };

                if (type instanceof SchemaType.Dispatch(String registry, DispatchKey key) && key.equals(typeKey)) {
                    ids.addAll(idsIn(registry));
                }
            }
        }

        return ids;
    }

    private List<String> idsIn(String registry) {
        List<String> ids = new ArrayList<>();
        schemas.dispatchers().getOrDefault(registry, Map.of()).forEach((key, variant) -> {
            if (!key.startsWith("%") && variant.versions().contains(release)) {
                ids.add("minecraft:" + key);
            }
        });

        return ids;
    }

    private SchemaType childType(SchemaType type, List<JsonNode> path) {
        List<JsonNode> parentPath = path.subList(0, path.size() - 1);
        String name = nameOf(path);
        List<SchemaType> types = switch (parentPath.getLast()) {
            case JsonNode.ObjectNode _ when name == null -> nameTypes(type, parentPath);
            case JsonNode.ObjectNode _ -> valueTypes(type, parentPath, name);
            case JsonNode.ArrayNode _ -> itemTypes(type, parentPath);
            case JsonNode.StringNode _,JsonNode.WordNode _ -> List.of();
        };

        var position = new Position(parentPath, name);
        return new SchemaType.Union(types.stream()
            .flatMap(childType -> forms(childType, position).stream())
            .map(form -> new SchemaVariant(form, SchemaVersionRange.ALL)).toList());
    }

    private List<SchemaType> nameTypes(SchemaType type, List<JsonNode> path) {
        List<SchemaType> types = new ArrayList<>();
        for (SchemaMember member : members(type, path)) {
            if (member instanceof SchemaMember.MapEntry entry) {
                types.add(entry.key());
            }
        }

        return types;
    }

    private List<SchemaType> valueTypes(SchemaType type, List<JsonNode> path, String name) {
        List<SchemaType> named = new ArrayList<>();
        List<SchemaType> chosen = new ArrayList<>();
        for (SchemaMember member : members(type, path)) {
            if (member instanceof SchemaMember.Field field && field.key().equals(name)) {
                named.add(field.type());
            } else if (member instanceof SchemaMember.MapEntry entry) {
                chosen.add(entry.value());
            }
        }

        return named.isEmpty() ? chosen : named;
    }

    private List<SchemaType> itemTypes(SchemaType type, List<JsonNode> path) {
        List<SchemaType> types = new ArrayList<>();
        for (SchemaType form : forms(type, new Position(path, nameOf(path)))) {
            if (form instanceof SchemaType.ListOf(SchemaType item)) {
                types.add(item);
            }
        }

        return types;
    }

    private List<SchemaMember> members(SchemaType type, List<JsonNode> path) {
        List<SchemaMember> members = new ArrayList<>();
        if (!path.isEmpty() && path.getLast() instanceof JsonNode.ObjectNode) {
            collectMembers(type, new Position(path, nameOf(path)), members);
        }

        return members;
    }

    private void collectMembers(SchemaType type, Position position, List<SchemaMember> members) {
        for (SchemaType form : forms(type, position)) {
            if (form instanceof SchemaType.Struct(List<SchemaMember> members1)) {
                for (SchemaMember member : members1) {
                    collectMember(member, position, members);
                }
            }
        }
    }

    private void collectMember(SchemaMember member, Position position, List<SchemaMember> members) {
        switch (member) {
            case SchemaMember.Field field -> {
                if (field.versions().contains(release)) {
                    members.add(field);
                }
            }

            case SchemaMember.MapEntry entry -> {
                if (entry.versions().contains(release)) {
                    members.add(entry);
                }
            }

            case SchemaMember.Spread spread -> {
                if (spread.versions().contains(release)) {
                    collectMembers(spread.type(), position, members);
                }
            }
        }
    }

    private List<SchemaType> forms(SchemaType type, Position position) {
        List<SchemaType> forms = new ArrayList<>();
        collectForms(type, position, forms);
        return forms;
    }

    private void collectForms(SchemaType type, Position position, List<SchemaType> forms) {
        switch (type) {
            case SchemaType.Reference _,SchemaType.Dispatch _,SchemaType.Union _ -> {
                for (SchemaType target : targets(type, position)) {
                    collectForms(target, position, forms);
                }
            }

            case SchemaType.Concrete concrete -> {
                for (SchemaType target : targets(concrete.template(), position)) {
                    collectForms(target instanceof SchemaType.Template template
                        ? fillIn(template, concrete.arguments())
                        : target, position, forms);
                }
            }

            default -> forms.add(type);
        }
    }

    private List<SchemaType> targets(SchemaType type, Position position) {
        Collection<SchemaVariant> variants = switch (type) {
            case SchemaType.Reference reference -> {
                SchemaVariant target = schemas.types().get(reference.path());
                yield target == null ? List.of() : List.of(target);
            }

            case SchemaType.Dispatch dispatch -> findDispatched(dispatch, position);
            case SchemaType.Union union -> union.variants();
            default -> List.of();
        };

        return variants.stream().filter(variant -> variant.versions().contains(release))
            .map(SchemaVariant::type).toList();
    }

    private Collection<SchemaVariant> findDispatched(SchemaType.Dispatch dispatch, Position position) {
        Map<String, SchemaVariant> table = schemas.dispatchers().getOrDefault(dispatch.registry(), Map.of());
        if (dispatch.key().equals(EVERY_ENTRY))
            return table.values();

        String key = switch (dispatch.key()) {
            case DispatchKey.Fixed fixed -> fixed.name();
            case DispatchKey.Lookup lookup -> findValue(lookup.path(), position);
        };

        SchemaVariant target = table.get(key == null ? "%none" : key);
        if (target == null) {
            target = table.get("%unknown");
        }

        return target == null ? List.of() : List.of(target);
    }

    private static @Nullable String findValue(List<String> steps, Position position) {
        List<JsonNode> path = new ArrayList<>(position.path());
        String name = position.name();
        for (String step : steps) {
            if (step.equals("%key"))
                return name == null ? null : withoutNamespace(name);

            if (path.isEmpty())
                return null;

            if (step.equals("%parent")) {
                name = nameOf(path);
                path.removeLast();
            } else {
                JsonNode value = path.getLast() instanceof JsonNode.ObjectNode object ? object.get(step) : null;
                if (value == null)
                    return null;

                path.add(value);
            }
        }

        return !path.isEmpty() && path.getLast() instanceof JsonNode.StringNode string
            ? withoutNamespace(string.value())
            : null;
    }

    private static String withoutNamespace(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    private static @Nullable String nameOf(List<JsonNode> path) {
        return path.size() > 1 && path.get(path.size() - 2) instanceof JsonNode.ObjectNode parent
            ? parent.keyOf(path.getLast())
            : null;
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

    /**
     * Where a dispatch starts to look for its key.
     *
     * @param path nodes from the root of the document to the one whose properties are read first
     * @param name name of the property that the dispatched value belongs to, or null if it does not belong to one
     */
    private record Position(List<JsonNode> path, @Nullable String name) {
    }
}
