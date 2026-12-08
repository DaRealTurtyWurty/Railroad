package dev.railroadide.railroad.ide.completion;

import com.google.gson.JsonPrimitive;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.document.api.DocumentUri;
import dev.railroadide.railroad.ide.sst.document.api.DocumentVersion;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.DispatchKey;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.MinecraftSchemas;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
import dev.railroadide.railroad.minecraft.json.SchemaResolver;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import dev.railroadide.railroad.minecraft.json.SchemaVariant;
import dev.railroadide.railroad.minecraft.json.SchemaVersionRange;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class JsonCompletionProviderTest {
    private static final Path FILE = Path.of("data/mymod/recipe/sword.json").toAbsolutePath();
    private static final FileSchema SCHEMA = new FileSchema(
        new SchemaResolver(
            new MinecraftSchemas(Map.of(), Map.of("recipe", Map.of(
                "shaped", always(struct(field("pattern"), field("result", struct(field("id"), field("count"))))),
                "shapeless", always(struct(field("ingredients")))))),
            "26.1"),
        struct(field("type"), field("group"),
            new SchemaMember.Spread(new SchemaType.Dispatch("recipe", new DispatchKey.Lookup(List.of("type"))),
                SchemaVersionRange.ALL)));

    @Test
    public void triggersOnQuotesAndSeparatorsOfIds() {
        var provider = new JsonCompletionProvider(_ -> Optional.empty());

        for (String inserted : List.of("\"", ":", "/", "#")) {
            assertTrue(provider.shouldTrigger("    ", inserted), inserted);
        }

        for (String inserted : List.of("", "a", "{", "\"a\"")) {
            assertFalse(provider.shouldTrigger("    ", inserted), inserted);
        }

        assertTrue(provider.shouldTrigger("\"replace\": ", "t"));
        assertTrue(provider.shouldTrigger("\"replace\":", "f"));
        assertFalse(provider.shouldTrigger("\"replace\": ", "x"));
        assertFalse(provider.shouldTrigger("\"replace\": \"", "t"));
    }

    @Test
    public void offersTheNamesOfTheObject() {
        assertEquals(List.of("type", "group"), names("{\"|\"}"));
        assertEquals(List.of("group", "pattern", "result"), names("{\"type\": \"shaped\", \"|\"}"));
        assertEquals(List.of("group", "ingredients"), names("{\"type\": \"shapeless\", \"|\"}"));
        assertEquals(List.of("id", "count"), names("{\"type\": \"shaped\", \"result\": {\"|\"}}"));
    }

    @Test
    public void leavesOutNamesThatAreAlreadyUsed() {
        assertEquals(List.of("group"), names("{\"|\", \"type\": \"unknown\"}"));
        assertEquals(List.of("count"), names("{\"type\": \"shaped\", \"result\": {\"id\": \"stick\", \"|\"}}"));
        assertEquals(List.of("type", "group"), names("{\"type|\": \"unknown\"}"));
    }

    @Test
    public void offersANameOnlyOnce() {
        SchemaType union = new SchemaType.Union(List.of(
            always(struct(field("value"), field("min"))), always(struct(field("value"), field("max")))));
        var schema = new FileSchema(SCHEMA.resolver(), union);

        assertEquals(List.of("value", "min", "max"), names(schema, "{\"|\"}"));
    }

    @Test
    public void replacesTheNameAfterItsQuote() {
        for (String json : List.of("{\"|\"}", "{\"gr|\"}", "{\"gr|oup\"}", "{\"gr|")) {
            CompletionResult result = compute(SCHEMA, json);
            assertNotNull(result, json);
            assertEquals(2, result.replacementStart(), json);
            assertEquals(List.of("type", "group"), insertedText(result), json);
        }
    }

    @Test
    public void offersNamesInUnfinishedJson() {
        assertEquals(List.of("group", "pattern", "result"), names("""
            {
              "type": "shaped",
              "|
            """));
        assertEquals(List.of("group", "pattern"), names("""
            {
              "type": "shaped",
              "|"
              "result": {
            """));
    }

    @Test
    public void offersTheChoicesOfAValue() {
        var schema = new FileSchema(SCHEMA.resolver(), struct(
            field("frame", choices("task", "goal", "task")),
            field("frames", new SchemaType.ListOf(choices("task", "goal")))));

        for (String json : List.of("{\"frame\": \"|\"}", "{\"frame\": \"ta|\"}", "{\"frames\": [\"task\", \"|\"]}",
            "{\"frame\": \"|")) {
            CompletionResult result = compute(schema, json);
            assertNotNull(result, json);
            assertEquals(List.of(CompletionItem.keyword("task"), CompletionItem.keyword("goal")), result.items(), json);
            assertEquals(json.lastIndexOf('"', json.indexOf('|') - 1) + 1, result.replacementStart(), json);
        }
    }

    @Test
    public void offersChosenNamesThatAreNotUsed() {
        var schema = new FileSchema(SCHEMA.resolver(), struct(field("scale"), new SchemaMember.MapEntry(
            choices("gui", "head", "ground"), new SchemaType.Any(), SchemaVersionRange.ALL)));

        assertEquals(List.of("scale", "gui", "head", "ground"), names(schema, "{\"|\"}"));
        assertEquals(List.of("scale", "gui", "ground"), names(schema, "{\"head\": {}, \"|\"}"));
    }

    @Test
    public void offersTrueAndFalse() {
        var schema = new FileSchema(SCHEMA.resolver(), struct(field("replace", new SchemaType.Bool())));

        for (String json : List.of("{\"replace\": t|}", "{\"replace\": f|", "{\"replace\": tr|ue}")) {
            CompletionResult result = compute(schema, json);
            assertNotNull(result, json);
            assertEquals(12, result.replacementStart(), json);
            assertEquals(List.of("true", "false"), insertedText(result), json);
        }

        assertNull(compute(SCHEMA, "{\"group\": t|}"));
    }

    @Test
    public void offersNothingForOtherValues() {
        for (String json : List.of("{\"group\": \"|\"}", "{\"unknown\": \"|\"}", "\"|\"", "[\"|\"]",
            "{\"type\": \"shaped\", \"pattern\": [\"|\"]}")) {
            assertEquals(List.of(), names(json), json);
        }
    }

    @Test
    public void offersNothingOutsideStrings() {
        for (String json : List.of("|", "{|}", "{\"group\"|}", "{\"group\": |}", "{\"group\": 1|}", "[|]")) {
            assertNull(compute(SCHEMA, json), json);
        }
    }

    @Test
    public void offersNothingWithoutASchema() {
        assertNull(compute(null, "{\"|\"}"));
        assertNull(new JsonCompletionProvider(_ -> Optional.of(SCHEMA))
            .compute(snapshot(DocumentUri.virtual("generated", "/sword.json"), "{\"\"}"), 1));
    }

    private static List<String> names(String jsonWithCaret) {
        return names(SCHEMA, jsonWithCaret);
    }

    private static List<String> names(FileSchema schema, String jsonWithCaret) {
        CompletionResult result = compute(schema, jsonWithCaret);
        assertNotNull(result, jsonWithCaret);
        return insertedText(result);
    }

    private static List<String> insertedText(CompletionResult result) {
        return result.items().stream().map(CompletionItem::insertText).toList();
    }

    private static @Nullable CompletionResult compute(@Nullable FileSchema schema, String jsonWithCaret) {
        var provider = new JsonCompletionProvider(file -> {
            assertEquals(FILE, file);
            return Optional.ofNullable(schema);
        });

        return provider.compute(snapshot(DocumentUri.fromPath(FILE), jsonWithCaret.replace("|", "")),
            jsonWithCaret.indexOf('|') - 1);
    }

    private static TextDocumentSnapshot snapshot(DocumentUri uri, String json) {
        return new TextDocumentSnapshot(DocumentId.create(), uri, DocumentVersion.initial(), "json", json,
            StandardCharsets.UTF_8);
    }

    private static SchemaVariant always(SchemaType type) {
        return new SchemaVariant(type, SchemaVersionRange.ALL);
    }

    private static SchemaType struct(SchemaMember... members) {
        return new SchemaType.Struct(List.of(members));
    }

    private static SchemaType choices(String... values) {
        return new SchemaType.Union(Arrays.stream(values)
            .map(value -> always(new SchemaType.Literal(new JsonPrimitive(value), null))).toList());
    }

    private static SchemaMember field(String key) {
        return field(key, new SchemaType.Any());
    }

    private static SchemaMember field(String key, SchemaType type) {
        return new SchemaMember.Field(key, type, true, null, SchemaVersionRange.ALL);
    }
}
