package dev.railroadide.railroad.ide.language.impl.json;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A value or property name in JSON that can be unfinished, with its position in the text.
 */
public sealed interface JsonNode {
    /**
     * Returns where this node starts.
     *
     * @return offset of the first character
     */
    int start();

    /**
     * Returns where this node ends.
     *
     * @return offset after the last character
     */
    int end();

    /**
     * Returns whether this node has its closing quote or bracket.
     *
     * @return false if it is missing, and always for nodes that do not have one
     */
    boolean closed();

    /**
     * Returns whether text typed at an offset would become part of this node.
     *
     * @param offset offset in the text
     * @return whether the offset is inside this node, or at the end of a node that is not closed
     */
    default boolean contains(int offset) {
        return start() < offset && (closed() ? offset < end() : offset <= end());
    }

    /**
     * Lists the nodes directly inside this one.
     *
     * @return items of an array, or names and values of the properties of an object, in the order of the text
     */
    default List<JsonNode> children() {
        return switch (this) {
            case ObjectNode object -> {
                List<JsonNode> children = new ArrayList<>();
                for (Property property : object.properties()) {
                    children.add(property.key());
                    if (property.value() != null) {
                        children.add(property.value());
                    }
                }

                yield children;
            }

            case ArrayNode array -> array.items();
            case StringNode _,WordNode _ -> List.of();
        };
    }

    /**
     * Finds the nodes that contain an offset.
     *
     * @param offset offset in the text
     * @return nodes from this one to the innermost, or an empty list if this node does not contain the offset
     */
    default List<JsonNode> pathTo(int offset) {
        List<JsonNode> path = new ArrayList<>();
        if (contains(offset)) {
            path.add(this);
            for (JsonNode child : children()) {
                path.addAll(child.pathTo(offset));
            }
        }

        return path;
    }

    /**
     * An object.
     *
     * @param properties properties in the order of the text, which can repeat a name
     * @param start offset of the opening bracket
     * @param end offset after the last character
     * @param closed whether the closing bracket is present
     */
    record ObjectNode(List<Property> properties, int start, int end, boolean closed) implements JsonNode {
        /**
         * Finds the value of a property. If the name is repeated, the last property counts.
         *
         * @param key name of the property
         * @return the value, or null if the property or its value is missing
         */
        public @Nullable JsonNode get(String key) {
            JsonNode value = null;
            for (Property property : properties) {
                if (property.key().value().equals(key)) {
                    value = property.value();
                }
            }

            return value;
        }

        /**
         * Finds the name of the property that has a value.
         *
         * @param value the value itself, rather than one equal to it
         * @return name of the property, or null if the node is not the value of a property of this object
         */
        public @Nullable String keyOf(JsonNode value) {
            for (Property property : properties) {
                if (property.value() == value)
                    return property.key().value();
            }

            return null;
        }
    }

    /**
     * An array.
     *
     * @param items items in the order of the text
     * @param start offset of the opening bracket
     * @param end offset after the last character
     * @param closed whether the closing bracket is present
     */
    record ArrayNode(List<JsonNode> items, int start, int end, boolean closed) implements JsonNode {
    }

    /**
     * A string, or the name of a property.
     *
     * @param value content with escapes replaced
     * @param start offset of the opening quote
     * @param end offset after the last character
     * @param closed whether the closing quote is present
     */
    record StringNode(String value, int start, int end, boolean closed) implements JsonNode {
    }

    /**
     * Text without quotes, such as a number, {@code true}, or the start of one.
     *
     * @param text the text as written
     * @param start offset of the first character
     * @param end offset after the last character
     */
    record WordNode(String text, int start, int end) implements JsonNode {
        @Override
        public boolean closed() {
            return false;
        }
    }

    /**
     * A property of an object.
     *
     * @param key name of the property
     * @param value value of the property, or null if it is missing
     */
    record Property(StringNode key, @Nullable JsonNode value) {
    }
}
