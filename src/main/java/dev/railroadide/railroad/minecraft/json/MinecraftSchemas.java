package dev.railroadide.railroad.minecraft.json;

import java.util.Map;

/**
 * The schemas of Minecraft's JSON files for every release they cover.
 *
 * @param types types by the path that a {@link SchemaType.Reference} uses
 * @param dispatchers tables by the name that a {@link SchemaType.Dispatch} uses, each with its types by entry name
 */
public record MinecraftSchemas(
    Map<String, SchemaVariant> types,
    Map<String, Map<String, SchemaVariant>> dispatchers
) {
}
