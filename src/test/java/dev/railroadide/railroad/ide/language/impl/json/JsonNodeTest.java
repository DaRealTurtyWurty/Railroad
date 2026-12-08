package dev.railroadide.railroad.ide.language.impl.json;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class JsonNodeTest {
    @Test
    public void findsTheNodesAroundAnOffset() {
        assertEquals(List.of("object at 0", "object at 19", "string mi"), path("""
            {"material_count": {"mi|"}}"""));
        assertEquals(List.of("object at 0", "array at 10", "object at 14", "string stone"), path("""
            {"pools": [1, {"item": "stone|"}], "type": "a"}"""));
    }

    @Test
    public void distinguishesKeysFromTheSpaceAroundThem() {
        assertEquals(List.of("object at 0"), path("{|\"a\": 1}"));
        assertEquals(List.of("object at 0", "string a"), path("{\"|a\": 1}"));
        assertEquals(List.of("object at 0", "string a"), path("{\"a|\": 1}"));
        assertEquals(List.of("object at 0"), path("{\"a\"|: 1}"));
        assertEquals(List.of("object at 0"), path("{\"a\":| 1}"));
    }

    @Test
    public void staysInsideNodesThatAreNotClosed() {
        assertEquals(List.of("object at 0"), path("{|"));
        assertEquals(List.of("object at 0", "string a"), path("{\"a|"));
        assertEquals(List.of("object at 0", "word 1"), path("{\"a\": 1|"));
        assertEquals(List.of("object at 0"), path("{\"a\": 1 |"));
        assertEquals(List.of("object at 0", "array at 6"), path("{\"a\": [|"));
        assertEquals(List.of("object at 0", "array at 6", "object at 7"), path("{\"a\": [{|]}"));
    }

    @Test
    public void leavesNodesThatAreClosed() {
        assertEquals(List.of(), path("{}|"));
        assertEquals(List.of(), path("{\"a\": 1}|"));
        assertEquals(List.of("object at 0"), path("{\"a\": {}|}"));
        assertEquals(List.of("array at 0"), path("[{}|{}]"));
        assertEquals(List.of("object at 0"), path("{\"a\": [{]|}"));
    }

    @Test
    public void findsNothingOutsideTheRoot() {
        assertEquals(List.of(), path("|{}"));
        assertEquals(List.of(), path(" | {}"));
        assertEquals(List.of(), path("{} |"));
    }

    private static List<String> path(String textWithCaret) {
        int caret = textWithCaret.indexOf('|');
        JsonNode root = JsonTreeParser.parse(textWithCaret.replace("|", ""));
        assertNotNull(root);
        return root.pathTo(caret).stream().map(node -> switch (node) {
            case JsonNode.ObjectNode object -> "object at " + object.start();
            case JsonNode.ArrayNode array -> "array at " + array.start();
            case JsonNode.StringNode string -> "string " + string.value();
            case JsonNode.WordNode word -> "word " + word.text();
        }).toList();
    }

    @Test
    public void checksWhetherPropertiesExist() {
        JsonNode.ObjectNode object = readObject("{\"a\": 1, \"b\": null, \"c\": , \"d\"}");

        assertTrue(object.has("a"));
        assertTrue(object.has("b"));
        for (String name : List.of("c", "d", "e")) {
            assertFalse(object.has(name), name);
            assertEquals(Optional.empty(), object.find(name), name);
        }
    }

    @Test
    public void readsTypedProperties() {
        JsonNode.ObjectNode object = readObject("""
            {"text": "a", "whole": 5, "fraction": 0.5, "yes": true, "no": false, "object": {"b": 1}, "array": [1]}
            """);

        assertEquals(Optional.of("a"), object.getString("text"));
        assertEquals(Optional.of(5), object.getInt("whole"));
        assertEquals(Optional.of(5.0), object.getDouble("whole"));
        assertEquals(Optional.of(0.5), object.getDouble("fraction"));
        assertEquals(Optional.of(true), object.getBoolean("yes"));
        assertEquals(Optional.of(false), object.getBoolean("no"));
        assertEquals(Optional.of(1), object.getObject("object").flatMap(inner -> inner.getInt("b")));
        assertEquals(1, object.getArray("array").orElseThrow().items().size());
    }

    @Test
    public void usesFallbacksForMissingAndWrongValues() {
        JsonNode.ObjectNode object = readObject("{\"wrong\": [], \"null\": null, \"unfinished\": tr, \"empty\": }");

        for (String name : List.of("wrong", "null", "unfinished", "empty", "missing")) {
            assertEquals("b", object.getString(name, "b"), name);
            assertEquals(2, object.getInt(name, 2), name);
            assertEquals(2.5, object.getDouble(name, 2.5), name);
            assertTrue(object.getBoolean(name, true), name);
            assertEquals(Optional.empty(), object.getObject(name), name);
        }

        JsonNode.ObjectNode present = readObject("{\"text\": \"a\", \"number\": 1, \"boolean\": false}");
        assertEquals("a", present.getString("text", "b"));
        assertEquals(1, present.getInt("number", 2));
        assertEquals(1.0, present.getDouble("number", 2.5));
        assertFalse(present.getBoolean("boolean", true));
    }

    @Test
    public void doesNotConvertBetweenTypes() {
        JsonNode.ObjectNode object = readObject("{\"text\": \"1\", \"boolean\": \"true\", \"number\": 1}");

        assertEquals(Optional.empty(), object.getInt("text"));
        assertEquals(Optional.empty(), object.getBoolean("boolean"));
        assertEquals(Optional.empty(), object.getBoolean("number"));
        assertEquals(Optional.empty(), object.getString("number"));
    }

    @Test
    public void readsOnlyWholeNumbersThatFitAsInt() {
        assertEquals(Optional.of(1), readObject("{\"a\": 1.0}").getInt("a"));
        assertEquals(Optional.of(100), readObject("{\"a\": 1e2}").getInt("a"));
        assertEquals(Optional.of(-2147483648), readObject("{\"a\": -2147483648}").getInt("a"));
        for (String number : List.of("1.5", "2147483648", "1e999999999", "-", "1x")) {
            assertEquals(Optional.empty(), readObject("{\"a\": " + number + "}").getInt("a"), number);
        }

        assertEquals(Optional.empty(), readObject("{\"a\": 1e999}").getDouble("a"));
    }

    @Test
    public void findsItemsByPosition() {
        JsonNode.ArrayNode array = readObject("{\"a\": [\"x\", 2]}").getArray("a").orElseThrow();

        assertEquals(Optional.of("x"), array.find(0).flatMap(JsonNode::asString));
        assertEquals(Optional.of(2), array.find(1).flatMap(JsonNode::asInt));
        assertEquals(Optional.empty(), array.find(2));
        assertEquals(Optional.empty(), array.find(-1));
    }

    private static JsonNode.ObjectNode readObject(String json) {
        return assertInstanceOf(JsonNode.ObjectNode.class, JsonTreeParser.parse(json));
    }
}
