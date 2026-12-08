package dev.railroadide.railroad.ide.diagnostics;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonSyntaxError;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.Location;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.DispatchKey;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Reports the first syntax error in a JSON document, and properties that its schema does not have.
 */
public final class JsonDiagnosticsProvider implements DiagnosticsProvider<EditorDiagnostic.TextEditorDiagnostic> {
    /**
     * Code of a JSON syntax error.
     */
    public static final String SYNTAX_ERROR = "JSON_SYNTAX_ERROR";
    /**
     * Code of a property that the schema does not have.
     */
    public static final String UNKNOWN_PROPERTY = "JSON_UNKNOWN_PROPERTY";
    private static final String SOURCE = "railroad:json";
    private static final SchemaType MODEL = new SchemaType.Dispatch("minecraft:resource",
        new DispatchKey.Fixed("model"));
    private static final Set<String> BLOCKBENCH_NAMES = Set.of("color", "credit", "format_version", "groups", "name",
        "texture_size");
    private static final Set<String> MOD_LOADER_NAMES = Set.of("forge_data", "loader", "neoforge_data", "render_type",
        "transform", "visibility");

    private final Function<Path, Optional<FileSchema>> schemas;

    /**
     * Creates a provider.
     *
     * @param schemas finds the schema of a file, or an empty optional to check only its syntax
     */
    public JsonDiagnosticsProvider(Function<Path, Optional<FileSchema>> schemas) {
        this.schemas = schemas;
    }

    @Override
    public @NotNull List<EditorDiagnostic.TextEditorDiagnostic> compute(DocumentSnapshot snapshot) {
        if (!(snapshot instanceof TextDocumentSnapshot document))
            return List.of();

        List<EditorDiagnostic.TextEditorDiagnostic> diagnostics = new ArrayList<>();
        JsonSyntaxError error = JsonTreeParser.findError(document.text());
        if (error != null) {
            diagnostics.add(new EditorDiagnostic.TextEditorDiagnostic(
                Location.TextLocation.from(document, error.start(), error.end()),
                DiagnosticSeverity.ERROR,
                SYNTAX_ERROR,
                error.message(),
                SOURCE,
                DiagnosticOrigin.SYNTAX,
                Set.of(),
                List.of(),
                null));
        }

        JsonNode root = JsonTreeParser.parse(document.text());
        if (root == null)
            return diagnostics;

        document.uri().filePath().flatMap(schemas)
            .ifPresent(schema -> check(document, schema, List.of(root), diagnostics));
        return diagnostics;
    }

    private static void check(
        TextDocumentSnapshot document,
        FileSchema schema,
        List<JsonNode> path,
        List<EditorDiagnostic.TextEditorDiagnostic> diagnostics
    ) {
        for (JsonNode.Property property : schema.resolver().unknownProperties(schema.rootType(), path)) {
            JsonNode.StringNode key = property.key();
            if (!isExtra(schema, path, key.value())) {
                diagnostics.add(warning(document, key, UNKNOWN_PROPERTY, "Unknown property '" + key.value() + "'"));
            }
        }

        for (JsonNode child : path.getLast().children()) {
            List<JsonNode> childPath = new ArrayList<>(path);
            childPath.add(child);
            check(document, schema, childPath, diagnostics);
        }
    }

    private static boolean isExtra(FileSchema schema, List<JsonNode> path, String name) {
        if (name.contains(":") || name.startsWith("_"))
            return true;

        if (!schema.rootType().equals(MODEL))
            return false;

        // A custom model loader can read any property of the model.
        boolean hasLoader = path.size() == 1 && path.getFirst() instanceof JsonNode.ObjectNode model
            && model.get("loader") != null;
        return hasLoader || BLOCKBENCH_NAMES.contains(name) || MOD_LOADER_NAMES.contains(name);
    }

    private static EditorDiagnostic.TextEditorDiagnostic warning(
        TextDocumentSnapshot document,
        JsonNode node,
        String code,
        String message
    ) {
        return new EditorDiagnostic.TextEditorDiagnostic(
            Location.TextLocation.from(document, node.start(), node.end()),
            DiagnosticSeverity.WARNING,
            code,
            message,
            SOURCE,
            DiagnosticOrigin.SEMANTIC,
            Set.of(),
            List.of(),
            null);
    }
}
