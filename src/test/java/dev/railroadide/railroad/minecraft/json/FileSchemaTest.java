package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class FileSchemaTest {
    private static final Path RECIPE = Path.of("src/main/resources/data/mymod/recipe/sword.json");
    private static final Path OLD_RECIPE = Path.of("src/main/resources/data/mymod/recipes/sword.json");
    private static final MinecraftSchemas SCHEMAS = new MinecraftSchemas(Map.of(),
        Map.of("minecraft:resource", Map.of("recipe", new SchemaVariant(
            new SchemaType.Struct(List.of(
                field("type", SchemaVersionRange.ALL),
                field("result", new SchemaVersionRange(null, "1.21")),
                field("output", new SchemaVersionRange("1.21", "26.1")),
                field("outputs", new SchemaVersionRange("26.1", null)))),
            SchemaVersionRange.ALL))));

    @Test
    public void usesTheVersionForTheFolderAndTheFields() {
        assertEquals(List.of("type", "result"), fields("1.20.1", OLD_RECIPE));
        assertEquals(List.of("type", "output"), fields("1.21.5", RECIPE));
        assertEquals(List.of("type", "outputs"), fields("26.1", RECIPE));
    }

    @Test
    public void treatsPreviewsAsTheirRelease() {
        assertEquals(List.of("type", "output"), fields("1.21-pre1", RECIPE));
        assertEquals(List.of("type", "outputs"), fields("26.1-snapshot-1", RECIPE));
    }

    @Test
    public void startsWithTheOldestReleaseOfTheSchemas() {
        assertEquals(List.of("type", "result"), fields("1.16", OLD_RECIPE));
    }

    @Test
    public void doesNotRequestSchemasForUnsupportedVersions() {
        for (String version : List.of("1.15.2", "1.7.10", "25w09a", "20w14infinite", "b1.7.3", "${minecraft_version}",
            "")) {
            assertEquals(Optional.empty(),
                FileSchema.find(version, () -> fail("Requested schemas for " + version),
                    () -> fail("Requested IDs for " + version), OLD_RECIPE));
        }
    }

    @Test
    public void findsNothingBeforeTheSchemasAreLoaded() {
        assertEquals(Optional.empty(), FileSchema.find("26.1", Optional::empty, Map::of, RECIPE));
    }

    @Test
    public void findsNothingForOtherFiles() {
        for (Path file : List.of(OLD_RECIPE, Path.of("package.json"), Path.of("src/main/resources/fabric.mod.json"))) {
            assertEquals(Optional.empty(), FileSchema.find("26.1", () -> Optional.of(SCHEMAS), Map::of, file));
        }
    }

    @Test
    public void namesTheResourceType() {
        assertEquals(Optional.of("recipe"),
            FileSchema.find("26.1", () -> Optional.of(SCHEMAS), Map::of, RECIPE).orElseThrow().resourceType());
    }

    private static List<String> fields(String version, Path file) {
        FileSchema schema = FileSchema.find(version, () -> Optional.of(SCHEMAS), Map::of, file).orElseThrow();
        JsonNode root = JsonTreeParser.parse("{}");
        assertNotNull(root);
        return schema.resolver().fields(schema.rootType(), List.of(root)).stream()
            .map(SchemaMember.Field::key).toList();
    }

    private static SchemaMember field(String key, SchemaVersionRange versions) {
        return new SchemaMember.Field(key, new SchemaType.Any(), false, null, versions);
    }
}
