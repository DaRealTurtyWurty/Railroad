package dev.railroadide.railroad.ide.language.impl.json;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Reads JSON that can be unfinished or invalid, as it is while someone is typing it.
 */
public final class JsonTreeParser {
    private static final int MAX_DEPTH = 512;
    private final String text;
    private int position;
    private int depth;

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
        if (depth == MAX_DEPTH)
            return null;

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

        return position == start ? null : new JsonNode.WordNode(text.substring(start, position), start, position);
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
            default -> escaped;
        };
    }

    private char readUnicode() {
        int end = position + 4;
        if (end > text.length())
            return 'u';

        try {
            char character = (char) HexFormat.fromHexDigits(text, position, end);
            position = end;
            return character;
        } catch (IllegalArgumentException _) {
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

            JsonNode item = readValue();
            if (item == null) {
                position++;
            } else {
                items.add(item);
            }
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

            if (isAt('"')) {
                properties.add(readProperty());
            } else {
                position++;
            }
        }

        return new JsonNode.ObjectNode(properties, start, position, closed);
    }

    private JsonNode.Property readProperty() {
        JsonNode.StringNode key = readString();
        skipWhitespace();
        if (!isAt(':'))
            return new JsonNode.Property(key, null);

        position++;
        JsonNode value = readValue();
        skipWhitespace();
        if (value instanceof JsonNode.StringNode && isAt(':')) {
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
