package dev.railroadide.railroad.ide.completion;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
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
        return insertedText.equals("\"") || insertedText.equals(":") || insertedText.equals("/");
    }

    @Override
    public @Nullable CompletionResult compute(DocumentSnapshot snapshot, int triggerAt) {
        if (!(snapshot instanceof TextDocumentSnapshot document))
            return null;

        JsonNode root = JsonTreeParser.parse(document.text());
        if (root == null)
            return null;

        List<JsonNode> path = root.pathTo(triggerAt + 1);
        if (path.isEmpty() || !(path.getLast() instanceof JsonNode.StringNode string))
            return null;

        return document.uri().filePath().flatMap(schemas)
            .map(schema -> new CompletionResult(string.start() + 1, items(schema, path, string)))
            .orElse(null);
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
