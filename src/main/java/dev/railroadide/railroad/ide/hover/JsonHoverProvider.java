package dev.railroadide.railroad.ide.hover;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import dev.railroadide.railroad.minecraft.json.SchemaValues;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Describes the properties and fixed values of JSON files that have a known schema.
 */
public final class JsonHoverProvider implements HoverProvider {
    private static final Pattern LINK = Pattern.compile("\\[([^]]+)]\\([^)]+\\)");

    private final Function<Path, Optional<FileSchema>> schemas;

    /**
     * Creates a provider.
     *
     * @param schemas finds the schema of a file, or an empty optional if it has none
     */
    public JsonHoverProvider(Function<Path, Optional<FileSchema>> schemas) {
        this.schemas = schemas;
    }

    @Override
    public @Nullable HoverInfo compute(DocumentSnapshot snapshot, int offset) {
        if (!(snapshot instanceof TextDocumentSnapshot document))
            return null;

        JsonNode root = JsonTreeParser.parse(document.text());
        if (root == null)
            return null;

        List<JsonNode> path = root.pathTo(offset + 1);
        if (path.isEmpty() || path.getLast().start() > offset
            || !(path.getLast() instanceof JsonNode.StringNode string))
            return null;

        FileSchema schema = document.uri().filePath().flatMap(schemas).orElse(null);
        if (schema == null)
            return null;

        List<JsonNode> parentPath = path.subList(0, path.size() - 1);
        if (!parentPath.isEmpty() && parentPath.getLast() instanceof JsonNode.ObjectNode object) {
            for (JsonNode.Property property : object.properties()) {
                if (property.key() == string)
                    return describeProperty(schema, parentPath, property);
            }
        }

        return describeValue(schema, path, string);
    }

    private static @Nullable HoverInfo describeProperty(
        FileSchema schema,
        List<JsonNode> parentPath,
        JsonNode.Property property
    ) {
        JsonNode.StringNode key = property.key();
        List<SchemaMember.Field> fields = schema.resolver().fields(schema.rootType(), parentPath).stream()
            .filter(field -> field.key().equals(key.value())).toList();
        if (fields.isEmpty())
            return null;

        List<String> paragraphs = new ArrayList<>();
        String necessity = fields.stream().allMatch(SchemaMember.Field::optional) ? "Optional" : "Required";
        if (property.value() == null) {
            paragraphs.add(necessity);
        } else {
            List<JsonNode> valuePath = new ArrayList<>(parentPath);
            valuePath.add(property.value());
            paragraphs.add(necessity + ", "
                + SchemaValues.describe(schema.resolver().formsAt(schema.rootType(), valuePath)));
        }

        fields.stream().map(SchemaMember.Field::docs).filter(docs -> docs != null && !docs.isBlank()).distinct()
            .map(JsonHoverProvider::plainText).forEach(paragraphs::add);
        return new HoverInfo(key.start(), key.end(), key.value(), String.join("\n\n", paragraphs));
    }

    private static @Nullable HoverInfo describeValue(
        FileSchema schema,
        List<JsonNode> path,
        JsonNode.StringNode string
    ) {
        for (SchemaType form : schema.resolver().formsAt(schema.rootType(), path)) {
            if (form instanceof SchemaType.Literal literal && literal.docs() != null && !literal.docs().isBlank()
                && SchemaValues.isEqual(literal.value(), string))
                return new HoverInfo(string.start(), string.end(), string.value(), plainText(literal.docs()));
        }

        return null;
    }

    private static String plainText(String markdown) {
        return LINK.matcher(markdown).replaceAll("$1").replace("`", "").replace("**", "").strip();
    }
}
