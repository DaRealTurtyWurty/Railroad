package dev.railroadide.railroad.ide.diagnostics;

import dev.railroadide.railroad.ide.diagnostics.EditorDiagnostic.TextEditorDiagnostic;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.document.api.DocumentUri;
import dev.railroadide.railroad.ide.sst.document.api.DocumentVersion;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.MinecraftSchemas;
import dev.railroadide.railroad.minecraft.json.ResourceTypes;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
import dev.railroadide.railroad.minecraft.json.SchemaResolver;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import dev.railroadide.railroad.minecraft.json.SchemaVariant;
import dev.railroadide.railroad.minecraft.json.SchemaVersionRange;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class JsonDiagnosticsProviderTest {
    private static final Path FILE = Path.of("data/mymod/recipe/sword.json").toAbsolutePath();
    private static final SchemaType ITEM = struct(field("id", new SchemaType.Any()));
    private static final FileSchema SCHEMA = new FileSchema(
        new SchemaResolver(new MinecraftSchemas(Map.of(), Map.of()), "26.1"),
        struct(field("group", new SchemaType.Any()), field("result", ITEM),
            field("items", new SchemaType.ListOf(ITEM))));

    @Test
    public void warnsAboutUnknownProperties() {
        String json = "{\"goup\": \"tools\"}";
        List<TextEditorDiagnostic> diagnostics = compute(SCHEMA, DocumentUri.fromPath(FILE), json);

        assertEquals(1, diagnostics.size());
        TextEditorDiagnostic diagnostic = diagnostics.getFirst();
        assertEquals(DiagnosticSeverity.WARNING, diagnostic.kind());
        assertEquals(JsonDiagnosticsProvider.UNKNOWN_PROPERTY, diagnostic.code());
        assertEquals("Unknown property 'goup'", diagnostic.message());
        assertEquals("\"goup\"", marked(json, diagnostic));
    }

    @Test
    public void reportsSyntaxErrorsWithoutASchema() {
        String json = "{\"a\": 1,}";
        for (DocumentUri uri : List.of(DocumentUri.fromPath(FILE), DocumentUri.virtual("generated", "/sword.json"))) {
            List<TextEditorDiagnostic> diagnostics = compute(null, uri, json);

            assertEquals(1, diagnostics.size());
            TextEditorDiagnostic diagnostic = diagnostics.getFirst();
            assertEquals(DiagnosticSeverity.ERROR, diagnostic.kind());
            assertEquals(JsonDiagnosticsProvider.SYNTAX_ERROR, diagnostic.code());
            assertEquals("Unexpected comma", diagnostic.message());
            assertEquals(",", marked(json, diagnostic));
        }

        assertEquals(List.of("}"), marked("}"));
    }

    @Test
    public void checksTheWholeDocument() {
        assertEquals(List.of("\"a\"", "\"b\"", "\"c\"", "\"d\""), marked("""
            {
              "a": {"ignored": 1},
              "result": {"id": 1, "b": 1},
              "items": [{"c": 1}, {"id": 1}, {"d": 1}]
            }
            """));
    }

    @Test
    public void acceptsNamesOfModLoadersAndNotes() {
        assertEquals(List.of(), marked("{\"neoforge:conditions\": [], \"_comment\": 1, \"__comment\": 1}"));
    }

    @Test
    public void acceptsExtrasInModels() {
        FileSchema model = modelSchema();
        String extras = "{\"groups\": [], \"texture_size\": [], \"render_type\": \"cutout\", \"elements\": [{\"name\": 1}]}";

        assertEquals(List.of(), marked(model, extras));
        assertEquals(List.of("\"parnet\"", "\"form\""),
            marked(model, "{\"parnet\": 1, \"groups\": [], \"elements\": [{\"form\": []}]}"));
        assertEquals(List.of("\"groups\"", "\"render_type\""), marked("{\"groups\": [], \"render_type\": 1}"));
    }

    @Test
    public void acceptsAnyPropertyNextToACustomModelLoader() {
        assertEquals(List.of("\"form\""), marked(modelSchema(),
            "{\"loader\": \"neoforge:obj\", \"flip_v\": true, \"elements\": [{\"form\": []}]}"));
    }

    @Test
    public void checksUnfinishedJson() {
        assertEquals(List.of("{", "\"goup\""), marked("{\"goup\": 1, \"result\": {"));
        assertEquals(List.of(), marked(""));
        assertEquals(List.of(), marked("  \n"));
    }

    @Test
    public void reportsNothingWithoutASchema() {
        assertEquals(List.of(), compute(null, DocumentUri.fromPath(FILE), "{\"goup\": 1}"));
        assertEquals(List.of(), compute(SCHEMA, DocumentUri.virtual("generated", "/sword.json"), "{\"goup\": 1}"));
    }

    private static FileSchema modelSchema() {
        SchemaType model = struct(field("parent", new SchemaType.Any()),
            field("elements", new SchemaType.ListOf(struct(field("from", new SchemaType.Any())))));
        var schemas = new MinecraftSchemas(Map.of(),
            Map.of("minecraft:resource", Map.of("model", new SchemaVariant(model, SchemaVersionRange.ALL))));
        SchemaType rootType = ResourceTypes.find(schemas, "26.1", Path.of("assets/mymod/models/item/sword.json"))
            .orElseThrow();
        return new FileSchema(new SchemaResolver(schemas, "26.1"), rootType);
    }

    private static List<String> marked(String json) {
        return marked(SCHEMA, json);
    }

    private static List<String> marked(FileSchema schema, String json) {
        return compute(schema, DocumentUri.fromPath(FILE), json).stream()
            .map(diagnostic -> marked(json, diagnostic)).toList();
    }

    private static String marked(String json, TextEditorDiagnostic diagnostic) {
        return json.substring(diagnostic.location().range().start, diagnostic.location().range().end);
    }

    private static List<TextEditorDiagnostic> compute(@Nullable FileSchema schema, DocumentUri uri, String json) {
        var provider = new JsonDiagnosticsProvider(file -> {
            assertEquals(FILE, file);
            return Optional.ofNullable(schema);
        });

        return provider.compute(new TextDocumentSnapshot(DocumentId.create(), uri, DocumentVersion.initial(), "json",
            json, StandardCharsets.UTF_8));
    }

    private static SchemaType struct(SchemaMember... members) {
        return new SchemaType.Struct(List.of(members));
    }

    private static SchemaMember field(String key, SchemaType type) {
        return new SchemaMember.Field(key, type, true, null, SchemaVersionRange.ALL);
    }
}
