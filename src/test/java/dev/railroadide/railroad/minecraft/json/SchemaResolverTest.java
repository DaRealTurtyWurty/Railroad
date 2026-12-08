package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SchemaResolverTest {
    private static final SchemaType RECIPE = new SchemaType.Reference("Recipe");
    private static final String TRANSMUTE = """
        {"type": "minecraft:crafting_transmute"}
        """;

    private static final MinecraftSchemas SCHEMAS = new MinecraftSchemas(
        Map.of(
            "Recipe", always(struct(
                field("type", SchemaVersionRange.ALL),
                spread(lookup("recipe_serializer", "type"), SchemaVersionRange.ALL))),
            "BookInfo", always(struct(field("group", SchemaVersionRange.ALL))),
            "NotificationInfo", always(struct(field("show_notification", SchemaVersionRange.ALL))),
            "CraftingShaped", always(struct(
                spread(new SchemaType.Reference("NotificationInfo"), since("1.19.4")),
                spread(new SchemaType.Reference("BookInfo"), SchemaVersionRange.ALL),
                field("pattern", SchemaVersionRange.ALL))),
            "CraftingTransmute", always(struct(
                spread(new SchemaType.Reference("NotificationInfo"), since("26.1")),
                spread(new SchemaType.Reference("BookInfo"), SchemaVersionRange.ALL),
                field("input", SchemaVersionRange.ALL),
                field("material_count", since("26.1")))),
            "Removed", new SchemaVariant(struct(field("old", SchemaVersionRange.ALL)),
                new SchemaVersionRange(null, "1.17"))),
        Map.of(
            "recipe_serializer", Map.of(
                "crafting_shaped", always(new SchemaType.Reference("CraftingShaped")),
                "crafting_transmute",
                new SchemaVariant(new SchemaType.Reference("CraftingTransmute"), since("1.21.2"))),
            "display", Map.of(
                "%none", always(struct(field("background", SchemaVersionRange.ALL))),
                "%unknown", always(struct(field("hidden", SchemaVersionRange.ALL))))));

    @Test
    public void followsTheTypeWrittenInTheJson() {
        assertEquals(List.of("type", "group", "input"), fields("1.21.2", RECIPE, TRANSMUTE));
        assertEquals(List.of("type", "show_notification", "group", "pattern"), fields("1.21.2", RECIPE, """
            {"type": "minecraft:crafting_shaped"}
            """));
    }

    @Test
    public void acceptsTypesWithoutANamespace() {
        assertEquals(List.of("type", "group", "input"), fields("1.21.2", RECIPE, """
            {"type": "crafting_transmute"}
            """));
    }

    @Test
    public void leavesOutWhatTheReleaseDoesNotHave() {
        assertEquals(List.of("type"), fields("1.21.1", RECIPE, TRANSMUTE));
        assertEquals(List.of("type", "group", "input"), fields("1.21.11", RECIPE, TRANSMUTE));
        assertEquals(List.of("type", "show_notification", "group", "input", "material_count"),
            fields("26.1", RECIPE, TRANSMUTE));

        assertEquals(List.of("old"), fields("1.16.5", new SchemaType.Reference("Removed"), "{}"));
        assertEquals(List.of(), fields("1.17", new SchemaType.Reference("Removed"), "{}"));
    }

    @Test
    public void distinguishesMissingFromUnknownKeys() {
        SchemaType display = lookup("display", "parent");

        assertEquals(List.of("background"), fields("1.21.2", display, "{}"));
        assertEquals(List.of("hidden"), fields("1.21.2", display, """
            {"parent": "mymod:root"}
            """));
    }

    @Test
    public void followsFixedKeysAndNestedPaths() {
        assertEquals(List.of("show_notification", "group", "pattern"), fields("1.21.2",
            new SchemaType.Dispatch("recipe_serializer", new DispatchKey.Fixed("crafting_shaped")), "{}"));
        assertEquals(List.of("show_notification", "group", "pattern"), fields("1.21.2",
            lookup("recipe_serializer", "recipe", "type"), """
                {"recipe": {"type": "minecraft:crafting_shaped"}}
                """));
    }

    @Test
    public void followsTheUnionMembersOfTheRelease() {
        SchemaType pot = new SchemaType.Union(List.of(
            new SchemaVariant(struct(), new SchemaVersionRange(null, "26.1")),
            new SchemaVariant(struct(field("back", SchemaVersionRange.ALL)), since("26.1"))));

        assertEquals(List.of(), fields("1.21.11", pot, "{}"));
        assertEquals(List.of("back"), fields("26.1", pot, "{}"));
    }

    @Test
    public void keepsEveryFormOfAFieldInAUnion() {
        SchemaMember.Field flag = field("value", new SchemaType.Bool());
        SchemaMember.Field number = field("value", new SchemaType.Numeric(true, null, null));
        SchemaType union = new SchemaType.Union(List.of(always(struct(flag)), always(struct(number))));

        assertEquals(List.of(flag, number), new SchemaResolver(SCHEMAS, "1.21.2").fields(union, new JsonObject()));
    }

    @Test
    public void fillsInTemplates() {
        SchemaType count = new SchemaType.Numeric(true, 1.0, 8.0);
        SchemaType parameter = new SchemaType.Reference("T");
        var schemas = new MinecraftSchemas(Map.of("Bounds", always(new SchemaType.Template(List.of("T"),
            new SchemaType.Union(List.of(
                always(parameter),
                always(struct(field("min", parameter), field("max", parameter)))))))),
            Map.of());

        assertEquals(List.of(field("min", count), field("max", count)), new SchemaResolver(schemas, "26.1")
            .fields(concrete(new SchemaType.Reference("Bounds"), count), new JsonObject()));
    }

    @Test
    public void matchesTemplateArgumentsToParametersInOrder() {
        SchemaType flag = new SchemaType.Bool();
        SchemaType text = new SchemaType.Text("item");
        var schemas = new MinecraftSchemas(Map.of("Pair", always(new SchemaType.Template(List.of("A", "B"),
            struct(field("second", new SchemaType.Reference("B")), field("first", new SchemaType.Reference("A")))))),
            Map.of());

        assertEquals(List.of(field("second", text), field("first", flag)), new SchemaResolver(schemas, "26.1")
            .fields(concrete(new SchemaType.Reference("Pair"), flag, text), new JsonObject()));
    }

    @Test
    public void fillsInTemplatesInsideTemplates() {
        SchemaType item = new SchemaType.Text("item");
        SchemaType parameter = new SchemaType.Reference("T");
        var schemas = new MinecraftSchemas(Map.of(
            "Entry", always(new SchemaType.Template(List.of("E"),
                struct(field("data", new SchemaType.Reference("E"))))),
            "Entries", always(new SchemaType.Template(List.of("T"), struct(
                spread(concrete(new SchemaType.Reference("Entry"), parameter), SchemaVersionRange.ALL),
                field("more", new SchemaType.ListOf(concrete(new SchemaType.Reference("Entry"), parameter))))))),
            Map.of());

        assertEquals(
            List.of(
                field("data", item),
                field("more", new SchemaType.ListOf(concrete(new SchemaType.Reference("Entry"), item)))),
            new SchemaResolver(schemas, "26.1")
                .fields(concrete(new SchemaType.Reference("Entries"), item), new JsonObject()));
    }

    @Test
    public void fillsInTemplatesFoundByDispatch() {
        SchemaType number = new SchemaType.Numeric(true, 0.0, null);
        var schemas = new MinecraftSchemas(Map.of(), Map.of("int_provider", Map.of(
            "constant", new SchemaVariant(new SchemaType.Template(List.of("T"),
                struct(field("value", new SchemaType.Reference("T")))), since("1.17")))));
        SchemaType provider = concrete(lookup("int_provider", "type"), number);
        JsonObject json = JsonParser.parseString("""
            {"type": "minecraft:constant"}
            """).getAsJsonObject();

        assertEquals(List.of(field("value", number)), new SchemaResolver(schemas, "1.17").fields(provider, json));
        assertEquals(List.of(), new SchemaResolver(schemas, "1.16.5").fields(provider, json));
        assertEquals(List.of(), new SchemaResolver(schemas, "1.17").fields(provider, new JsonObject()));
    }

    @Test
    public void toleratesUnfinishedJson() {
        for (String json : List.of("{}", "{\"type\": null}", "{\"type\": 1}", "{\"type\": {}}", "{\"type\": \"\"}",
            "{\"type\": \"mymod:crushing\"}")) {
            assertEquals(List.of("type"), fields("1.21.2", RECIPE, json), json);
        }

        assertEquals(List.of(), fields("1.21.2", lookup("recipe_serializer", "recipe", "type"), """
            {"recipe": "minecraft:crafting_shaped"}
            """));
    }

    @Test
    public void toleratesNamesTheSchemasDoNotDefine() {
        assertEquals(List.of(), fields("1.21.2", new SchemaType.Reference("Missing"), "{}"));
        assertEquals(List.of(), fields("1.21.2", lookup("missing_table", "type"), TRANSMUTE));
    }

    private static List<String> fields(String release, SchemaType type, String json) {
        JsonObject object = JsonParser.parseString(json).getAsJsonObject();
        return new SchemaResolver(SCHEMAS, release).fields(type, object).stream()
            .map(SchemaMember.Field::key).toList();
    }

    private static SchemaVariant always(SchemaType type) {
        return new SchemaVariant(type, SchemaVersionRange.ALL);
    }

    private static SchemaVersionRange since(String release) {
        return new SchemaVersionRange(release, null);
    }

    private static SchemaType struct(SchemaMember... members) {
        return new SchemaType.Struct(List.of(members));
    }

    private static SchemaMember field(String key, SchemaVersionRange versions) {
        return new SchemaMember.Field(key, new SchemaType.Any(), false, null, versions);
    }

    private static SchemaMember.Field field(String key, SchemaType type) {
        return new SchemaMember.Field(key, type, false, null, SchemaVersionRange.ALL);
    }

    private static SchemaType concrete(SchemaType template, SchemaType... arguments) {
        return new SchemaType.Concrete(template, List.of(arguments));
    }

    private static SchemaMember spread(SchemaType type, SchemaVersionRange versions) {
        return new SchemaMember.Spread(type, versions);
    }

    private static SchemaType lookup(String registry, String... path) {
        return new SchemaType.Dispatch(registry, new DispatchKey.Lookup(List.of(path)));
    }
}
