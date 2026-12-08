package dev.railroadide.railroad.ide.hover;

import com.google.gson.JsonPrimitive;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.document.api.DocumentUri;
import dev.railroadide.railroad.ide.sst.document.api.DocumentVersion;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.MinecraftSchemas;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
import dev.railroadide.railroad.minecraft.json.SchemaResolver;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import dev.railroadide.railroad.minecraft.json.SchemaVersionRange;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class JsonHoverProviderTest {
    private static final FileSchema SCHEMA = new FileSchema(
        new SchemaResolver(new MinecraftSchemas(Map.of(), Map.of()), "26.1"),
        new SchemaType.Struct(List.of(
            new SchemaMember.Field("count", new SchemaType.Numeric(true, 1.0, null), true,
                "Defaults to `1`. See [the wiki](https://example.com).", SchemaVersionRange.ALL),
            new SchemaMember.Field("frame", new SchemaType.Literal(new JsonPrimitive("task"), "A plain frame."), false,
                null, SchemaVersionRange.ALL))));

    @Test
    public void describesProperties() {
        assertEquals(new HoverInfo(1, 8, "count",
            "Optional, a whole number of at least 1\n\nDefaults to 1. See the wiki."), hover("{\"co|unt\": 5}"));
        assertEquals(new HoverInfo(1, 8, "frame", "Required, 'task'"), hover("{|\"frame\": \"\"}"));
        assertEquals(new HoverInfo(1, 8, "frame", "Required"), hover("{\"f|rame\"}"));
    }

    @Test
    public void describesFixedValues() {
        assertEquals(new HoverInfo(10, 16, "task", "A plain frame."), hover("{\"frame\": \"t|ask\"}"));
        assertNull(hover("{\"frame\": \"g|oal\"}"));
        assertNull(hover("{\"frame\": \"mymod:|goal\"}"));
    }

    @Test
    public void describesNothingElse() {
        for (String json : List.of("|", "|{}", "{\"other|\": 1}", "{\"count\"|: 1}", "{\"count\": |1}",
            "{\"count\":| 1}")) {
            assertNull(hover(json), json);
        }

        assertNull(hover(null, "{\"c|ount\": 5}"));
    }

    private static @Nullable HoverInfo hover(String jsonWithMouse) {
        return hover(SCHEMA, jsonWithMouse);
    }

    private static @Nullable HoverInfo hover(@Nullable FileSchema schema, String jsonWithMouse) {
        return new JsonHoverProvider(_ -> Optional.ofNullable(schema)).compute(
            new TextDocumentSnapshot(DocumentId.create(), DocumentUri.fromPath(Path.of("a.json").toAbsolutePath()),
                DocumentVersion.initial(), "json", jsonWithMouse.replace("|", ""), StandardCharsets.UTF_8),
            jsonWithMouse.indexOf('|'));
    }
}
