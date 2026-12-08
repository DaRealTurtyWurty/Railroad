package dev.railroadide.railroad.ide.language.impl.json;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
     * Reads this node as an object.
     *
     * @return this node, or an empty optional if it is not an object
     */
    default Optional<ObjectNode> asObject() {
        return this instanceof ObjectNode object ? Optional.of(object) : Optional.empty();
    }

    /**
     * Reads this node as an array.
     *
     * @return this node, or an empty optional if it is not an array
     */
    default Optional<ArrayNode> asArray() {
        return this instanceof ArrayNode array ? Optional.of(array) : Optional.empty();
    }

    /**
     * Reads this node as a string.
     *
     * @return content of the string, or an empty optional if this node is not a string
     */
    default Optional<String> asString() {
        return this instanceof StringNode string ? Optional.of(string.value()) : Optional.empty();
    }

    /**
     * Reads this node as a number.
     *
     * @return exact number, or an empty optional if this node is not a number
     */
    default Optional<BigDecimal> asNumber() {
        if (!(this instanceof WordNode word))
            return Optional.empty();

        try {
            return Optional.of(new BigDecimal(word.text()));
        } catch (NumberFormatException _) {
            return Optional.empty();
        }
    }

    /**
     * Reads this node as a whole number.
     *
     * @return the number, or an empty optional if this node is not a number, has a fraction or does not fit an
     *         {@code int}
     */
    default Optional<Integer> asInt() {
        return asNumber().flatMap(number -> {
            try {
                return Optional.of(number.intValueExact());
            } catch (ArithmeticException _) {
                return Optional.empty();
            }
        });
    }

    /**
     * Reads this node as a number that can have a fraction.
     *
     * @return closest {@code double}, or an empty optional if this node is not a number or is too large
     */
    default Optional<Double> asDouble() {
        return asNumber().map(BigDecimal::doubleValue).filter(Double::isFinite);
    }

    /**
     * Reads this node as {@code true} or {@code false}.
     *
     * @return the value, or an empty optional if this node is neither
     */
    default Optional<Boolean> asBoolean() {
        return this instanceof WordNode word && (word.text().equals("true") || word.text().equals("false"))
            ? Optional.of(word.text().equals("true"))
            : Optional.empty();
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
         * Checks whether a property has a value of any type, including {@code null}.
         *
         * @param key name of the property
         * @return false if the property or its value is missing
         */
        public boolean has(String key) {
            return get(key) != null;
        }

        /**
         * Finds the value of a property. If the name is repeated, the last property counts.
         *
         * @param key name of the property
         * @return the value, or an empty optional if the property or its value is missing
         */
        public Optional<JsonNode> find(String key) {
            return Optional.ofNullable(get(key));
        }

        /**
         * Reads an object from a property.
         *
         * @param key name of the property
         * @return value, or an empty optional if it is missing or of another type
         */
        public Optional<ObjectNode> getObject(String key) {
            return find(key).flatMap(JsonNode::asObject);
        }

        /**
         * Reads an array from a property.
         *
         * @param key name of the property
         * @return value, or an empty optional if it is missing or of another type
         */
        public Optional<ArrayNode> getArray(String key) {
            return find(key).flatMap(JsonNode::asArray);
        }

        /**
         * Reads a string from a property.
         *
         * @param key name of the property
         * @return value, or an empty optional if it is missing or of another type
         */
        public Optional<String> getString(String key) {
            return find(key).flatMap(JsonNode::asString);
        }

        /**
         * Reads a string from a property, or uses a fallback.
         *
         * @param key name of the property
         * @param fallback value to use if the property is missing or of another type
         * @return value of the property or the fallback
         */
        public String getString(String key, String fallback) {
            return getString(key).orElse(fallback);
        }

        /**
         * Reads a whole number from a property.
         *
         * @param key name of the property
         * @return value, or an empty optional if it is missing or of another type
         */
        public Optional<Integer> getInt(String key) {
            return find(key).flatMap(JsonNode::asInt);
        }

        /**
         * Reads a whole number from a property, or uses a fallback.
         *
         * @param key name of the property
         * @param fallback value to use if the property is missing or of another type
         * @return value of the property or the fallback
         */
        public int getInt(String key, int fallback) {
            return getInt(key).orElse(fallback);
        }

        /**
         * Reads a number from a property.
         *
         * @param key name of the property
         * @return value, or an empty optional if it is missing or of another type
         */
        public Optional<Double> getDouble(String key) {
            return find(key).flatMap(JsonNode::asDouble);
        }

        /**
         * Reads a number from a property, or uses a fallback.
         *
         * @param key name of the property
         * @param fallback value to use if the property is missing or of another type
         * @return value of the property or the fallback
         */
        public double getDouble(String key, double fallback) {
            return getDouble(key).orElse(fallback);
        }

        /**
         * Reads {@code true} or {@code false} from a property.
         *
         * @param key name of the property
         * @return value, or an empty optional if it is missing or of another type
         */
        public Optional<Boolean> getBoolean(String key) {
            return find(key).flatMap(JsonNode::asBoolean);
        }

        /**
         * Reads {@code true} or {@code false} from a property, or uses a fallback.
         *
         * @param key name of the property
         * @param fallback value to use if the property is missing or of another type
         * @return value of the property or the fallback
         */
        public boolean getBoolean(String key, boolean fallback) {
            return getBoolean(key).orElse(fallback);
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
        /**
         * Finds an item by its position.
         *
         * @param index position of the item, starting at 0
         * @return the item, or an empty optional if the array has no such position
         */
        public Optional<JsonNode> find(int index) {
            return index >= 0 && index < items.size() ? Optional.of(items.get(index)) : Optional.empty();
        }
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
