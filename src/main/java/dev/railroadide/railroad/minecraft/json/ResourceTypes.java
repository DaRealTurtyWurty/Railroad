package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.minecraft.MinecraftReleases;

import java.io.File;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Finds out what kind of Minecraft resource a file is from its location.
 */
public final class ResourceTypes {
    private static final String TABLE = "minecraft:resource";
    private static final String TAG_TYPE = "::java::data::tag::Tag";
    private static final String TAG_FOLDER = "data/tags/";

    private ResourceTypes() {
    }

    /**
     * Finds the type of a JSON file in a data pack or resource pack, such as a recipe in
     * {@code data/mymod/recipe/sword.json}.
     *
     * @param schemas schemas to look in
     * @param release ID of a release, or of a preview to treat as its release
     * @param file path of the file, which does not need to exist
     * @return type of the whole file, or an empty optional if it is not a known resource in that release
     * @throws IllegalArgumentException if the release ID does not start with a release number and is needed to find the
     *             type
     */
    public static Optional<SchemaType> find(MinecraftSchemas schemas, String release, Path file) {
        if (!file.toString().endsWith(".json"))
            return Optional.empty();

        Map<String, SchemaVariant> types = schemas.dispatchers().getOrDefault(TABLE, Map.of());
        for (int pack = file.getNameCount() - 3; pack >= 0; pack--) {
            Path insideNamespace = file.subpath(pack + 2, file.getNameCount());
            String location = file.getName(pack) + "/" + insideNamespace.toString().replace(File.separatorChar, '/');
            if (location.startsWith(TAG_FOLDER) && schemas.types().containsKey(TAG_TYPE))
                return tagType(location.substring(TAG_FOLDER.length()), release);

            Optional<String> type = types.keySet().stream()
                .filter(name -> types.get(name).versions().contains(release))
                .filter(name -> matches(location, locationOf(name, release)))
                .max(Comparator.comparingInt(name -> locationOf(name, release).length()));
            if (type.isPresent())
                return Optional.of(new SchemaType.Dispatch(TABLE, new DispatchKey.Fixed(type.get())));
        }

        return Optional.empty();
    }

    /**
     * Gets the name of a type from {@link #find}.
     *
     * @param type type of a whole file
     * @return name such as {@code recipe}, {@code worldgen/biome} or {@code tag/item}, or an empty optional if it is
     *         not the type of a resource
     */
    public static Optional<String> nameOf(SchemaType type) {
        return switch (type) {
            case SchemaType.Dispatch(String registry, DispatchKey.Fixed(String name)) when registry.equals(TABLE) ->
                Optional.of(name);
            case SchemaType.Concrete(SchemaType.Reference(String path), List<SchemaType> arguments) when path
                .equals(TAG_TYPE) && arguments.getFirst() instanceof SchemaType.Text text ->
                Optional.of("tag/" + text.registry());
            default -> Optional.empty();
        };
    }

    private static Optional<SchemaType> tagType(String location, String release) {
        String[] folders = location.split("/");
        if (folders.length < 2)
            return Optional.empty();

        String registry = folders[0].equals("worldgen") && folders.length > 2
            ? folders[0] + "/" + folders[1]
            : folders[0];
        if (MinecraftReleases.compare(release, "1.21") < 0) {
            registry = switch (registry) {
                case "blocks", "entity_types", "fluids", "functions", "game_events", "items" ->
                    registry.substring(0, registry.length() - 1);
                default -> registry;
            };
        }

        return Optional.of(new SchemaType.Concrete(new SchemaType.Reference(TAG_TYPE),
            List.of(new SchemaType.Text(registry, SchemaType.Tags.ALLOWED))));
    }

    private static boolean matches(String location, String expected) {
        return expected.endsWith("/") ? location.startsWith(expected) : location.equals(expected);
    }

    private static String locationOf(String type, String release) {
        return switch (type) {
            case "advancement", "item_modifier", "loot_table", "predicate", "recipe" ->
                MinecraftReleases.compare(release, "1.21") < 0 ? "data/" + type + "s/" : "data/" + type + "/";
            case "atlas" -> "assets/atlases/";
            case "block_definition" -> "assets/blockstates/";
            case "equipment" ->
                MinecraftReleases.compare(release, "1.21.4") < 0 ? "assets/models/equipment/" : "assets/equipment/";
            case "item_definition" -> "assets/items/";
            case "model" -> "assets/models/";
            case "particle" -> "assets/particles/";
            case "post_effect" ->
                MinecraftReleases.compare(release, "1.21.2") < 0 ? "assets/shaders/post/" : "assets/post_effect/";
            case "shader" -> "assets/shaders/";
            case "font", "lang", "waypoint_style" -> "assets/" + type + "/";
            case "gpu_warnlist", "lang/deprecated", "regional_compliancies", "sounds" -> "assets/" + type + ".json";
            default -> "data/" + type + "/";
        };
    }
}
