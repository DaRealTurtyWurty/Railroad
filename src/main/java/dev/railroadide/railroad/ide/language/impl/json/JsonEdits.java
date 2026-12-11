package dev.railroadide.railroad.ide.language.impl.json;

import com.google.gson.JsonPrimitive;
import dev.railroadide.railroad.ide.sst.document.api.TextRange;
import dev.railroadide.railroad.plugin.spi.editor.TextReplacement;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Creates localized edits against the original JSON source.
 */
public final class JsonEdits {
    private static final Pattern CLOSING_LINE = Pattern.compile("(\\R)([ \\t]*)\\z");

    private JsonEdits() {
    }

    /**
     * Replaces the last value with the given name, or appends a member using the object's existing spacing.
     * An empty multiline object uses a tab if its closing indentation contains tabs, otherwise two spaces.
     *
     * @param source the exact text from which the object was parsed
     * @param object object to edit
     * @param name   unescaped property name
     * @param value  integer to write
     * @return one replacement, or empty if the existing value is not an integer or insertion requires fixing the object
     */
    public static Optional<TextReplacement> setIntProperty(
        String source,
        JsonNode.ObjectNode object,
        String name,
        int value
    ) {
        String number = Integer.toString(value);
        JsonNode existing = object.get(name);
        if (existing != null)
            return existing.asInt()
                .map(_ -> new TextReplacement(new TextRange(existing.start(), existing.end()), number));

        if (!object.closed() || JsonTreeParser.findError(source.substring(object.start(), object.end())) != null)
            return Optional.empty();

        String key = new JsonPrimitive(name).toString();
        List<JsonNode.Property> properties = object.properties();
        if (properties.isEmpty())
            return Optional.of(insertFirstProperty(source, object, key, number));

        JsonNode.Property last = properties.getLast();
        String colon = source.substring(last.key().end(), last.value().start());
        String separator;
        if (properties.size() > 1) {
            JsonNode.Property previous = properties.get(properties.size() - 2);
            separator = source.substring(previous.value().end(), last.key().start());
        } else {
            String leading = source.substring(object.start() + 1, last.key().start());
            separator = "," + (leading.isEmpty() && colon.equals(": ") ? " " : leading);
        }

        int offset = last.value().end();
        return Optional.of(new TextReplacement(new TextRange(offset, offset), separator + key + colon + number));
    }

    private static TextReplacement insertFirstProperty(
        String source,
        JsonNode.ObjectNode object,
        String key,
        String number
    ) {
        int close = object.end() - 1;
        String padding = source.substring(object.start() + 1, close);
        Matcher closingLine = CLOSING_LINE.matcher(padding);
        String member;
        if (closingLine.find()) {
            String indent = closingLine.group(2).contains("\t") ? "\t" : "  ";
            member = indent + key + ": " + number + closingLine.group();
        } else {
            member = key + (padding.isEmpty() ? ":" : ": ") + number + padding;
        }

        return new TextReplacement(new TextRange(close, close), member);
    }
}
