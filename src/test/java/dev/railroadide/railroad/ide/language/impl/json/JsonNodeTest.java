package dev.railroadide.railroad.ide.language.impl.json;

import org.junit.jupiter.api.Test;

import java.util.List;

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
}
