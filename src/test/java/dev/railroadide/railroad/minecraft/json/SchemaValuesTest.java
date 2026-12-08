package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonPrimitive;
import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class SchemaValuesTest {
    private static final SchemaType TEXT = new SchemaType.Text(null);
    private static final SchemaType COUNT = new SchemaType.Numeric(true, 1.0, 99.0);

    @Test
    public void comparesTheKindOfValue() {
        assertProblems("Expected a string", TEXT, "1", "true", "{}", "[]");
        assertProblems("Expected true or false", new SchemaType.Bool(), "1", "\"true\"", "{}");
        assertProblems("Expected an object", new SchemaType.Struct(List.of()), "1", "\"a\"", "[]");
        assertProblems("Expected a list", new SchemaType.ListOf(TEXT), "1", "\"a\"", "{}");
        assertFits(TEXT, "\"a\"");
        assertFits(new SchemaType.Bool(), "true", "false");
        assertFits(new SchemaType.Struct(List.of()), "{\"a\": 1}");
        assertFits(new SchemaType.ListOf(TEXT), "[1]");
    }

    @Test
    public void comparesNumbersWithTheirLimits() {
        assertProblems("Expected a whole number from 1 to 99", COUNT, "0", "100", "1.5", "\"1\"");
        assertFits(COUNT, "1", "99", "1.0", "1e1");
        assertFits(new SchemaType.Numeric(true, null, null), "0.0", "-5");
        assertProblems("Expected a number of at least 0.5", new SchemaType.Numeric(false, 0.5, null), "0.4");
        assertProblems("Expected a number of at most 10", new SchemaType.Numeric(false, null, 10.0), "10.1");
    }

    @Test
    public void comparesFixedValues() {
        SchemaType frame = union(literal(new JsonPrimitive("task")), literal(new JsonPrimitive("goal")));

        assertProblems("Expected 'task' or 'goal'", frame, "\"tsk\"", "1", "\"minecraft:tsk\"");
        assertFits(frame, "\"task\"", "\"minecraft:goal\"", "\"mymod:own\"");
        assertProblems("Expected 45", literal(new JsonPrimitive(45)), "44", "\"45\"");
        assertFits(literal(new JsonPrimitive(45)), "45", "45.0");
    }

    @Test
    public void acceptsAnyFormOfAUnion() {
        SchemaType union = union(TEXT, COUNT);

        assertFits(union, "\"a\"", "5");
        assertProblems("Expected a string or a whole number from 1 to 99", union, "true", "0");
    }

    @Test
    public void reportsNothingWhereItCannotKnow() {
        assertFits(new SchemaType.Any(), "1", "{}");
        assertFits(new SchemaType.Reference("unknown"), "1", "{}");
        assertFits(TEXT, "null", "tru");
    }

    @Test
    public void reportsUnknownIds() {
        SchemaType item = new SchemaType.Text("item");
        SchemaType itemOrTag = new SchemaType.Text("item", SchemaType.Tags.ALLOWED);

        assertProblems("Unknown item 'stik'", item, "\"stik\"");
        assertProblems("Unknown item 'minecraft:stik'", itemOrTag, "\"minecraft:stik\"");
        assertProblems("Expected an ID of type item", item, "1");
        assertFits(item, "\"stick\"", "\"minecraft:stick\"", "\"mymod:stik\"");
        assertFits(itemOrTag, "\"#minecraft:own\"", "\"#mymod:own\"");
        assertFits(new SchemaType.Text("item", SchemaType.Tags.IMPLICIT), "\"minecraft:own\"");
        assertFits(union(item, TEXT), "\"stik\"");
        assertFits(new SchemaType.Text("block"), "\"stik\"");
    }

    @Test
    public void shortensLongDescriptions() {
        SchemaType[] values = new SchemaType[9];
        Arrays.setAll(values, i -> literal(new JsonPrimitive(i)));

        assertEquals("0, 1, 2, 3, 4, 5, 6, 7 or another allowed value", SchemaValues.describe(List.of(values)));
        assertEquals("any value", SchemaValues.describe(List.of()));
    }

    private static void assertFits(SchemaType type, String... values) {
        for (String value : values) {
            assertNull(problem(type, value), value);
        }
    }

    private static void assertProblems(String expected, SchemaType type, String... values) {
        for (String value : values) {
            assertEquals(expected, problem(type, value), value);
        }
    }

    private static @Nullable String problem(SchemaType type, String json) {
        JsonNode value = JsonTreeParser.parse(json);
        assertNotNull(value);
        var resolver = new SchemaResolver(new MinecraftSchemas(Map.of(), Map.of()), Map.of("item", Set.of("stick")),
            "26.1");
        return SchemaValues.findProblem(new FileSchema(resolver, type), List.of(value));
    }

    private static SchemaType literal(JsonPrimitive value) {
        return new SchemaType.Literal(value, null);
    }

    private static SchemaType union(SchemaType... types) {
        return new SchemaType.Union(Arrays.stream(types)
            .map(type -> new SchemaVariant(type, SchemaVersionRange.ALL)).toList());
    }
}
