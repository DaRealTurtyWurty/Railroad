package dev.railroadide.railroad.ide.completion;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Completes property names and values in JSON files that have a known schema.
 */
public final class JsonCompletionProvider implements CompletionProvider {
    private static final List<CompletionItem> BOOLEANS = List.of(CompletionItem.keyword("true"),
        CompletionItem.keyword("false"));

    private final Function<Path, Optional<FileSchema>> schemas;

    /**
     * Creates a provider.
     *
     * @param schemas finds the schema of a file, or an empty optional if it has none
     */
    public JsonCompletionProvider(Function<Path, Optional<FileSchema>> schemas) {
        this.schemas = schemas;
    }

    @Override
    public boolean shouldTrigger(String linePrefix, String insertedText) {
        return switch (insertedText) {
            case "\"", ":", "/", "#" -> true;
            case "t", "f" -> linePrefix.stripTrailing().endsWith(":");
            default -> false;
        };
    }

    @Override
    public @Nullable CompletionResult compute(DocumentSnapshot snapshot, int triggerAt) {
        if (!(snapshot instanceof TextDocumentSnapshot document))
            return null;

        JsonNode root = JsonTreeParser.parse(document.text());
        if (root == null)
            return null;

        List<JsonNode> path = root.pathTo(triggerAt + 1);
        if (path.isEmpty())
            return null;

        if (path.getLast() instanceof JsonNode.WordNode word)
            return document.uri().filePath().flatMap(schemas).filter(schema -> acceptsBoolean(schema, path))
                .map(_ -> new CompletionResult(word.start(), BOOLEANS))
                .orElse(null);

        if (!(path.getLast() instanceof JsonNode.StringNode string))
            return null;

        return document.uri().filePath().flatMap(schemas)
            .map(schema -> new CompletionResult(string.start() + 1, items(schema, path, string)))
            .orElse(null);
    }

    private static boolean acceptsBoolean(FileSchema schema, List<JsonNode> path) {
        return schema.resolver().formsAt(schema.rootType(), path).stream().anyMatch(SchemaType.Bool.class::isInstance);
    }

    private static List<CompletionItem> items(FileSchema schema, List<JsonNode> path, JsonNode.StringNode string) {
        List<String> choices = schema.resolver().choices(schema.rootType(), path);
        List<JsonNode> parentPath = path.subList(0, path.size() - 1);
        if (parentPath.isEmpty() || !(parentPath.getLast() instanceof JsonNode.ObjectNode object)
            || object.keyOf(string) != null)
            return choices.stream().distinct().map(CompletionItem::keyword).toList();

        Set<String> names = new LinkedHashSet<>();
        for (SchemaMember.Field field : schema.resolver().fields(schema.rootType(), parentPath)) {
            names.add(field.key());
        }

        names.addAll(choices);
        for (JsonNode.Property property : object.properties()) {
            if (property.key() != string) {
                names.remove(property.key().value());
            }
        }

        return names.stream().map(name -> CompletionItem.field(name, "", false)).toList();
    }
}
