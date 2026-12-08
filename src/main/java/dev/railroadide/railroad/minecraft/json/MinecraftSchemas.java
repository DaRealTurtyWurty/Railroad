package dev.railroadide.railroad.minecraft.json;

import java.util.Map;

public record MinecraftSchemas(
    Map<String, SchemaVariant> types,
    Map<String, Map<String, SchemaVariant>> dispatchers
) {
}
