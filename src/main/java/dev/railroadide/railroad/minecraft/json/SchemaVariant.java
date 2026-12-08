package dev.railroadide.railroad.minecraft.json;

/**
 * A type that only some releases of Minecraft may have.
 *
 * @param type the type
 * @param versions releases that have the type
 */
public record SchemaVariant(SchemaType type, SchemaVersionRange versions) {
}
