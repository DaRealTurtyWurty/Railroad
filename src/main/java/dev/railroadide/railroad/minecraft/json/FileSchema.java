package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.Services;
import dev.railroadide.railroad.minecraft.MinecraftReleases;
import dev.railroadide.railroad.minecraft.nbt.snbt.SnbtTargetVersion;
import dev.railroadide.railroad.plugin.spi.dto.Project;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Describes what a Minecraft JSON file can contain.
 *
 * @param resolver resolver for the Minecraft version of the file
 * @param rootType type of the whole file
 */
public record FileSchema(SchemaResolver resolver, SchemaType rootType) {
    private static final String OLDEST_RELEASE = "1.16";

    /**
     * Finds the schema of a file for the Minecraft version of its module.
     *
     * @param project project that contains the file
     * @param file path of the file
     * @return schema, or an empty optional if the version is unknown or not supported, the schemas are not loaded yet,
     *         or the file is not a known resource
     */
    public static Optional<FileSchema> find(Project project, Path file) {
        return SnbtTargetVersion.ofModule(project, file)
            .flatMap(version -> find(version, Services.MINECRAFT_SCHEMAS::schemas, file));
    }

    /**
     * Finds the schema of a file for a Minecraft version.
     *
     * @param version ID of a Minecraft version
     * @param schemas source of the schemas, which is only used if the version is supported
     * @param file path of the file
     * @return schema, or an empty optional if the version is not supported, the schemas are not loaded yet, or the file
     *         is not a known resource
     */
    public static Optional<FileSchema> find(String version, Supplier<Optional<MinecraftSchemas>> schemas, Path file) {
        if (!MinecraftReleases.startsWithRelease(version) || MinecraftReleases.compare(version, OLDEST_RELEASE) < 0)
            return Optional.empty();

        return schemas.get().flatMap(loaded -> ResourceTypes.find(loaded, version, file)
            .map(rootType -> new FileSchema(new SchemaResolver(loaded, version), rootType)));
    }
}
