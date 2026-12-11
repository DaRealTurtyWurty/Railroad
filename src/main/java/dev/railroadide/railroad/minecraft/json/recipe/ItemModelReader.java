package dev.railroadide.railroad.minecraft.json.recipe;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.railroadide.railroad.minecraft.MinecraftReleases;
import dev.railroadide.railroad.minecraft.region.GameAssets;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/**
 * Reads the flat icon of an idle item displayed in a recipe.
 */
public final class ItemModelReader {
    private static final Pattern RESOURCE_ID = Pattern.compile("(?:([a-z0-9_.-]+):)?([a-z0-9_.-]+(?:/[a-z0-9_.-]+)*)");

    private ItemModelReader() {
    }

    /**
     * Opens the texture of a simple item model. The caller closes the returned stream.
     * Missing assets and unsupported item models have no icon.
     */
    public static @Nullable InputStream openIcon(GameAssets assets, String release, String item) throws IOException {
        String modelPath;
        if (MinecraftReleases.compare(release, "1.21.4") >= 0) {
            String definitionPath = assetPath("items", item, ".json");
            JsonObject definition = definitionPath == null ? null : assets.readJson(definitionPath);
            String modelId = definition == null ? null : idleModel(definition.get("model"));
            modelPath = assetPath("models", modelId, ".json");
        } else {
            modelPath = assetPath("models/item", item, ".json");
        }

        JsonObject model = modelPath == null ? null : assets.readJson(modelPath);
        if (model == null || !(model.get("textures") instanceof JsonObject textures))
            return null;

        JsonElement layer = textures.get("layer0");
        if (layer instanceof JsonObject material) {
            layer = material.get("sprite");
        }

        String texture = assetPath("textures", string(layer), ".png");
        return texture == null ? null : assets.open(texture);
    }

    private static @Nullable String idleModel(@Nullable JsonElement node) {
        while (node instanceof JsonObject model) {
            switch (string(model.get("type"))) {
                case "model", "minecraft:model" -> {
                    return string(model.get("model"));
                }

                case "condition", "minecraft:condition" -> {
                    String property = string(model.get("property"));
                    if (!"minecraft:using_item".equals(property) && !"using_item".equals(property))
                        return null;

                    node = model.get("on_false");
                }

                case null, default -> {
                    return null;
                }
            }
        }

        return null;
    }

    private static @Nullable String string(@Nullable JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString()
            : null;
    }

    private static @Nullable String assetPath(String folder, @Nullable String id, String extension) {
        if (id == null)
            return null;

        Matcher match = RESOURCE_ID.matcher(id);
        if (!match.matches())
            return null;

        String namespace = match.group(1) == null ? "minecraft" : match.group(1);
        String path = "assets/" + namespace + "/" + folder + "/" + match.group(2);
        if ((path + "/").contains("/../") || (path + "/").contains("/./"))
            return null;

        return path + extension;
    }
}
