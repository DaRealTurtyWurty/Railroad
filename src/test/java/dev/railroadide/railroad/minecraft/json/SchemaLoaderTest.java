package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SchemaLoaderTest {
    @Test
    public void loadsNamedTypesAndDispatchers() {
        MinecraftSchemas schemas = SchemaLoader.load(new StringReader("""
            {
              "ref": "0123456789abcdef",
              "mcdoc": {
                "::example::Recipe": {"kind": "struct", "fields": []}
              },
              "mcdoc/dispatcher": {
                "minecraft:resource": {
                  "recipe": {"kind": "reference", "path": "::example::Recipe"}
                },
                "minecraft:recipe_serializer": {
                  "crafting_transmute": {
                    "kind": "reference",
                    "path": "::example::CraftingTransmute",
                    "attributes": [
                      {"name": "since", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.21.2"}}}
                    ]
                  }
                }
              }
            }
            """));

        assertEquals(
            Map.of("::example::Recipe",
                new SchemaVariant(new SchemaType.Struct(List.of()), SchemaVersionRange.ALL)),
            schemas.types());
        assertEquals(
            Map.of(
                "minecraft:resource", Map.of("recipe",
                    new SchemaVariant(new SchemaType.Reference("::example::Recipe"), SchemaVersionRange.ALL)),
                "minecraft:recipe_serializer", Map.of("crafting_transmute",
                    new SchemaVariant(new SchemaType.Reference("::example::CraftingTransmute"),
                        new SchemaVersionRange("1.21.2", null)))),
            schemas.dispatchers());
    }

    @Test
    public void loadsRequiredAndOptionalFields() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "struct",
              "fields": [
                {"kind": "pair", "key": "required", "type": {"kind": "boolean"}},
                {
                  "kind": "pair",
                  "key": "optional",
                  "desc": "Defaults to `false`.",
                  "optional": true,
                  "type": {"kind": "boolean"},
                  "attributes": [
                    {"name": "since", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.21.5"}}},
                    {"name": "until", "value": {"kind": "literal", "value": {"kind": "string", "value": "26.3"}}}
                  ]
                }
              ]
            }
            """);

        assertEquals(new SchemaType.Struct(List.of(
            new SchemaMember.Field("required", new SchemaType.Bool(), false, null, SchemaVersionRange.ALL),
            new SchemaMember.Field("optional", new SchemaType.Bool(), true, "Defaults to `false`.",
                new SchemaVersionRange("1.21.5", "26.3")))),
            loaded.type());
    }

    @Test
    public void loadsSpreads() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "struct",
              "fields": [
                {
                  "kind": "spread",
                  "type": {"kind": "reference", "path": "::example::NotificationInfo"},
                  "attributes": [
                    {"name": "since", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.19.4"}}}
                  ]
                }
              ]
            }
            """);

        assertEquals(new SchemaType.Struct(List.of(
            new SchemaMember.Spread(new SchemaType.Reference("::example::NotificationInfo"),
                new SchemaVersionRange("1.19.4", null)))),
            loaded.type());
    }

    @Test
    public void loadsTypesUsedAsKeysAsMapEntries() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "struct",
              "fields": [
                {
                  "kind": "pair",
                  "key": {"kind": "reference", "path": "::example::Axis"},
                  "type": {"kind": "boolean"},
                  "attributes": [
                    {"name": "until", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.17"}}}
                  ]
                }
              ]
            }
            """);

        assertEquals(new SchemaType.Struct(List.of(
            new SchemaMember.MapEntry(new SchemaType.Reference("::example::Axis"), new SchemaType.Bool(),
                new SchemaVersionRange(null, "1.17")))),
            loaded.type());
    }

    @Test
    public void loadsUnionMembersWithTheirOwnVersions() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "union",
              "members": [
                {
                  "kind": "reference",
                  "path": "::example::ItemResult",
                  "attributes": [
                    {"name": "until", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.20.5"}}}
                  ]
                },
                {
                  "kind": "reference",
                  "path": "::example::ItemStackTemplate",
                  "attributes": [
                    {"name": "since", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.20.5"}}}
                  ]
                }
              ]
            }
            """);

        assertEquals(new SchemaType.Union(List.of(
            new SchemaVariant(new SchemaType.Reference("::example::ItemResult"),
                new SchemaVersionRange(null, "1.20.5")),
            new SchemaVariant(new SchemaType.Reference("::example::ItemStackTemplate"),
                new SchemaVersionRange("1.20.5", null)))),
            loaded.type());
    }

    @Test
    public void loadsNestedTypes() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "list",
              "item": {
                "kind": "struct",
                "fields": [
                  {"kind": "pair", "key": "flags", "type": {"kind": "list", "item": {"kind": "boolean"}}}
                ]
              }
            }
            """);

        assertEquals(new SchemaType.ListOf(new SchemaType.Struct(List.of(
            new SchemaMember.Field("flags", new SchemaType.ListOf(new SchemaType.Bool()), false, null,
                SchemaVersionRange.ALL)))),
            loaded.type());
    }

    @Test
    public void loadsNumbersWithTheirLimits() {
        for (String kind : List.of("byte", "short", "int", "long")) {
            assertEquals(new SchemaType.Numeric(true, null, null), loadType("{\"kind\": \"" + kind + "\"}").type(),
                kind);
        }

        for (String kind : List.of("float", "double")) {
            assertEquals(new SchemaType.Numeric(false, null, null), loadType("{\"kind\": \"" + kind + "\"}").type(),
                kind);
        }

        assertEquals(new SchemaType.Numeric(true, 1.0, 8.0), loadType("""
            {"kind": "int", "valueRange": {"kind": 0, "min": 1, "max": 8}}
            """).type());
        assertEquals(new SchemaType.Numeric(false, 0.5, null), loadType("""
            {"kind": "float", "valueRange": {"kind": 0, "min": 0.5}}
            """).type());
    }

    @Test
    public void loadsStringsWithTheirRegistry() {
        assertEquals(new SchemaType.Text(null), loadType("""
            {"kind": "string"}
            """).type());
        assertEquals(new SchemaType.Text(null), loadType("""
            {"kind": "string", "attributes": [{"name": "id"}]}
            """).type());
        assertEquals(new SchemaType.Text("item"), loadType("""
            {
              "kind": "string",
              "attributes": [
                {"name": "id", "value": {"kind": "literal", "value": {"kind": "string", "value": "item"}}}
              ]
            }
            """).type());
        assertEquals(new SchemaType.Text("block", SchemaType.Tags.ALLOWED), loadType("""
            {
              "kind": "string",
              "attributes": [
                {
                  "name": "id",
                  "value": {
                    "kind": "tree",
                    "values": {
                      "tags": {"kind": "literal", "value": {"kind": "string", "value": "allowed"}},
                      "registry": {"kind": "literal", "value": {"kind": "string", "value": "block"}}
                    }
                  }
                }
              ]
            }
            """).type());
    }

    @Test
    public void loadsVersionsAndRegistryOfTheSameString() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "string",
              "attributes": [
                {"name": "until", "value": {"kind": "literal", "value": {"kind": "string", "value": "26.3"}}},
                {"name": "id", "value": {"kind": "literal", "value": {"kind": "string", "value": "texture"}}}
              ]
            }
            """);

        assertEquals(new SchemaVariant(new SchemaType.Text("texture"), new SchemaVersionRange(null, "26.3")), loaded);
    }

    @Test
    public void keepsTheJsonTypeOfLiterals() {
        assertEquals(new SchemaType.Literal(new JsonPrimitive("front"), null), loadType("""
            {"kind": "literal", "value": {"kind": "string", "value": "front"}}
            """).type());
        assertEquals(new SchemaType.Literal(new JsonPrimitive(false), null), loadType("""
            {"kind": "literal", "value": {"kind": "boolean", "value": false}}
            """).type());

        SchemaType number = loadType("""
            {"kind": "literal", "value": {"kind": "double", "value": -45}}
            """).type();
        assertEquals(new SchemaType.Literal(new JsonPrimitive(-45), null), number);
        assertNotEquals(new SchemaType.Literal(new JsonPrimitive("-45"), null), number);
    }

    @Test
    public void loadsEnumsAsUnionsOfLiterals() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "enum",
              "enumKind": "string",
              "values": [
                {"identifier": "Single", "value": "single"},
                {"identifier": "None", "value": "none", "desc": "Always an invalid target."},
                {
                  "identifier": "PalettedPermutations",
                  "value": "paletted_permutations",
                  "attributes": [
                    {"name": "since", "value": {"kind": "literal", "value": {"kind": "string", "value": "1.19.4"}}}
                  ]
                }
              ]
            }
            """);

        assertEquals(new SchemaType.Union(List.of(
            new SchemaVariant(new SchemaType.Literal(new JsonPrimitive("single"), null), SchemaVersionRange.ALL),
            new SchemaVariant(new SchemaType.Literal(new JsonPrimitive("none"), "Always an invalid target."),
                SchemaVersionRange.ALL),
            new SchemaVariant(new SchemaType.Literal(new JsonPrimitive("paletted_permutations"), null),
                new SchemaVersionRange("1.19.4", null)))),
            loaded.type());
    }

    @Test
    public void loadsIntArraysAsListsOfWholeNumbers() {
        assertEquals(new SchemaType.ListOf(new SchemaType.Numeric(true, null, null)), loadType("""
            {"kind": "int_array", "lengthRange": {"kind": 0, "min": 4, "max": 4}}
            """).type());
    }

    @Test
    public void loadsDispatchersWithFixedKeys() {
        assertEquals(
            new SchemaType.Dispatch("minecraft:data_component", new DispatchKey.Fixed("block_state")),
            loadType("""
                {
                  "kind": "dispatcher",
                  "registry": "minecraft:data_component",
                  "parallelIndices": [{"kind": "static", "value": "block_state"}]
                }
                """).type());
    }

    @Test
    public void loadsDispatchersThatLookUpTheirKey() {
        assertEquals(new DispatchKey.Lookup(List.of("type")), loadLookup("""
            ["type"]
            """));
        assertEquals(new DispatchKey.Lookup(List.of("output_state", "Name")), loadLookup("""
            ["output_state", "Name"]
            """));
        assertEquals(new DispatchKey.Lookup(List.of("%parent", "%parent", "modifier")), loadLookup("""
            [{"keyword": "parent"}, {"keyword": "parent"}, "modifier"]
            """));
        assertEquals(new DispatchKey.Lookup(List.of("%key")), loadLookup("""
            [{"keyword": "key"}]
            """));
    }

    @Test
    public void loadsTemplatesWithTheirParameters() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "template",
              "typeParams": [{"path": "::example::K"}, {"path": "::example::V"}],
              "child": {
                "kind": "struct",
                "fields": [
                  {
                    "kind": "pair",
                    "key": {"kind": "reference", "path": "::example::K"},
                    "type": {"kind": "reference", "path": "::example::V"}
                  }
                ]
              }
            }
            """);

        assertEquals(new SchemaType.Template(List.of("::example::K", "::example::V"),
            new SchemaType.Struct(List.of(new SchemaMember.MapEntry(new SchemaType.Reference("::example::K"),
                new SchemaType.Reference("::example::V"), SchemaVersionRange.ALL)))),
            loaded.type());
    }

    @Test
    public void loadsUsesOfTemplatesWithTheirArgumentsInOrder() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "concrete",
              "child": {"kind": "reference", "path": "::example::Pair"},
              "typeArgs": [
                {"kind": "int", "valueRange": {"kind": 0, "min": 1, "max": 8}},
                {"kind": "boolean"}
              ]
            }
            """);

        assertEquals(new SchemaType.Concrete(new SchemaType.Reference("::example::Pair"),
            List.of(new SchemaType.Numeric(true, 1.0, 8.0), new SchemaType.Bool())),
            loaded.type());
    }

    @Test
    public void ignoresAttributesOtherThanVersions() {
        SchemaVariant loaded = loadType("""
            {
              "kind": "boolean",
              "attributes": [
                {"name": "canonical"},
                {"name": "id", "value": {"kind": "tree", "values": {}}}
              ]
            }
            """);

        assertEquals(new SchemaVariant(new SchemaType.Bool(), SchemaVersionRange.ALL), loaded);
    }

    @Test
    public void allowsAnythingForUnknownKinds() {
        assertEquals(new SchemaType.Any(), loadType("""
            {"kind": "added_in_the_future", "details": {}}
            """).type());
    }

    @Test
    public void loadsHowTagsCanBeUsed() {
        for (SchemaType.Tags tags : List.of(SchemaType.Tags.ALLOWED, SchemaType.Tags.REQUIRED,
            SchemaType.Tags.IMPLICIT)) {
            assertEquals(new SchemaType.Text("item", tags),
                loadId("\"tags\": " + string(tags.name().toLowerCase(Locale.ROOT))));
        }
    }

    @Test
    public void ignoresTheRegistryOfNewAndPartialIds() {
        assertEquals(new SchemaType.Text(null), loadId("\"definition\": " + string("true")));
        assertEquals(new SchemaType.Text(null), loadId("\"path\": " + string("item/")));
    }

    private static SchemaType loadId(String option) {
        return loadType("{\"kind\": \"string\", \"attributes\": [{\"name\": \"id\", \"value\": {\"kind\": \"tree\", "
            + "\"values\": {\"registry\": " + string("item") + ", " + option + "}}}]}").type();
    }

    private static String string(String value) {
        return "{\"kind\": \"literal\", \"value\": {\"kind\": \"string\", \"value\": \"" + value + "\"}}";
    }

    private static DispatchKey loadLookup(String accessor) {
        SchemaType type = loadType("""
            {
              "kind": "dispatcher",
              "registry": "minecraft:example",
              "parallelIndices": [{"kind": "dynamic", "accessor": %s}]
            }
            """.formatted(accessor)).type();
        return assertInstanceOf(SchemaType.Dispatch.class, type).key();
    }

    private static SchemaVariant loadType(String json) {
        return SchemaLoader.load(new StringReader("""
            {"mcdoc": {"Example": %s}, "mcdoc/dispatcher": {}}
            """.formatted(json))).types().get("Example");
    }
}
