package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonPrimitive;
import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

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

        assertEquals(List.of(flag, number), new SchemaResolver(SCHEMAS, "1.21.2").fields(union, List.of(object("{}"))));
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
            .fields(concrete(new SchemaType.Reference("Bounds"), count), List.of(object("{}"))));
    }

    @Test
    public void matchesTemplateArgumentsToParametersInOrder() {
        SchemaType flag = new SchemaType.Bool();
        SchemaType text = new SchemaType.Text("item");
        var schemas = new MinecraftSchemas(Map.of("Pair", always(new SchemaType.Template(List.of("A", "B"),
            struct(field("second", new SchemaType.Reference("B")), field("first", new SchemaType.Reference("A")))))),
            Map.of());

        assertEquals(List.of(field("second", text), field("first", flag)), new SchemaResolver(schemas, "26.1")
            .fields(concrete(new SchemaType.Reference("Pair"), flag, text), List.of(object("{}"))));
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
                .fields(concrete(new SchemaType.Reference("Entries"), item), List.of(object("{}"))));
    }

    @Test
    public void fillsInTemplatesFoundByDispatch() {
        SchemaType number = new SchemaType.Numeric(true, 0.0, null);
        var schemas = new MinecraftSchemas(Map.of(), Map.of("int_provider", Map.of(
            "constant", new SchemaVariant(new SchemaType.Template(List.of("T"),
                struct(field("value", new SchemaType.Reference("T")))), since("1.17")))));
        SchemaType provider = concrete(lookup("int_provider", "type"), number);
        JsonNode.ObjectNode json = object("""
            {"type": "minecraft:constant"}
            """);

        assertEquals(List.of(field("value", number)),
            new SchemaResolver(schemas, "1.17").fields(provider, List.of(json)));
        assertEquals(List.of(), new SchemaResolver(schemas, "1.16.5").fields(provider, List.of(json)));
        assertEquals(List.of(), new SchemaResolver(schemas, "1.17").fields(provider, List.of(object("{}"))));
    }

    @Test
    public void keepsTheRootTypeAtTheRoot() {
        assertEquals(RECIPE, typeAt("1.21.2", SCHEMAS, RECIPE, "{|}"));
        assertEquals(RECIPE, typeAt("1.21.2", SCHEMAS, RECIPE, "{}|"));
    }

    @Test
    public void goesDownIntoTheValuesOfProperties() {
        SchemaType root = struct(
            field("first", struct(field("a", new SchemaType.Bool()))),
            field("second", struct(field("b", struct(field("c", new SchemaType.Bool()))))));

        assertEquals(new SchemaType.Union(List.of(always(struct(field("a", new SchemaType.Bool()))))),
            typeAt("1.21.2", SCHEMAS, root, "{\"first\": {|}, \"second\": {}}"));
        assertEquals(new SchemaType.Union(List.of(always(struct(field("c", new SchemaType.Bool()))))),
            typeAt("1.21.2", SCHEMAS, root, "{\"first\": {}, \"second\": {\"b\": {|"));
        assertEquals(new SchemaType.Union(List.of(always(new SchemaType.Bool()))),
            typeAt("1.21.2", SCHEMAS, root, "{\"first\": {\"a\": tr|}}"));
    }

    @Test
    public void goesDownThroughDispatchesAndTemplates() {
        SchemaType count = new SchemaType.Numeric(true, 1.0, 8.0);
        SchemaType parameter = new SchemaType.Reference("T");
        var schemas = new MinecraftSchemas(
            Map.of(
                "Recipe", always(struct(field("type", new SchemaType.Text("recipe_serializer")),
                    spread(lookup("recipe_serializer", "type"), SchemaVersionRange.ALL))),
                "Bounds", always(new SchemaType.Template(List.of("T"), new SchemaType.Union(List.of(
                    always(parameter),
                    always(struct(field("min", parameter), field("max", parameter)))))))),
            Map.of("recipe_serializer", Map.of("crafting_transmute", always(struct(
                new SchemaMember.Field("material_count", concrete(new SchemaType.Reference("Bounds"), count), true,
                    null, since("26.1")))))));
        String json = """
            {
              "type": "minecraft:crafting_transmute",
              "material_count": {
                |
              }
            }
            """;

        SchemaType type = typeAt("26.1", schemas, RECIPE, json);
        assertEquals(List.of(field("min", count), field("max", count)),
            new SchemaResolver(schemas, "26.1").fields(type, List.of(object("{}"))));
        assertEquals(new SchemaType.Union(List.of()), typeAt("1.21.11", schemas, RECIPE, json));
    }

    @Test
    public void goesDownIntoTheItemsOfArrays() {
        SchemaType pool = struct(field("rolls", new SchemaType.Bool()));
        SchemaType root = struct(field("pools", new SchemaType.ListOf(pool)));

        for (String json : List.of("{\"pools\": [{|}]}", "{\"pools\": [{}, {|}]}", "{\"pools\": [{|")) {
            assertEquals(new SchemaType.Union(List.of(always(pool))), typeAt("1.21.2", SCHEMAS, root, json), json);
        }
    }

    @Test
    public void goesDownIntoArraysInsideArrays() {
        SchemaType root = struct(field("rows", new SchemaType.ListOf(new SchemaType.ListOf(new SchemaType.Bool()))));

        assertEquals(new SchemaType.Union(List.of(always(new SchemaType.ListOf(new SchemaType.Bool())))),
            typeAt("1.21.2", SCHEMAS, root, "{\"rows\": [[|]]}"));
        assertEquals(new SchemaType.Union(List.of(always(new SchemaType.Bool()))),
            typeAt("1.21.2", SCHEMAS, root, "{\"rows\": [[tr|]]}"));
    }

    @Test
    public void findsTheListsAmongTheFormsOfAValue() {
        SchemaType item = struct(field("id", new SchemaType.Bool()));
        SchemaType tag = struct(field("tag", new SchemaType.Bool()));
        var schemas = new MinecraftSchemas(Map.of("Items", always(new SchemaType.Union(List.of(
            always(tag),
            always(new SchemaType.ListOf(item)),
            new SchemaVariant(new SchemaType.ListOf(tag), since("26.1")))))), Map.of());
        SchemaType root = struct(field("items", new SchemaType.Reference("Items")));

        assertEquals(new SchemaType.Union(List.of(always(item))),
            typeAt("1.21.2", schemas, root, "{\"items\": [{|}]}"));
        assertEquals(new SchemaType.Union(List.of(always(item), always(tag))),
            typeAt("26.1", schemas, root, "{\"items\": [{|}]}"));
    }

    @Test
    public void usesTheTypeWrittenInEachItem() {
        SchemaType root = struct(field("recipes", new SchemaType.ListOf(RECIPE)));
        JsonNode.ObjectNode json = object("""
            {"recipes": [{"type": "crafting_shaped"}, {"type": "crafting_transmute"}]}
            """);
        JsonNode.ArrayNode recipes = assertInstanceOf(JsonNode.ArrayNode.class, json.get("recipes"));
        var resolver = new SchemaResolver(SCHEMAS, "1.21.2");

        List<List<String>> keys = recipes.items().stream()
            .map(item -> resolver.fields(root, List.of(json, recipes, item)).stream()
                .map(SchemaMember.Field::key).toList())
            .toList();

        assertEquals(List.of(
            List.of("type", "show_notification", "group", "pattern"), List.of("type", "group", "input")), keys);
    }

    @Test
    public void followsFieldsThatDependOnTheirNeighbours() {
        SchemaType entry = struct(field("weight", new SchemaType.Bool()));
        var schemas = new MinecraftSchemas(Map.of(), Map.of("config", Map.of(
            "single", always(entry), "many", always(new SchemaType.ListOf(entry)))));
        SchemaType root = struct(field("type", new SchemaType.Any()), field("config", lookup("config", "type")));

        assertEquals(new SchemaType.Union(List.of(always(entry))),
            typeAt("1.21.2", schemas, root, "{\"type\": \"single\", \"config\": {|}}"));
        assertEquals(new SchemaType.Union(List.of(always(entry))),
            typeAt("1.21.2", schemas, root, "{\"type\": \"many\", \"config\": [{|}]}"));
    }

    @Test
    public void findsNoItemTypeWithoutAList() {
        SchemaType root = struct(field("value", struct(field("a", new SchemaType.Bool()))));

        assertEquals(new SchemaType.Union(List.of()), typeAt("1.21.2", SCHEMAS, root, "{\"value\": [{|}]}"));
    }

    @Test
    public void goesDownIntoTheValuesOfChosenNames() {
        SchemaType ingredient = struct(field("item", new SchemaType.Bool()));
        SchemaType keys = struct(
            spread(struct(entry(new SchemaType.Text(null), ingredient)), SchemaVersionRange.ALL));
        SchemaType root = struct(field("key", keys));

        assertEquals(new SchemaType.Union(List.of(always(ingredient))),
            typeAt("1.21.2", SCHEMAS, root, "{\"key\": {\"#\": {|}}}"));
        assertEquals(List.of(), fields("1.21.2", keys, "{\"#\": {}}"));
    }

    @Test
    public void leavesOutChosenNamesTheReleaseDoesNotHave() {
        SchemaType root = struct(new SchemaMember.MapEntry(new SchemaType.Text(null), new SchemaType.Bool(),
            since("1.21.5")));

        assertEquals(new SchemaType.Union(List.of()), typeAt("1.21.4", SCHEMAS, root, "{\"a\": tr|}"));
        assertEquals(new SchemaType.Union(List.of(always(new SchemaType.Bool()))),
            typeAt("1.21.5", SCHEMAS, root, "{\"a\": tr|}"));
    }

    @Test
    public void prefersNamedPropertiesToChosenNames() {
        SchemaType number = new SchemaType.Numeric(false, null, null);
        SchemaType root = struct(entry(new SchemaType.Text(null), number),
            field("rescale", new SchemaType.Bool()), field("unresolved", new SchemaType.Reference("Missing")));

        assertEquals(new SchemaType.Union(List.of(always(new SchemaType.Bool()))),
            typeAt("1.21.2", SCHEMAS, root, "{\"rescale\": tr|}"));
        assertEquals(new SchemaType.Union(List.of(always(number))),
            typeAt("1.21.2", SCHEMAS, root, "{\"x\": 1|}"));
        assertEquals(new SchemaType.Union(List.of()),
            typeAt("1.21.2", SCHEMAS, root, "{\"unresolved\": 1|}"));
    }

    @Test
    public void findsTheTypeOfChosenNames() {
        SchemaType context = new SchemaType.Literal(new JsonPrimitive("gui"), null);
        var schemas = new MinecraftSchemas(Map.of("Context", always(context)), Map.of());
        SchemaType root = struct(field("fixed", new SchemaType.Bool()),
            entry(new SchemaType.Reference("Context"), new SchemaType.Bool()));

        assertEquals(new SchemaType.Union(List.of(always(context))), typeAt("1.21.2", schemas, root, "{\"g|"));
        assertEquals(new SchemaType.Union(List.of()), typeAt("1.21.2", SCHEMAS, RECIPE, "{\"ty|"));
    }

    @Test
    public void followsTheNameOfTheProperty() {
        SchemaType food = struct(field("nutrition", new SchemaType.Bool()));
        var schemas = new MinecraftSchemas(Map.of(), Map.of("component", Map.of("food", always(food))));
        SchemaType root = struct(field("components", struct(
            entry(new SchemaType.Text("component"), lookup("component", "%key")))));

        for (String name : List.of("food", "minecraft:food")) {
            assertEquals(new SchemaType.Union(List.of(always(food))),
                typeAt("1.21.2", schemas, root, "{\"components\": {\"" + name + "\": {|}}}"), name);
        }

        assertEquals(new SchemaType.Union(List.of()),
            typeAt("1.21.2", schemas, root, "{\"components\": {\"mymod:food\": {|}}}"));
    }

    @Test
    public void readsValuesAboveTheObject() {
        SchemaType chest = struct(field("items", new SchemaType.Bool()));
        var schemas = new MinecraftSchemas(Map.of(), Map.of("block", Map.of("chest", always(chest))));
        SchemaType included = struct(field("state", new SchemaType.Any()), field("data", struct(
            spread(lookup("block", "%parent", "state", "id"), SchemaVersionRange.ALL))));
        SchemaType value = struct(field("state", new SchemaType.Any()), field("outer", struct(
            field("data", lookup("block", "%parent", "state", "id")))));

        assertEquals(List.of("items"), fieldsAt(schemas, included, """
            {"state": {"id": "minecraft:chest"}, "data": {|}}
            """));
        assertEquals(List.of("items"), fieldsAt(schemas, value, """
            {"state": {"id": "minecraft:chest"}, "outer": {"data": {|}}}
            """));
        assertEquals(List.of(), fieldsAt(schemas, value, "{\"outer\": {\"data\": {|}}}"));
    }

    @Test
    public void countsArraysAsALevel() {
        SchemaType argument = struct(field("alpha", new SchemaType.Bool()));
        var schemas = new MinecraftSchemas(Map.of(), Map.of("modifier", Map.of("blend", always(argument))));
        SchemaType frames = struct(field("modifier", new SchemaType.Any()), field("keyframes",
            new SchemaType.ListOf(struct(field("value", lookup("modifier", "%parent", "%parent", "modifier"))))));
        SchemaType items = struct(field("modifier", new SchemaType.Any()),
            field("arguments", new SchemaType.ListOf(lookup("modifier", "%parent", "modifier"))));

        assertEquals(List.of("alpha"), fieldsAt(schemas, frames, """
            {"modifier": "blend", "keyframes": [{"value": {|}}]}
            """));
        assertEquals(List.of("alpha"), fieldsAt(schemas, items, """
            {"modifier": "blend", "arguments": [{|}]}
            """));
    }

    @Test
    public void toleratesPathsAboveTheRoot() {
        SchemaType root = struct(field("value", lookup("display", "%parent", "%parent", "%parent", "id")));

        assertEquals(List.of("background"), fieldsAt(SCHEMAS, root, "{\"value\": {|}}"));
        assertEquals(List.of("background"), fields("1.21.2", lookup("display", "%key"), "{}"));
    }

    @Test
    public void usesUnknownEntriesWhenMissingKeysHaveNoEntry() {
        var schemas = new MinecraftSchemas(Map.of(), Map.of("block", Map.of(
            "%unknown", always(struct(field("id", new SchemaType.Bool()))))));

        assertEquals(List.of("id"), fieldsAt(schemas, lookup("block", "type"), "{|}"));
    }

    @Test
    public void fallsBackToEveryEntry() {
        Map<String, SchemaVariant> table = new LinkedHashMap<>();
        table.put("axis", always(struct(field("axis", new SchemaType.Bool()))));
        table.put("creaking", new SchemaVariant(struct(field("natural", new SchemaType.Bool())), since("1.21.4")));
        var schemas = new MinecraftSchemas(Map.of(), Map.of("states", table));

        assertEquals(List.of("axis"),
            fieldsAt(schemas, new SchemaType.Dispatch("states", new DispatchKey.Fixed("%fallback")), "{|}"));
        assertEquals(List.of(), fieldsAt(schemas, lookup("states", "type"), "{\"type\": \"%fallback\"|}"));
    }

    @Test
    public void followsEntriesThatDoNotUseTheTemplateArguments() {
        var schemas = new MinecraftSchemas(Map.of(), Map.of("provider", Map.of(
            "%none", always(struct(field("value", new SchemaType.Bool()))))));

        assertEquals(List.of("value"),
            fieldsAt(schemas, concrete(lookup("provider", "type"), new SchemaType.Bool()), "{|}"));
    }

    @Test
    public void listsTheStringsAValueCanBe() {
        SchemaType frame = new SchemaType.Union(List.of(
            always(literal(new JsonPrimitive("task"))),
            always(literal(new JsonPrimitive(1))),
            always(new SchemaType.Reference("Goal")),
            new SchemaVariant(literal(new JsonPrimitive("secret")), since("26.1"))));
        var schemas = new MinecraftSchemas(Map.of("Goal", always(literal(new JsonPrimitive("goal")))), Map.of());
        SchemaType root = struct(field("frame", frame), field("id", new SchemaType.Text("item")));

        assertEquals(List.of("task", "goal"), choices("1.21.2", schemas, root, "{\"frame\": \"|\"}"));
        assertEquals(List.of("task", "goal", "secret"), choices("26.1", schemas, root, "{\"frame\": \"|\"}"));
        assertEquals(List.of(), choices("26.1", schemas, root, "{\"id\": \"|\"}"));
        assertEquals(List.of(), choices("26.1", schemas, root, "{|}"));
    }

    @Test
    public void listsTheNamesAnAuthorCanChoose() {
        SchemaType root = struct(field("fixed", literal(new JsonPrimitive("value"))),
            entry(literal(new JsonPrimitive("gui")), new SchemaType.Bool()));

        assertEquals(List.of("gui"), choices("1.21.2", SCHEMAS, root, "{\"|\"}"));
        assertEquals(List.of("value"), choices("1.21.2", SCHEMAS, root, "{\"fixed\": \"|\"}"));
    }

    @Test
    public void listsTheTypesThatDecideWhatAnObjectContains() {
        MinecraftSchemas schemas = tables();
        SchemaType root = struct(field("type", new SchemaType.Text("recipe_serializer")),
            spread(lookup("recipe", "type"), SchemaVersionRange.ALL));

        for (String json : List.of("{\"type\": \"|\"}", "{\"type\": \"minecraft:smel|\"}",
            "{\"type\": \"mymod:x|\"}")) {
            assertEquals(List.of("minecraft:shaped", "minecraft:smelting"), choices("1.21.2", schemas, root, json),
                json);
        }

        assertEquals(List.of("minecraft:shaped", "minecraft:smelting", "minecraft:transmute"),
            choices("26.1", schemas, root, "{\"type\": \"|\"}"));
    }

    @Test
    public void listsTypesOfNestedObjects() {
        SchemaType function = struct(field("function", new SchemaType.Text("loot_function_type")),
            spread(lookup("function", "function"), SchemaVersionRange.ALL));
        SchemaType root = struct(field("functions", new SchemaType.ListOf(function)));

        assertEquals(List.of("minecraft:set_count"),
            choices("26.1", tables(), root, "{\"functions\": [{}, {\"function\": \"|\"}]}"));
    }

    @Test
    public void listsTheTypesThatDecideWhatAFieldContains() {
        SchemaType feature = new SchemaType.Reference("Feature");
        Map<String, SchemaVariant> features = new TreeMap<>(Map.of(
            "patch", always(struct(field("feature", feature))), "tree", always(struct())));
        var schemas = new MinecraftSchemas(Map.of("Feature", always(struct(
            field("type", new SchemaType.Text("feature")),
            new SchemaMember.Field("config", lookup("feature", "type"), false, null,
                new SchemaVersionRange(null, "26.3")),
            spread(lookup("feature", "type"), since("26.3"))))), Map.of("feature", features));
        List<String> types = List.of("minecraft:patch", "minecraft:tree");

        assertEquals(types, choices("26.1", schemas, feature, "{\"type\": \"|\"}"));
        assertEquals(types, choices("26.1", schemas, feature,
            "{\"type\": \"minecraft:patch\", \"config\": {\"feature\": {\"type\": \"|\"}}}"));
        assertEquals(types, choices("26.3", schemas, feature, "{\"type\": \"|\"}"));
        assertEquals(types, choices("26.3", schemas, feature,
            "{\"type\": \"minecraft:patch\", \"feature\": {\"type\": \"|\"}}"));
    }

    @Test
    public void listsTypesOnlyFromTheTableInUse() {
        SchemaType id = new SchemaType.Text("id");
        SchemaType root = struct(field("type", id), field("group", new SchemaType.Text(null)), field("other", id),
            spread(lookup("recipe", "group"), SchemaVersionRange.ALL),
            spread(lookup("recipe", "%parent", "type"), SchemaVersionRange.ALL),
            spread(lookup("missing", "type"), SchemaVersionRange.ALL),
            spread(lookup("function", "type"), since("26.1")));

        assertEquals(List.of(), choices("1.21.2", tables(), root, "{\"type\": \"|\"}"));
        assertEquals(List.of("minecraft:set_count"), choices("26.1", tables(), root, "{\"type\": \"|\"}"));
        assertEquals(List.of(), choices("26.1", tables(), root, "{\"group\": \"|\"}"));
        assertEquals(List.of(), choices("26.1", tables(), root, "{\"other\": \"|\"}"));
    }

    @Test
    public void listsNoTypesOutsidePropertyValues() {
        SchemaType id = new SchemaType.Text("id");
        SchemaType root = struct(field("ids", new SchemaType.ListOf(id)), entry(id, new SchemaType.Any()),
            spread(lookup("recipe", "ids"), SchemaVersionRange.ALL));

        assertEquals(List.of(), choices("26.1", tables(), root, "{\"|\"}"));
        assertEquals(List.of(), choices("26.1", tables(), root, "{\"ids\": [\"|\"]}"));
    }

    @Test
    public void findsUnknownProperties() {
        SchemaType item = struct(field("id", SchemaVersionRange.ALL), field("count", since("26.1")));
        SchemaType root = struct(field("group", SchemaVersionRange.ALL), field("result", item),
            field("items", new SchemaType.ListOf(item)));

        assertEquals(List.of("goup", "x"),
            unknown("26.1", root, "{|\"goup\": 1, \"group\": 1, \"x\": 1, \"result\": {\"y\": 1}}"));
        assertEquals(List.of("cuont"),
            unknown("26.1", root, "{\"x\": 1, \"result\": {|\"id\": 1, \"count\": 1, \"cuont\": 1}}"));
        assertEquals(List.of("count"), unknown("1.21.2", root, "{\"result\": {|\"id\": 1, \"count\": 1}}"));
        assertEquals(List.of("x"), unknown("26.1", root, "{\"items\": [{\"y\": 1}, {|\"x\": 1, \"id\": 1}]}"));
    }

    @Test
    public void findsPropertiesThatDoNotFitTheType() {
        for (String type : List.of("smelting", "minecraft:smelting")) {
            assertEquals(List.of("pattern"),
                unknown("26.1", typedRoot(), "{|\"type\": \"" + type + "\", \"time\": 1, \"pattern\": 1}"), type);
        }
    }

    @Test
    public void acceptsAnyPropertyIfTheTypeIsNotKnown() {
        for (String type : List.of("", "\"type\": \"mymod:mixing\", ", "\"type\": 1, ", "\"type\": \"special\", ")) {
            assertEquals(List.of(), unknown("1.21.2", typedRoot(), "{|" + type + "\"heat\": 1}"), type);
        }

        assertEquals(List.of("heat"),
            unknown("26.1", typedRoot(), "{|\"type\": \"minecraft:special\", \"heat\": 1}"));
    }

    @Test
    public void acceptsPropertiesOfEveryFormOfAnObject() {
        SchemaType union = new SchemaType.Union(List.of(always(struct(field("min", SchemaVersionRange.ALL))),
            always(struct(field("max", SchemaVersionRange.ALL))), always(new SchemaType.Bool())));

        assertEquals(List.of("value"), unknown("26.1", union, "{|\"min\": 1, \"max\": 1, \"value\": 1}"));
    }

    @Test
    public void acceptsChosenProperties() {
        SchemaType key = struct(entry(new SchemaType.Text(null), new SchemaType.Any()));
        var newEntry = new SchemaMember.MapEntry(new SchemaType.Text(null), new SchemaType.Any(), since("26.1"));
        SchemaType root = struct(field("key", key), spread(struct(newEntry), SchemaVersionRange.ALL));

        assertEquals(List.of(), unknown("1.21.2", root, "{\"key\": {|\"#\": 1}}"));
        assertEquals(List.of(), unknown("26.1", root, "{|\"x\": 1}"));
        assertEquals(List.of("x"), unknown("1.21.2", struct(field("id", key), newEntry), "{|\"x\": 1}"));
    }

    @Test
    public void findsNoUnknownPropertiesWithoutAKnownStruct() {
        SchemaType any = new SchemaType.Union(
            List.of(always(struct(field("id", SchemaVersionRange.ALL))), always(new SchemaType.Any())));
        for (SchemaType root : List.of(any, struct(), new SchemaType.Bool(), new SchemaType.Union(List.of()),
            new SchemaType.Reference("Missing"))) {
            assertEquals(List.of(), unknown("26.1", root, "{|\"x\": 1}"), root.toString());
        }

        SchemaType list = struct(field("list", new SchemaType.ListOf(struct(field("id", SchemaVersionRange.ALL)))));
        assertEquals(List.of(), unknown("26.1", list, "{\"list\": [|{\"x\": 1}]}"));
        assertEquals(List.of(), new SchemaResolver(tables(), "26.1").unknownProperties(list, List.of()));
    }

    @Test
    public void findsNoFieldsOutsideObjects() {
        var resolver = new SchemaResolver(SCHEMAS, "1.21.2");

        assertEquals(List.of(), resolver.fields(RECIPE, List.of()));
        assertEquals(List.of(), resolver.fields(RECIPE, List.of(new JsonNode.WordNode("1", 0, 1))));
    }

    @Test
    public void keepsEveryFormOfAValue() {
        SchemaType flag = new SchemaType.Bool();
        SchemaType nested = struct(field("a", flag));
        SchemaType root = new SchemaType.Union(List.of(
            always(struct(field("value", flag))), always(struct(field("value", nested)))));

        assertEquals(new SchemaType.Union(List.of(always(flag), always(nested))),
            typeAt("1.21.2", SCHEMAS, root, "{\"value\": {|}}"));
    }

    @Test
    public void findsNoTypeForWhatTheSchemaDoesNotDescribe() {
        SchemaType root = struct(field("known", new SchemaType.Bool()));

        assertEquals(new SchemaType.Union(List.of()), typeAt("1.21.2", SCHEMAS, root, "{\"unknown\": {|}}"));
        assertEquals(new SchemaType.Union(List.of()), typeAt("1.21.2", SCHEMAS, root, "{\"known\": {\"a\": {|}}}"));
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
    public void followsTheTypeInJsonThatIsNotClosed() {
        for (String json : List.of("{\"type\": \"crafting_transmute\"", "{\"type\": \"crafting_transmute",
            "{\"type\": \"crafting_transmute\", \"in")) {
            assertEquals(List.of("type", "group", "input"), fields("1.21.2", RECIPE, json), json);
        }
    }

    @Test
    public void usesTheLastOfRepeatedProperties() {
        assertEquals(List.of("type", "group", "input"), fields("1.21.2", RECIPE, """
            {"type": "crafting_shaped", "type": "crafting_transmute"}
            """));
    }

    @Test
    public void toleratesNamesTheSchemasDoNotDefine() {
        assertEquals(List.of(), fields("1.21.2", new SchemaType.Reference("Missing"), "{}"));
        assertEquals(List.of(), fields("1.21.2", lookup("missing_table", "type"), TRANSMUTE));
    }

    private static List<String> fields(String release, SchemaType type, String json) {
        return new SchemaResolver(SCHEMAS, release).fields(type, List.of(object(json))).stream()
            .map(SchemaMember.Field::key).toList();
    }

    private static SchemaType typeAt(String release, MinecraftSchemas schemas, SchemaType root, String jsonWithCaret) {
        JsonNode.ObjectNode object = object(jsonWithCaret.replace("|", ""));
        return new SchemaResolver(schemas, release).typeAt(root, object.pathTo(jsonWithCaret.indexOf('|')));
    }

    private static List<String> fieldsAt(MinecraftSchemas schemas, SchemaType root, String jsonWithCaret) {
        JsonNode.ObjectNode object = object(jsonWithCaret.replace("|", ""));
        return new SchemaResolver(schemas, "1.21.2").fields(root, object.pathTo(jsonWithCaret.indexOf('|'))).stream()
            .map(SchemaMember.Field::key).toList();
    }

    private static List<String> choices(
        String release,
        MinecraftSchemas schemas,
        SchemaType root,
        String jsonWithCaret
    ) {
        JsonNode.ObjectNode object = object(jsonWithCaret.replace("|", ""));
        return new SchemaResolver(schemas, release).choices(root, object.pathTo(jsonWithCaret.indexOf('|')));
    }

    private static SchemaType typedRoot() {
        return struct(field("type", new SchemaType.Text("recipe_serializer")),
            spread(lookup("typed", "type"), SchemaVersionRange.ALL));
    }

    private static List<String> unknown(String release, SchemaType root, String jsonWithCaret) {
        var schemas = new MinecraftSchemas(Map.of(), Map.of("typed", Map.of(
            "%unknown", always(struct()),
            "shaped", always(struct(field("pattern", SchemaVersionRange.ALL))),
            "smelting", always(struct(field("time", SchemaVersionRange.ALL))),
            "special", new SchemaVariant(struct(field("time", SchemaVersionRange.ALL)), since("26.1")))));
        JsonNode.ObjectNode object = object(jsonWithCaret.replace("|", ""));
        return new SchemaResolver(schemas, release)
            .unknownProperties(root, object.pathTo(jsonWithCaret.indexOf('|'))).stream()
            .map(property -> property.key().value()).toList();
    }

    @Test
    public void offersIdsAndTags() {
        assertEquals(List.of("minecraft:stick"), ids(SchemaType.Tags.NONE));
        assertEquals(List.of("minecraft:stick", "#minecraft:swords"), ids(SchemaType.Tags.ALLOWED));
        assertEquals(List.of("#minecraft:swords"), ids(SchemaType.Tags.REQUIRED));
        assertEquals(List.of("minecraft:swords"), ids(SchemaType.Tags.IMPLICIT));
    }

    private static List<String> ids(SchemaType.Tags tags) {
        var resolver = new SchemaResolver(SCHEMAS, Map.of("item", Set.of("stick"), "tag/item", Set.of("swords")),
            "26.1");
        return resolver.choices(struct(field("item", new SchemaType.Text("item", tags))),
            object("{\"item\": \"\"}").pathTo(10));
    }

    @Test
    public void knowsWhichIdsAreMissing() {
        var schemas = new MinecraftSchemas(Map.of(),
            Map.of("minecraft:resource", Map.of("loot_table", always(new SchemaType.Any()))));
        var resolver = new SchemaResolver(schemas, Map.of("item", Set.of("stick"), "empty", Set.of(),
            "loot_table", Set.of("chests/a"), "texture", Set.of("item/a")), "26.1");

        assertTrue(resolver.isMissingId("item", "minecraft:stik"));
        assertTrue(resolver.isMissingId("item", "stik"));
        assertFalse(resolver.isMissingId("item", "minecraft:stick"));
        assertFalse(resolver.isMissingId("item", "stick"));
        assertFalse(resolver.isMissingId("item", "mymod:stik"));
        for (String registry : List.of("unknown", "empty", "loot_table", "texture")) {
            assertFalse(resolver.isMissingId(registry, "minecraft:b"), registry);
        }
    }

    @Test
    public void findsMissingProperties() {
        assertEquals(List.of("type"), missing("1.21.2", RECIPE, "{}"));
        assertEquals(List.of("group", "input"), missing("1.21.2", RECIPE, TRANSMUTE));
        assertEquals(List.of("show_notification", "group", "input", "material_count"),
            missing("26.1", RECIPE, TRANSMUTE));
        assertEquals(List.of("input"), missing("1.21.2", RECIPE, """
            {"type": "crafting_transmute", "group": "a"}
            """));
        assertEquals(List.of(), missing("1.21.2", RECIPE, """
            {"type": "create:mixing"}
            """));
    }

    @Test
    public void requiresOnlyWhatAllFormsRequire() {
        SchemaType first = struct(field("id", SchemaVersionRange.ALL), field("count", SchemaVersionRange.ALL));
        SchemaType second = struct(field("id", SchemaVersionRange.ALL), field("tag", SchemaVersionRange.ALL));

        assertEquals(List.of("id"),
            missing("26.1", new SchemaType.Union(List.of(always(first), always(second))), "{}"));
        assertEquals(List.of(),
            missing("26.1", new SchemaType.Union(List.of(always(first), always(new SchemaType.Any()))), "{}"));
        assertEquals(List.of(), missing("26.1", struct(new SchemaMember.Field("id", new SchemaType.Any(), true, null,
            SchemaVersionRange.ALL)), "{}"));
    }

    private static List<String> missing(String release, SchemaType root, String json) {
        return new SchemaResolver(SCHEMAS, release).missingProperties(root, List.of(object(json)));
    }

    private static MinecraftSchemas tables() {
        Map<String, SchemaVariant> recipes = new TreeMap<>(Map.of("%unknown", always(struct()), "shaped",
            always(struct()), "smelting", always(struct()), "transmute", new SchemaVariant(struct(), since("26.1"))));
        return new MinecraftSchemas(Map.of(),
            Map.of("recipe", recipes, "function", Map.of("set_count", always(struct()))));
    }

    private static JsonNode.ObjectNode object(String json) {
        return assertInstanceOf(JsonNode.ObjectNode.class, JsonTreeParser.parse(json));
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

    private static SchemaType literal(JsonPrimitive value) {
        return new SchemaType.Literal(value, null);
    }

    private static SchemaMember entry(SchemaType key, SchemaType value) {
        return new SchemaMember.MapEntry(key, value, SchemaVersionRange.ALL);
    }

    private static SchemaType lookup(String registry, String... path) {
        return new SchemaType.Dispatch(registry, new DispatchKey.Lookup(List.of(path)));
    }
}
