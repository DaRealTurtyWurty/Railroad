package dev.railroadide.railroad.minecraft.json;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ResourceTypesTest {
    private static final MinecraftSchemas SCHEMAS = schemas();

    @Test
    public void findsDataFilesInTheFolderOfTheirType() {
        assertEquals("recipe", find("26.1", "data/mymod/recipe/sword.json"));
        assertEquals("recipe", find("26.1", "data/mymod/recipe/tools/copper/sword.json"));
        assertEquals("worldgen/biome", find("26.1", "data/mymod/worldgen/biome/swamp.json"));
        assertEquals("future_type", find("26.1", "data/mymod/future_type/thing.json"));
    }

    @Test
    public void usesPluralFoldersBefore121() {
        for (String type : List.of("advancement", "item_modifier", "loot_table", "predicate", "recipe")) {
            String singular = "data/mymod/" + type + "/a.json";
            String plural = "data/mymod/" + type + "s/a.json";

            assertEquals(type, find("1.20.6", plural));
            assertNull(find("1.20.6", singular), type);
            assertEquals(type, find("1.21", singular));
            assertNull(find("1.21", plural), type);
        }
    }

    @Test
    public void findsAssetsInFoldersWithOtherNames() {
        assertEquals("atlas", find("26.1", "assets/mymod/atlases/blocks.json"));
        assertEquals("block_definition", find("26.1", "assets/mymod/blockstates/lamp.json"));
        assertEquals("font", find("26.1", "assets/mymod/font/default.json"));
        assertEquals("item_definition", find("26.1", "assets/mymod/items/sword.json"));
        assertEquals("lang", find("26.1", "assets/mymod/lang/en_us.json"));
        assertEquals("model", find("26.1", "assets/mymod/models/item/sword.json"));
        assertEquals("particle", find("26.1", "assets/mymod/particles/spark.json"));
        assertEquals("shader", find("26.1", "assets/mymod/shaders/core/glow.json"));
        assertEquals("waypoint_style", find("26.1", "assets/mymod/waypoint_style/star.json"));
    }

    @Test
    public void followsAssetsThatMoved() {
        assertEquals("equipment", find("1.21.3", "assets/mymod/models/equipment/copper.json"));
        assertEquals("model", find("1.21.4", "assets/mymod/models/equipment/copper.json"));
        assertEquals("equipment", find("1.21.4", "assets/mymod/equipment/copper.json"));
        assertEquals("post_effect", find("1.21.1", "assets/mymod/shaders/post/blur.json"));
        assertEquals("post_effect", find("1.21.2", "assets/mymod/post_effect/blur.json"));
    }

    @Test
    public void findsFilesWithAFixedName() {
        assertEquals("sounds", find("26.1", "assets/mymod/sounds.json"));
        assertEquals("lang/deprecated", find("26.1", "assets/mymod/lang/deprecated.json"));
        assertNull(find("26.1", "assets/mymod/other.json"));
        assertNull(find("26.1", "assets/mymod/sounds/sounds.json"));
    }

    @Test
    public void leavesOutTypesTheReleaseDoesNotHave() {
        assertEquals("model", find("1.21.1", "assets/mymod/models/equipment/copper.json"));
        assertNull(find("1.21.3", "assets/mymod/items/sword.json"));
    }

    @Test
    public void findsThePackAnywhereInThePath() {
        String file = "src/main/resources/data/mymod/recipe/sword.json";

        assertEquals("recipe", find("26.1", file));
        assertEquals("recipe", find("26.1", Path.of(file).toAbsolutePath().toString()));
        assertEquals("recipe", find("26.1", "/data/assets/projects/" + file));
        assertEquals("recipe", find("26.1", "data/data/recipe/sword.json"));
        assertEquals("recipe", find("26.1", "data/mymod/recipe/data/sword.json"));
    }

    @Test
    public void findsNothingForOtherFiles() {
        for (String file : List.of("package.json", "data/recipe.json", "data/mymod/recipe.json",
            "src/main/resources/fabric.mod.json", "data/mymod/recipe/sword.txt", "data/mymod/recipe_notes/sword.json",
            "assets/mymod/recipe/sword.json", "data/mymod/models/sword.json", "data/mymod/tags/item/swords.json")) {
            assertNull(find("26.1", file), file);
        }
    }

    @Test
    public void findsNothingWithoutATable() {
        assertTrue(ResourceTypes.find(new MinecraftSchemas(Map.of(), Map.of()), "26.1",
            Path.of("data/mymod/recipe/sword.json")).isEmpty());
    }

    private static @Nullable String find(String release, String file) {
        return ResourceTypes.find(SCHEMAS, release, Path.of(file)).map(type -> {
            SchemaType.Dispatch dispatch = assertInstanceOf(SchemaType.Dispatch.class, type);
            assertEquals("minecraft:resource", dispatch.registry());
            return assertInstanceOf(DispatchKey.Fixed.class, dispatch.key()).name();
        }).orElse(null);
    }

    private static MinecraftSchemas schemas() {
        Map<String, SchemaVariant> types = new HashMap<>();
        for (String type : List.of("advancement", "atlas", "block_definition", "font", "future_type", "item_modifier",
            "lang", "lang/deprecated", "loot_table", "model", "particle", "post_effect", "predicate", "recipe",
            "shader", "sounds", "waypoint_style", "worldgen/biome")) {
            types.put(type, new SchemaVariant(new SchemaType.Any(), SchemaVersionRange.ALL));
        }

        types.put("equipment", new SchemaVariant(new SchemaType.Any(), new SchemaVersionRange("1.21.2", null)));
        types.put("item_definition", new SchemaVariant(new SchemaType.Any(), new SchemaVersionRange("1.21.4", null)));
        return new MinecraftSchemas(Map.of(), Map.of("minecraft:resource", types));
    }
}
