package dev.railroadide.railroad.ide.language.impl.json;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads JSON that can be unfinished or invalid, as it is while someone is typing it.
 */
public final class JsonTreeParser {
    private static final int MAX_DEPTH = 512;
    private static final Pattern WORD = Pattern
        .compile("true|false|null|-?(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?");

    private final String text;
    private int position;
    private int depth;
    private @Nullable JsonSyntaxError error;

    private JsonTreeParser(String text) {
        this.text = text;
    }

    /**
     * Reads the first value in a text. Mistakes such as missing brackets, quotes, commas and values are tolerated, and
     * whatever cannot be read is left out.
     *
     * @param text JSON to read
     * @return the value, or null if the text does not start with one
     */
    public static @Nullable JsonNode parse(String text) {
        return new JsonTreeParser(text).readValue();
    }

    /**
     * Finds the first mistake in a text.
     *
     * @param text JSON to check
     * @return the mistake, or null if the text is valid or blank
     */
    public static @Nullable JsonSyntaxError findError(String text) {
        if (text.isBlank())
            return null;

        var parser = new JsonTreeParser(text);
        if (parser.readValue() == null) {
            parser.report("Expected a value");
        }

        parser.skipWhitespace();
        if (parser.position < text.length()) {
            parser.report("Expected the end of the file");
        }

        return parser.error;
    }

    private void report(String message) {
        report(position, position + 1, message);
    }

    private void report(int start, int end, String message) {
        if (error != null)
            return;

        int textEnd = text.stripTrailing().length();
        error = start < textEnd
            ? new JsonSyntaxError(start, end, message)
            : new JsonSyntaxError(textEnd - 1, textEnd, message);
    }

    private @Nullable JsonNode readValue() {
        skipWhitespace();
        if (position >= text.length())
            return null;

        return switch (text.charAt(position)) {
            case '{', '[' -> readContainer();
            case '"' -> readString();
            default -> readWord();
        };
    }

    private @Nullable JsonNode readContainer() {
        if (depth == MAX_DEPTH) {
            report("Too many nested values");
            return null;
        }

        depth++;
        JsonNode container = text.charAt(position) == '{' ? readObject() : readArray();
        depth--;
        return container;
    }

    private JsonNode.@Nullable WordNode readWord() {
        int start = position;
        while (position < text.length() && !Character.isWhitespace(text.charAt(position))
            && ",:{}[]\"".indexOf(text.charAt(position)) < 0) {
            position++;
        }

        if (position == start)
            return null;

        String word = text.substring(start, position);
        if (!WORD.matcher(word).matches()) {
            report(start, position, "'" + word + "' is not a valid value");
        }

        return new JsonNode.WordNode(word, start, position);
    }

    private JsonNode.StringNode readString() {
        boolean closed = false;
        int start = position++;
        var value = new StringBuilder();
        while (!isAtLineEnd()) {
            char current = text.charAt(position++);
            if (current == '"') {
                closed = true;
                break;
            }

            value.append(current == '\\' && !isAtLineEnd() ? readEscape() : current);
        }

        if (!closed) {
            report(start, position, "Missing closing quote");
        }

        return new JsonNode.StringNode(value.toString(), start, position, closed);
    }

    private char readEscape() {
        char escaped = text.charAt(position++);
        return switch (escaped) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'u' -> readUnicode();
            case '"', '\\', '/' -> escaped;
            default -> {
                report(position - 2, position, "Invalid escape");
                yield escaped;
            }
        };
    }

    private char readUnicode() {
        int end = position + 4;
        try {
            char character = (char) HexFormat.fromHexDigits(text, position, end);
            position = end;
            return character;
        } catch (IllegalArgumentException | IndexOutOfBoundsException _) {
            report(position - 2, position, "Invalid escape");
            return 'u';
        }
    }

    private JsonNode.ArrayNode readArray() {
        boolean closed = false;
        int start = position++;
        List<JsonNode> items = new ArrayList<>();
        while (true) {
            skipWhitespace();
            if (position >= text.length() || isAt('}'))
                break;

            if (isAt(']')) {
                position++;
                closed = true;
                break;
            }

            readComma(items.isEmpty());
            if (isAtContainerEnd())
                continue;

            JsonNode item = readValue();
            if (item == null) {
                report("Expected a value");
                position++;
            } else {
                items.add(item);
            }
        }

        if (!closed) {
            report(start, start + 1, "Missing closing ']'");
        }

        return new JsonNode.ArrayNode(items, start, position, closed);
    }

    private JsonNode.ObjectNode readObject() {
        boolean closed = false;
        int start = position++;
        List<JsonNode.Property> properties = new ArrayList<>();
        while (true) {
            skipWhitespace();
            if (position >= text.length() || isAt(']'))
                break;

            if (isAt('}')) {
                position++;
                closed = true;
                break;
            }

            readComma(properties.isEmpty());
            if (isAtContainerEnd())
                continue;

            if (isAt('"')) {
                properties.add(readProperty());
            } else {
                report("Expected a property name in quotes");
                position++;
            }
        }

        if (!closed) {
            report(start, start + 1, "Missing closing '}'");
        }

        return new JsonNode.ObjectNode(properties, start, position, closed);
    }

    private void readComma(boolean first) {
        if (!isAt(',')) {
            if (!first) {
                report("Expected a comma");
            }

            return;
        }

        int comma = position++;
        skipWhitespace();
        if (first || isAt('}') || isAt(']')) {
            report(comma, comma + 1, "Unexpected comma");
        }
    }

    private boolean isAtContainerEnd() {
        return position >= text.length() || isAt('}') || isAt(']');
    }

    private JsonNode.Property readProperty() {
        JsonNode.StringNode key = readString();
        skipWhitespace();
        if (!isAt(':')) {
            report("Expected a colon");
            return new JsonNode.Property(key, null);
        }

        position++;
        JsonNode value = readValue();
        if (value == null) {
            report("Expected a value");
        }

        skipWhitespace();
        if (value instanceof JsonNode.StringNode && isAt(':')) {
            report(value.start(), value.end(), "Expected a value before the next property");
            position = value.start();
            value = null;
        }

        return new JsonNode.Property(key, value);
    }

    private boolean isAt(char expected) {
        return position < text.length() && text.charAt(position) == expected;
    }

    private boolean isAtLineEnd() {
        return position >= text.length() || text.charAt(position) == '\n' || text.charAt(position) == '\r';
    }

    private void skipWhitespace() {
        while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
            position++;
        }
    }
}
