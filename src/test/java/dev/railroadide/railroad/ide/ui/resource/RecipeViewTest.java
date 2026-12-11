package dev.railroadide.railroad.ide.ui.resource;

import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.ui.codeeditor.TextEditorPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.onFx;
import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.startFx;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class RecipeViewTest {
    @BeforeAll
    public static void initializeFx() throws Exception {
        startFx();
    }

    @Test
    public void eachCountChangeIsOneUndoStep(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("sticks.json");
        String recipe = """
            {"type":"crafting_shaped","pattern":["#"],"key":{"#":"minecraft:oak_planks"},
             "result": { "id": "minecraft:stick" }}
            """;
        Files.writeString(file, recipe);
        onFx(() -> {
            var editor = new TextEditorPane(DocumentId.create(), file, "json");
            try {
                var view = new RecipeView(editor);
                editor.appendText(" ");
                String before = recipe + " ";
                String inserted = before.replace("\"minecraft:stick\"", "\"minecraft:stick\", \"count\": 4");
                view.setResultCount(4);
                assertEquals(inserted, editor.getText());
                view.setResultCount(12);
                assertEquals(inserted.replace("\"count\": 4", "\"count\": 12"), editor.getText());
                view.setResultCount(12);
                editor.undo();
                assertEquals(inserted, editor.getText());
                editor.undo();
                assertEquals(before, editor.getText());
                editor.undo();
                assertEquals(recipe, editor.getText());
                editor.redo();
                editor.redo();
                assertEquals(inserted, editor.getText());
            } finally {
                editor.discardChangesOnClose();
                editor.close();
                editor.dispose();
            }

            return null;
        });
    }
}
