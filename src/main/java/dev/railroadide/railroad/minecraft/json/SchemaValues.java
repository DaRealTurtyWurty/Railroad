package dev.railroadide.railroad.minecraft.json;

import com.google.gson.JsonPrimitive;
import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Compares the values in a document with the types in its schema.
 */
public final class SchemaValues {
    private static final int MAX_DESCRIPTIONS = 8;

    private SchemaValues() {
    }

    /**
     * Finds out why a value does not fit its schema. This does not look at the contents of objects and lists.
     *
     * @param schema schema of the document
     * @param path nodes from the root of the document to the value
     * @return description of the problem, or null if the value fits or the schema does not know what fits
     */
    public static @Nullable String findProblem(FileSchema schema, List<JsonNode> path) {
        JsonNode value = path.getLast();
        List<SchemaType> forms = schema.resolver().formsAt(schema.rootType(), path);
        if (forms.isEmpty() || value instanceof JsonNode.WordNode word && !isBoolean(word) && readNumber(word) == null)
            return null;

        if (forms.stream().noneMatch(form -> accepts(form, value)))
            return "Expected " + describe(forms);

        if (value instanceof JsonNode.StringNode string) {
            String registry = null;
            for (SchemaType form : forms) {
                if (!accepts(form, value))
                    continue;

                if (!(form instanceof SchemaType.Text text) || text.registry() == null
                    || !isMissing(schema.resolver(), text, string.value()))
                    return null;

                registry = text.registry();
            }

            return "Unknown " + registry + " '" + string.value() + "'";
        }

        return null;
    }

    private static boolean isMissing(SchemaResolver resolver, SchemaType.Text text, String id) {
        return switch (text.tags()) {
            case NONE -> resolver.isMissingId(text.registry(), id);
            case ALLOWED -> !id.startsWith("#") && resolver.isMissingId(text.registry(), id);
            case REQUIRED, IMPLICIT -> false;
        };
    }

    private static boolean accepts(SchemaType form, JsonNode value) {
        return switch (form) {
            case SchemaType.Struct _ -> value instanceof JsonNode.ObjectNode;
            case SchemaType.ListOf _ -> value instanceof JsonNode.ArrayNode;
            case SchemaType.Text _ -> value instanceof JsonNode.StringNode;
            case SchemaType.Bool _ -> value instanceof JsonNode.WordNode word && isBoolean(word);
            case SchemaType.Numeric numeric -> value instanceof JsonNode.WordNode word && accepts(numeric, word);
            // Mods can add their own values to the fixed ones of the game.
            case SchemaType.Literal literal -> isEqual(literal.value(), value)
                || literal.value().isString() && value instanceof JsonNode.StringNode string
                    && withoutNamespace(string.value()).contains(":");
            default -> true;
        };
    }

    private static boolean accepts(SchemaType.Numeric numeric, JsonNode.WordNode word) {
        BigDecimal number = readNumber(word);
        return number != null
            && (!numeric.whole() || number.signum() == 0 || number.stripTrailingZeros().scale() <= 0)
            && (numeric.min() == null || number.doubleValue() >= numeric.min())
            && (numeric.max() == null || number.doubleValue() <= numeric.max());
    }

    /**
     * Compares a value in a document with a fixed one.
     *
     * @param expected value from a {@link SchemaType.Literal}
     * @param value value in the document
     * @return whether they are equal, where the {@code minecraft} namespace can be left out
     */
    public static boolean isEqual(JsonPrimitive expected, JsonNode value) {
        return switch (value) {
            case JsonNode.StringNode string -> expected.isString()
                && withoutNamespace(string.value()).equals(withoutNamespace(expected.getAsString()));
            case JsonNode.WordNode word when expected.isNumber() -> {
                BigDecimal number = readNumber(word);
                yield number != null && number.compareTo(expected.getAsBigDecimal()) == 0;
            }

            case JsonNode.WordNode word -> expected.isBoolean() && word.text().equals(expected.getAsString());
            default -> false;
        };
    }

    private static String withoutNamespace(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    private static boolean isBoolean(JsonNode.WordNode word) {
        return word.text().equals("true") || word.text().equals("false");
    }

    private static @Nullable BigDecimal readNumber(JsonNode.WordNode word) {
        try {
            return new BigDecimal(word.text());
        } catch (NumberFormatException _) {
            return null;
        }
    }

    /**
     * Describes what a value can be, such as {@code a string or a list}.
     *
     * @param forms forms of the value from {@link SchemaResolver#formsAt}
     * @return description without a capital letter or a full stop
     */
    public static String describe(List<SchemaType> forms) {
        Set<String> descriptions = new LinkedHashSet<>();
        for (SchemaType form : forms) {
            descriptions.add(describe(form));
        }

        if (descriptions.isEmpty() || descriptions.contains("any value"))
            return "any value";

        List<String> shown = descriptions.stream().limit(MAX_DESCRIPTIONS).toList();
        if (descriptions.size() > shown.size())
            return String.join(", ", shown) + " or another allowed value";

        return shown.size() == 1
            ? shown.getFirst()
            : String.join(", ", shown.subList(0, shown.size() - 1)) + " or " + shown.getLast();
    }

    private static String describe(SchemaType form) {
        return switch (form) {
            case SchemaType.Struct _ -> "an object";
            case SchemaType.ListOf _ -> "a list";
            case SchemaType.Bool _ -> "true or false";
            case SchemaType.Literal literal -> literal.value().isString()
                ? "'" + literal.value().getAsString() + "'"
                : literal.value().getAsString();
            case SchemaType.Text text when text.registry() == null -> "a string";
            case SchemaType.Text text -> switch (text.tags()) {
                case NONE -> "an ID of type " + text.registry();
                case ALLOWED -> "an ID or tag of type " + text.registry();
                case REQUIRED, IMPLICIT -> "a tag of type " + text.registry();
            };

            case SchemaType.Numeric numeric -> describe(numeric);
            default -> "any value";
        };
    }

    private static String describe(SchemaType.Numeric numeric) {
        String description = numeric.whole() ? "a whole number" : "a number";
        if (numeric.min() != null && numeric.max() != null)
            return description + " from " + format(numeric.min()) + " to " + format(numeric.max());

        if (numeric.min() != null)
            return description + " of at least " + format(numeric.min());

        return numeric.max() == null ? description : description + " of at most " + format(numeric.max());
    }

    private static String format(double number) {
        return BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
    }
}
