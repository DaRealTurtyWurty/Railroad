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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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

    @Test
    public void warnsAboutMissingProperties() {
        SchemaType result = struct(required("id"), required("count"));
        var schema = new FileSchema(SCHEMA.resolver(),
            struct(required("type"), field("result", result), field("items", new SchemaType.ListOf(result))));
        String json = "{\"result\": {\"id\": 1}, \"items\": [{}]}";
        List<TextEditorDiagnostic> diagnostics = compute(schema, DocumentUri.fromPath(FILE), json);

        assertEquals(List.of("Missing property 'type'", "Missing property 'count'", "Missing properties 'id', 'count'"),
            diagnostics.stream().map(TextEditorDiagnostic::message).toList());
        assertEquals(List.of("{", "\"result\"", "{"), marked(schema, json));
        for (TextEditorDiagnostic diagnostic : diagnostics) {
            assertEquals(DiagnosticSeverity.WARNING, diagnostic.kind());
            assertEquals(JsonDiagnosticsProvider.MISSING_PROPERTY, diagnostic.code());
        }

        assertEquals(List.of(JsonDiagnosticsProvider.SYNTAX_ERROR),
            compute(schema, DocumentUri.fromPath(FILE), "{").stream().map(TextEditorDiagnostic::code).toList());
    }

    @Test
    public void warnsAboutWrongValues() {
        var schema = new FileSchema(SCHEMA.resolver(), struct(field("group", new SchemaType.Text(null)),
            field("result", ITEM), field("names", new SchemaType.ListOf(new SchemaType.Text(null)))));
        String json = "{\"group\": {\"ignored\": 1}, \"result\": 5, \"names\": [\"a\", true, []]}";
        List<TextEditorDiagnostic> diagnostics = compute(schema, DocumentUri.fromPath(FILE), json);

        assertEquals(List.of("\"group\"", "5", "true", "["), marked(schema, json));
        assertEquals(List.of("Expected a string", "Expected an object", "Expected a string", "Expected a string"),
            diagnostics.stream().map(TextEditorDiagnostic::message).toList());
        for (TextEditorDiagnostic diagnostic : diagnostics) {
            assertEquals(DiagnosticSeverity.WARNING, diagnostic.kind());
            assertEquals(JsonDiagnosticsProvider.WRONG_VALUE, diagnostic.code());
        }
    }

    @Test
    public void skipsObjectsWithTypesOfModLoaders() {
        var schema = new FileSchema(SCHEMA.resolver(), struct(field("result", struct(required("id")))));

        assertEquals(List.of(),
            marked(schema, "{\"result\": {\"neoforge:ingredient_type\": \"neoforge:compound\", \"children\": []}}"));
        assertEquals(List.of(), marked(schema, "{\"result\": {\"fabric:type\": \"fabric:any\", \"a\": []}}"));
        assertEquals(List.of("\"result\""), marked(schema, "{\"result\": {\"neoforge:conditions\": []}}"));
    }

    @Test
    public void acceptsRemovedEntriesInTags() {
        var schemas = new MinecraftSchemas(
            Map.of("::java::data::tag::Tag", new SchemaVariant(new SchemaType.Template(List.of("E"),
                struct(field("values", new SchemaType.ListOf(new SchemaType.Reference("E"))))),
                SchemaVersionRange.ALL)),
            Map.of("minecraft:resource", Map.of()));
        SchemaType rootType = ResourceTypes.find(schemas, "26.1", Path.of("data/mymod/tags/item/swords.json"))
            .orElseThrow();
        var schema = new FileSchema(
            new SchemaResolver(schemas, Map.of("item", Set.of("stick")), "26.1"), rootType);

        assertEquals(List.of("\"stik\"", "5", "\"vales\""), marked(schema, "{\"values\": [\"stick\", \"stik\", "
            + "\"#minecraft:swords\", \"mymod:a\", 5], \"remove\": [], \"vales\": []}").stream()
            .sorted(Comparator.comparing("\"stik\"5\"vales\""::indexOf)).toList());
    }

    private static SchemaMember required(String key) {
        return new SchemaMember.Field(key, new SchemaType.Any(), false, null, SchemaVersionRange.ALL);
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
