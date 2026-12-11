package dev.railroadide.railroad.minecraft.json.recipe;

import dev.railroadide.railroad.minecraft.region.GameAssets;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ItemModelReaderTest {
    @TempDir
    public Path pack;

    @Test
    public void followsAnItemDefinitionAcrossNamespaces() throws IOException {
        write("minecraft/items/stick.json", """
            {"model":{"type":"minecraft:model","model":"pack:tools/wand"}}
            """);
        write("pack/models/tools/wand.json", """
            {"textures":{"layer0":"art:item/magic"}}
            """);
        write("art/textures/item/magic.png", "wand sprite");
        assertEquals("wand sprite", icon("1.21.4", "stick"));
    }

    @Test
    public void selectsTheIdleBowWithoutReadingThePullingBranch() throws IOException {
        write("minecraft/items/bow.json", """
            {"model":{"type":"condition","property":"minecraft:using_item",
                "on_true":{"type":"minecraft:range_dispatch","property":"minecraft:use_duration"},
                "on_false":{"type":"minecraft:model","model":"item/bow"}}}
            """);
        write("minecraft/models/item/bow.json", """
            {"textures":{"layer0":"item/bow"}}
            """);
        write("minecraft/textures/item/bow.png", "idle bow");
        assertEquals("idle bow", icon("1.21.4", "minecraft:bow"));
    }

    @Test
    public void usesLegacyModelsOnlyForLegacyVersions() throws IOException {
        write("minecraft/models/item/stick.json", """
            {"parent":"item/handheld","textures":{"layer0":"item/stick"}}
            """);
        write("minecraft/textures/item/stick.png", "legacy stick");
        assertEquals("legacy stick", icon("1.21.1", "stick"));
        assertNull(icon("1.21.4", "stick"));
        write("minecraft/items/stick.json", """
            {"model":{"type":"minecraft:condition","property":"example:other",
                "on_false":{"type":"model","model":"item/stick"}}}
            """);
        assertNull(icon("1.21.4", "stick"));
        write("minecraft/items/stick.json", """
            {"model":{"type":"minecraft:special"}}
            """);
        assertNull(icon("1.21.4", "stick"));
    }

    @Test
    public void ignoresIncompleteAndInvalidReferences() throws IOException {
        write("minecraft/models/item/stick.json", """
            {"textures":{"layer0":"item/stick"}}
            """);
        write("minecraft/textures/item/stick.png", "stick");
        for (String model : List.of("{}", "[]", """
            {"type":"model","model":"../models/item/stick"}
            """, """
            {"type":"minecraft:condition","property":"using_item"}
            """)) {
            write("minecraft/items/stick.json", "{\"model\":" + model + "}");
            assertNull(icon("26.1", "stick"));
        }
    }

    private @Nullable String icon(String version, String id) throws IOException {
        try (var assets = new GameAssets(null, List.of(pack));
            InputStream input = ItemModelReader.openIcon(assets, version, id)) {
            return input == null ? null : new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void write(String path, String value) throws IOException {
        Path file = pack.resolve("assets").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, value);
    }
}
