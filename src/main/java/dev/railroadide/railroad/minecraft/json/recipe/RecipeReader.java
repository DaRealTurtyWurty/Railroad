package dev.railroadide.railroad.minecraft.json.recipe;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RecipeReader {
    private RecipeReader() {
    }

    public record ShapedRecipe(
        @Nullable String group,
        boolean showNotification,
        @Nullable String category,
        List<String> pattern,
        Map<Character, List<String>> key,
        @Nullable CraftingResult result
    ) {
    }

    public record CraftingResult(
        String id,
        int count
    ) {
    }

    public static @Nullable ShapedRecipe readShaped(@Nullable JsonNode node) {
        if (!(node instanceof JsonNode.ObjectNode recipe))
            return null;

        String type = recipe.getString("type", "");
        if (!"minecraft:crafting_shaped".equals(type) && !"crafting_shaped".equals(type))
            return null;

        String group = recipe.getString("group", null);
        boolean showNotification = recipe.getBoolean("show_notification", true);
        String category = recipe.getString("category", null);
        List<String> pattern = readPattern(recipe.get("pattern"));
        Map<Character, List<String>> key = readKey(recipe.get("key"));
        CraftingResult result = readResult(recipe.get("result"));

        return new ShapedRecipe(group, showNotification, category, pattern, key, result);
    }

    private static @Nullable CraftingResult readResult(@Nullable JsonNode node) {
        if (!(node instanceof JsonNode.ObjectNode result))
            return null;

        return result.getString("id").or(() -> result.getString("item"))
            .map(id -> new CraftingResult(id, result.getInt("count", 1)))
            .orElse(null);
    }

    private static Map<Character, List<String>> readKey(@Nullable JsonNode node) {
        Map<Character, List<String>> key = new LinkedHashMap<>();
        if (!(node instanceof JsonNode.ObjectNode object))
            return key;

        for (JsonNode.Property property : object.properties()) {
            String name = property.key().value();
            if (name.length() != 1 || name.equals(" "))
                continue;

            List<String> ids = readIds(property.value());
            key.put(name.charAt(0), ids);
        }

        return key;
    }

    private static List<String> readPattern(@Nullable JsonNode node) {
        if (!(node instanceof JsonNode.ArrayNode array))
            return List.of();

        return array.items().stream().map(row -> row.asString().orElse("")).toList();
    }

    private static List<String> readIds(@Nullable JsonNode node) {
        return switch (node) {
            case JsonNode.StringNode string -> List.of(string.value());
            case JsonNode.ArrayNode array -> array.items().stream().flatMap(item -> readIds(item).stream()).toList();
            case JsonNode.ObjectNode object when object.get("tag") instanceof JsonNode.StringNode tag ->
                List.of("#" + tag.value());
            case JsonNode.ObjectNode object when object.get("id") != null -> readIds(object.get("id"));
            case JsonNode.ObjectNode object -> readIds(object.get("item"));
            case null, default -> List.of();
        };
    }
}
