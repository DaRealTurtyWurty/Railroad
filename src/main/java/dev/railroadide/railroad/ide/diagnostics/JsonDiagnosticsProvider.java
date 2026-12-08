package dev.railroadide.railroad.ide.diagnostics;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonSyntaxError;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.Location;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaValues;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Reports the first syntax error in a JSON document, and names and values that do not fit its schema.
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
    /**
     * Code of an object without a property that the schema requires.
     */
    public static final String MISSING_PROPERTY = "JSON_MISSING_PROPERTY";
    /**
     * Code of a value that does not fit the schema.
     */
    public static final String WRONG_VALUE = "JSON_WRONG_VALUE";
    private static final String SOURCE = "railroad:json";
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
        JsonNode node = path.getLast();
        if (node instanceof JsonNode.ObjectNode object && hasCustomType(object))
            return;

        String problem = SchemaValues.findProblem(schema, path);
        if (problem != null) {
            JsonNode marked = node instanceof JsonNode.ObjectNode || node instanceof JsonNode.ArrayNode
                ? nameOrSelf(path)
                : node;
            diagnostics.add(warning(document, marked, WRONG_VALUE, problem));
            return;
        }

        if (node instanceof JsonNode.ObjectNode object) {
            checkNames(document, schema, path, object, diagnostics);
            for (JsonNode.Property property : object.properties()) {
                if (property.value() != null) {
                    check(document, schema, append(path, property.value()), diagnostics);
                }
            }
        } else if (node instanceof JsonNode.ArrayNode array) {
            for (JsonNode item : array.items()) {
                check(document, schema, append(path, item), diagnostics);
            }
        }
    }

    private static void checkNames(
        TextDocumentSnapshot document,
        FileSchema schema,
        List<JsonNode> path,
        JsonNode.ObjectNode object,
        List<EditorDiagnostic.TextEditorDiagnostic> diagnostics
    ) {
        for (JsonNode.Property property : schema.resolver().unknownProperties(schema.rootType(), path)) {
            JsonNode.StringNode key = property.key();
            if (!isExtra(schema, path, key.value())) {
                diagnostics.add(warning(document, key, UNKNOWN_PROPERTY, "Unknown property '" + key.value() + "'"));
            }
        }

        List<String> missing = schema.resolver().missingProperties(schema.rootType(), path);
        if (object.closed() && !missing.isEmpty()) {
            diagnostics.add(warning(document, nameOrSelf(path), MISSING_PROPERTY,
                (missing.size() == 1 ? "Missing property '" : "Missing properties '")
                    + String.join("', '", missing) + "'"));
        }
    }

    private static List<JsonNode> append(List<JsonNode> path, JsonNode child) {
        List<JsonNode> childPath = new ArrayList<>(path);
        childPath.add(child);
        return childPath;
    }

    private static JsonNode nameOrSelf(List<JsonNode> path) {
        JsonNode node = path.getLast();
        if (path.size() > 1 && path.get(path.size() - 2) instanceof JsonNode.ObjectNode parent) {
            for (JsonNode.Property property : parent.properties()) {
                if (property.value() == node)
                    return property.key();
            }
        }

        return node;
    }

    /**
     * Mod loaders replace the contents of some objects if they have a property such as
     * {@code neoforge:ingredient_type} or {@code fabric:type}.
     */
    private static boolean hasCustomType(JsonNode.ObjectNode object) {
        return object.properties().stream().map(property -> property.key().value())
            .anyMatch(name -> name.contains(":") && !name.startsWith("minecraft:") && name.endsWith("type"));
    }

    private static boolean isExtra(FileSchema schema, List<JsonNode> path, String name) {
        if (name.contains(":") || name.startsWith("_"))
            return true;

        String type = schema.resourceType().orElse("");
        if (type.startsWith("tag/"))
            return name.equals("remove");

        if (!type.equals("model"))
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
        boolean isContainer = node instanceof JsonNode.ObjectNode || node instanceof JsonNode.ArrayNode;
        return new EditorDiagnostic.TextEditorDiagnostic(
            Location.TextLocation.from(document, node.start(), isContainer ? node.start() + 1 : node.end()),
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
