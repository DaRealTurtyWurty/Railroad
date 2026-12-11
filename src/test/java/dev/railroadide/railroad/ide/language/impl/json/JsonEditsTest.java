package dev.railroadide.railroad.ide.language.impl.json;

import dev.railroadide.railroad.ide.sst.document.api.TextRange;
import dev.railroadide.railroad.plugin.spi.editor.TextReplacement;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class JsonEditsTest {
    @Test
    public void replacesOnlyTheEffectiveValueInTheSelectedObject() {
        String source = "{\"count\":15,\"result\":{\"count\":2,\"co\\u0075nt\" : 3e0},\"other\":{\"count\":9}}";
        JsonNode.ObjectNode result = object(source).getObject("result").orElseThrow();
        TextReplacement edit = JsonEdits.setIntProperty(source, result, "count", 42).orElseThrow();
        int offset = source.indexOf("3e0");
        assertEquals(new TextReplacement(new TextRange(offset, offset + 3), "42"), edit);
    }

    @Test
    public void appendsUsingTheSurroundingWhitespace() {
        assertInsert("{\"id\":\"a\"}", "{\"id\":\"a\",\"count\":4}");
        assertInsert("{\"id\": \"a\"}", "{\"id\": \"a\", \"count\": 4}");
        assertInsert("{ \"id\" : \"a\" }", "{ \"id\" : \"a\", \"count\" : 4 }");
        assertInsert("{\r\n\t\"id\": \"a\"\r\n}", "{\r\n\t\"id\": \"a\",\r\n\t\"count\": 4\r\n}");
        assertInsert("{\"id\":\"a\",  \"nested\" : [1, {\"count\": 2}]  }",
            "{\"id\":\"a\",  \"nested\" : [1, {\"count\": 2}],  \"count\" : 4  }");
    }

    @Test
    public void addsTheFirstPropertyWithoutAComma() {
        assertInsert("{}", "{\"count\":4}");
        assertInsert("{ }", "{ \"count\": 4 }");
        assertInsert("{\n}", "{\n  \"count\": 4\n}");
        assertInsert("{\r\n\t}", "{\r\n\t\t\"count\": 4\r\n\t}");
    }

    @Test
    public void escapesPropertyNamesAndLeavesValidationOfTheNewIntegerToTheCaller() {
        String name = "quoted \"key\"\\\n";
        TextReplacement edit = JsonEdits.setIntProperty("{}", object("{}"), name, -4).orElseThrow();
        String edited = "{" + edit.text() + "}";
        assertNull(JsonTreeParser.findError(edited));
        assertEquals(-4, object(edited).getInt(name).orElseThrow());
    }

    @Test
    public void declinesUnsafeEdits() {
        for (String source : List.of("{\"id\":1", "{\"id\":1,}", "{\"count\":}", "{\"id\" 1}",
            "{\"count\":\"1\"}", "{\"count\":1.5}", "{\"count\":null}")) {
            assertTrue(JsonEdits.setIntProperty(source, object(source), "count", 4).isEmpty(), source);
        }
    }

    private static void assertInsert(String original, String expected) {
        String prefix = "{\"result\":";
        String suffix = ",\"unrelated\":";
        String source = prefix + original + suffix;
        JsonNode.ObjectNode result = object(source).getObject("result").orElseThrow();
        TextReplacement edit = JsonEdits.setIntProperty(source, result, "count", 4).orElseThrow();
        assertEquals(0, edit.range().length());
        assertEquals(prefix + expected + suffix,
            source.substring(0, edit.range().start) + edit.text() + source.substring(edit.range().end));
    }

    private static JsonNode.ObjectNode object(String source) {
        return assertInstanceOf(JsonNode.ObjectNode.class, JsonTreeParser.parse(source));
    }
}
