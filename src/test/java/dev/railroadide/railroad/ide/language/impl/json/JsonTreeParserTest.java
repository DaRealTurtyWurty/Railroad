package dev.railroadide.railroad.ide.language.impl.json;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class JsonTreeParserTest {
    @Test
    public void readsStringsWithThePositionOfTheirQuotes() {
        assertEquals(new JsonNode.StringNode("type", 0, 6, true), JsonTreeParser.parse("\"type\""));
        assertEquals(new JsonNode.StringNode("type", 3, 9, true), JsonTreeParser.parse(" \n\t\"type\"  "));
        assertEquals(new JsonNode.StringNode("", 0, 2, true), JsonTreeParser.parse("\"\""));
        assertEquals(new JsonNode.StringNode("a, {b}: [c]", 0, 13, true), JsonTreeParser.parse("\"a, {b}: [c]\""));
    }

    @Test
    public void replacesEscapes() {
        assertEquals(new JsonNode.StringNode("\"\\/", 0, 8, true), JsonTreeParser.parse("\"\\\"\\\\\\/\""));
        assertEquals(new JsonNode.StringNode("\n\t\r\b\f", 0, 12, true), JsonTreeParser.parse("\"\\n\\t\\r\\b\\f\""));
        assertEquals(new JsonNode.StringNode("A\u00e9", 0, 14, true), JsonTreeParser.parse("\"\\u0041\\u00E9\""));
    }

    @Test
    public void keepsReadingAfterInvalidEscapes() {
        assertEquals(new JsonNode.StringNode("qa", 0, 5, true), JsonTreeParser.parse("\"\\qa\""));
        assertEquals(new JsonNode.StringNode("u00", 0, 6, true), JsonTreeParser.parse("\"\\u00\""));
        assertEquals(new JsonNode.StringNode("u00xyz", 0, 9, true), JsonTreeParser.parse("\"\\u00xyz\""));
    }

    @Test
    public void endsUnclosedStringsWithTheLine() {
        assertEquals(new JsonNode.StringNode("mi", 0, 3, false), JsonTreeParser.parse("\"mi"));
        assertEquals(new JsonNode.StringNode("mi", 0, 3, false), JsonTreeParser.parse("\"mi\n\"next\""));
        assertEquals(new JsonNode.StringNode("mi", 0, 3, false), JsonTreeParser.parse("\"mi\r\n\"next\""));
        assertEquals(new JsonNode.StringNode("", 0, 1, false), JsonTreeParser.parse("\""));
        assertEquals(new JsonNode.StringNode("\"", 0, 3, false), JsonTreeParser.parse("\"\\\""));
        assertEquals(new JsonNode.StringNode("mi\\", 0, 4, false), JsonTreeParser.parse("\"mi\\"));
        assertEquals(new JsonNode.StringNode("mi\\", 0, 4, false), JsonTreeParser.parse("\"mi\\\n\"next\""));
    }

    @Test
    public void readsUnquotedTextAsWords() {
        for (String word : List.of("12", "-1.5e+3", "true", "null", "tru", "minecraft/stone")) {
            assertEquals(new JsonNode.WordNode(word, 1, 1 + word.length()), JsonTreeParser.parse(" " + word + " "),
                word);
        }
    }

    @Test
    public void endsWordsAtPunctuation() {
        for (String punctuation : List.of(",", ":", "{", "}", "[", "]", "\"")) {
            assertEquals(new JsonNode.WordNode("tru", 0, 3), JsonTreeParser.parse("tru" + punctuation), punctuation);
        }
    }

    @Test
    public void readsObjectsWithPositions() {
        assertEquals(
            new JsonNode.ObjectNode(List.of(new JsonNode.Property(
                new JsonNode.StringNode("type", 1, 7, true), new JsonNode.StringNode("x", 9, 12, true))), 0, 13, true),
            JsonTreeParser.parse("{\"type\": \"x\"}"));
        assertEquals(new JsonNode.ObjectNode(List.of(), 1, 4, true), JsonTreeParser.parse(" { } "));
    }

    @Test
    public void readsArraysWithPositions() {
        assertEquals(
            new JsonNode.ArrayNode(List.of(
                new JsonNode.WordNode("1", 1, 2), new JsonNode.StringNode("a", 4, 7, true)), 0, 8, true),
            JsonTreeParser.parse("[1, \"a\"]"));
        assertEquals(new JsonNode.ArrayNode(List.of(), 0, 2, true), JsonTreeParser.parse("[]"));
    }

    @Test
    public void readsNestedValues() {
        assertEquals("{type: 'crafting_shaped', pattern: ['##', '##'], key: {#: {item: 'stick', count: 2}}}",
            describe("""
                {
                  "type": "crafting_shaped",
                  "pattern": ["##", "##"],
                  "key": {
                    "#": {"item": "stick", "count": 2}
                  }
                }
                """));
    }

    @Test
    public void keepsPropertiesWithoutAValue() {
        assertEquals("{}", describe("{"));
        assertEquals("{ty: ?}", describe("{\"ty"));
        assertEquals("{type: ?}", describe("{\"type\""));
        assertEquals("{type: ?}", describe("{\"type\":"));
        assertEquals("{type: ?}", describe("{\"type\": }"));
        assertEquals("{type: ?, group: 'planks'}", describe("{\"type\": , \"group\": \"planks\"}"));
        assertEquals("{type: 'a', material_count: {mi: ?}}", describe("""
            {
              "type": "a",
              "material_count": {
                "mi
              }
            }
            """));
    }

    @Test
    public void doesNotUseTheNextKeyAsAMissingValue() {
        assertEquals("{type: ?, group: 'planks'}", describe("""
            {
              "type":
              "group": "planks"
            }
            """));
        assertEquals("{a: ?, b: ?, c: 1}", describe("{\"a\": \"b\": \"c\": 1}"));
    }

    @Test
    public void toleratesMissingAndExtraCommas() {
        assertEquals("{a: 1, b: 2, c: 3}", describe("{\"a\": 1 \"b\": 2,, \"c\": 3,}"));
        assertEquals("[1, 2, 3]", describe("[1 2,, 3,]"));
    }

    @Test
    public void skipsTextThatCannotStartAProperty() {
        assertEquals("{a: 1}", describe("{group, 12 : \"a\": 1}"));
    }

    @Test
    public void leavesClosingBracketsToTheContainerTheyBelongTo() {
        assertEquals(new JsonNode.ArrayNode(List.of(new JsonNode.ObjectNode(List.of(), 1, 2, false)), 0, 3, true),
            JsonTreeParser.parse("[{]"));
        assertEquals(new JsonNode.ArrayNode(List.of(), 0, 1, false), JsonTreeParser.parse("[}"));
        assertEquals("{pattern: ['a', 'b']}", describe("{\"pattern\": [\"a\", \"b\" }"));
        assertEquals("{pools: [{a: 1}], b: 2}", describe("{\"pools\": [{\"a\": 1 ], \"b\": 2}"));
    }

    @Test
    public void extendsUnclosedContainersToTheEnd() {
        assertEquals(new JsonNode.ArrayNode(List.of(), 0, 1, false), JsonTreeParser.parse("["));
        assertEquals(
            new JsonNode.ObjectNode(List.of(new JsonNode.Property(
                new JsonNode.StringNode("a", 1, 4, true), new JsonNode.ObjectNode(List.of(), 6, 7, false))), 0, 7,
                false),
            JsonTreeParser.parse("{\"a\": {"));
    }

    @Test
    public void readsEveryUnfinishedStateOfADocument() {
        String text = """
            {"type": "a\u0041", "pattern": ["#", 1.5, true], "key": {"#": [{"item": "stick"}, null]}}
            """;

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            for (int end = 0; end <= text.length(); end++) {
                JsonTreeParser.parse(text.substring(0, end));
                JsonTreeParser.parse(text.substring(end));
            }
        });
    }

    @Test
    public void limitsNesting() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertNotNull(JsonTreeParser.parse("[".repeat(100_000)));
            assertNotNull(JsonTreeParser.parse("{\"a\":".repeat(100_000)));
        });
    }

    @Test
    public void returnsNullWithoutAValue() {
        for (String text : List.of("", " \n ", ",", " :", "}", "]")) {
            assertNull(JsonTreeParser.parse(text), text);
        }
    }

    @Test
    public void findsNoErrorInValidJson() {
        for (String text : List.of("", " \n ", "{}", "[]", " {\"a\": [1, {\"b\": null}], \"c\": \"\"} \n", "\"a\"",
            "[0, -1, 1.5, 10e3, -0.5E-2, 1e+1, true, false, null]", "\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u00E9\"")) {
            assertNull(JsonTreeParser.findError(text), text);
        }
    }

    @Test
    public void findsMissingAndExtraPunctuation() {
        assertError("Expected a comma", "{\"a\": 1 <\">b\": 2}");
        assertError("Expected a comma", "[1 <2>]");
        assertError("Unexpected comma", "{\"a\": 1<,>\n}");
        assertError("Unexpected comma", "[1<,>]");
        assertError("Unexpected comma", "[<,>1]");
        assertError("Expected a value", "[1,<,>2]");
        assertError("Expected a colon", "{\"a\" <1>}");
    }

    @Test
    public void findsMissingNamesAndValues() {
        assertError("Expected a property name in quotes", "{<a>: 1}");
        assertError("Expected a value", "{\"a\": <}>");
        assertError("Expected a value", "<}>");
        assertError("Expected a value before the next property", "{\"a\": <\"b\">: 1}");
        assertError("Expected the end of the file", "{} <x>");
    }

    @Test
    public void findsInvalidValues() {
        for (String word : List.of("tru", "True", "01", "1.", ".5", "+1", "NaN", "//")) {
            assertError("'" + word + "' is not a valid value", "{\"a\": <" + word + ">}");
        }

        assertError("Invalid escape", "\"a<\\q>\"");
        assertError("Invalid escape", "\"<\\u>12\"");
        assertError("Invalid escape", "\"<\\u>00xy\"");
    }

    @Test
    public void findsUnclosedStringsAndContainers() {
        assertError("Missing closing quote", "{\"a\": <\"b>\n}");
        assertError("Missing closing ']'", "{\"a\": <[>1, 2}");
        assertError("Missing closing '}'", "<{>\"a\": {\"b\": 1}");
        assertError("Too many nested values", "[".repeat(512) + "<[>" + "]".repeat(513));
    }

    @Test
    public void marksTheLastCharacterForErrorsAtTheEnd() {
        assertError("Expected a colon", "{\"a<\"> \n");
        assertError("Expected a value", "{\"a\"<:> \n");
    }

    @Test
    public void findsOnlyTheFirstError() {
        assertError("Expected a comma", "[1 <2>, tru, \"x");
    }

    private static void assertError(String message, String textWithMarks) {
        String text = textWithMarks.replace("<", "").replace(">", "");
        assertEquals(new JsonSyntaxError(textWithMarks.indexOf('<'), textWithMarks.indexOf('>') - 1, message),
            JsonTreeParser.findError(text), text);
    }

    private static String describe(String text) {
        return describe(JsonTreeParser.parse(text));
    }

    private static String describe(@Nullable JsonNode node) {
        return switch (node) {
            case null -> "?";
            case JsonNode.StringNode string -> "'" + string.value() + "'";
            case JsonNode.WordNode word -> word.text();
            case JsonNode.ArrayNode array -> array.items().stream().map(item -> describe(item))
                .collect(Collectors.joining(", ", "[", "]"));
            case JsonNode.ObjectNode object -> object.properties().stream()
                .map(property -> property.key().value() + ": " + describe(property.value()))
                .collect(Collectors.joining(", ", "{", "}"));
        };
    }
}
