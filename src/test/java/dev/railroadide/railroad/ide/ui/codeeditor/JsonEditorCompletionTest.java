package dev.railroadide.railroad.ide.ui.codeeditor;

import dev.railroadide.railroad.ide.completion.CompletionItem;
import dev.railroadide.railroad.ide.completion.JsonCompletionProvider;
import dev.railroadide.railroad.ide.sst.document.api.DefaultDocumentStore;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceConfigurationSnapshot;
import dev.railroadide.railroad.ide.sst.request.api.CancellationToken;
import dev.railroadide.railroad.ide.ui.JsonCodeEditorPane;
import dev.railroadide.railroad.minecraft.json.DispatchKey;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.MinecraftSchemas;
import dev.railroadide.railroad.minecraft.json.SchemaMember;
import dev.railroadide.railroad.minecraft.json.SchemaResolver;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import dev.railroadide.railroad.minecraft.json.SchemaVariant;
import dev.railroadide.railroad.minecraft.json.SchemaVersionRange;
import dev.railroadide.railroad.project.RailroadProject;
import dev.railroadide.railroad.ui.RRListView;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

public class JsonEditorCompletionTest {
    private static final FileSchema SCHEMA = new FileSchema(
        new SchemaResolver(new MinecraftSchemas(Map.of(), Map.of("model", Map.of(
            "bundle/selected_item", new SchemaVariant(new SchemaType.Any(), SchemaVersionRange.ALL)))), "26.1"),
        new SchemaType.Struct(List.of(field("type", new SchemaType.Text("model_type")),
            field("group", new SchemaType.Any()), field("result", new SchemaType.Any()),
            new SchemaMember.Spread(new SchemaType.Dispatch("model", new DispatchKey.Lookup(List.of("type"))),
                SchemaVersionRange.ALL))));

    @TempDir
    public Path directory;
    private JsonCodeEditorPane editor;
    private Stage stage;

    @BeforeAll
    public static void initializeFx() throws Exception {
        startFx();
        onFx(() -> {
            Platform.setImplicitExit(false);
            return null;
        });
    }

    @AfterEach
    public void closeEditor() throws Exception {
        onFx(() -> {
            editor.discardChangesOnClose();
            editor.close();
            editor.dispose();
            stage.close();
            return null;
        });

        awaitRequests(editor.featureRequests);
    }

    @Test
    public void offersNamesBetweenInsertedQuotes() throws Exception {
        open("{\"type\": \"x\", |}");

        edit(() -> type("\""));
        assertEditor("{\"type\": \"x\", \"|\"}", List.of("group", "result"));

        edit(() -> type("res"));
        assertEditor("{\"type\": \"x\", \"res|\"}", List.of("result"));

        edit(() -> press(KeyCode.ENTER, false));
        assertEditor("{\"type\": \"x\", \"result|\"}", List.of());
    }

    @Test
    public void offersNamesOnRequest() throws Exception {
        open("{\"gro|\"}");

        edit(() -> press(KeyCode.SPACE, true));
        assertEditor("{\"gro|\"}", List.of("group"));
    }

    @Test
    public void offersTypesWhileAnIdIsTyped() throws Exception {
        open("{\"type\"|}");

        edit(() -> type(":"));
        assertEditor("{\"type\":|}", List.of());

        edit(() -> type("\""));
        String typed = "";
        for (String part : List.of("minecraft", ":", "bundle", "/", "sel")) {
            edit(() -> type(part));
            typed += part;
            assertEditor("{\"type\":\"" + typed + "|\"}", List.of("minecraft:bundle/selected_item"));
        }

        edit(() -> press(KeyCode.ENTER, false));
        assertEditor("{\"type\":\"minecraft:bundle/selected_item|\"}", List.of());
    }

    private void open(String textWithCaret) throws Exception {
        Path file = directory.resolve("sword.json");
        Files.writeString(file, textWithCaret.replace("|", ""));
        onFx(() -> {
            var provider = new JsonCompletionProvider(_ -> Optional.of(SCHEMA));
            var store = new DefaultDocumentStore("test", new WorkspaceConfigurationSnapshot(0, Set.of()));
            editor = new JsonCodeEditorPane(
                new RailroadProject(directory, "JSON completion", new WritableImage(1, 1)), DocumentId.create(), file,
                new CodeEditorConfig("json", provider, null, null, null, null, CancellationToken.none()));
            store.publishBacking(editor.captureSnapshot());
            editor.setDocumentStore(store);
            stage = new Stage();
            stage.setScene(new Scene(editor, 480, 240));
            stage.show();
            editor.requestFocus();
            editor.moveTo(textWithCaret.indexOf('|'));
            return null;
        });

        onFx(() -> null);
    }

    private void edit(Runnable edit) throws Exception {
        onFx(() -> {
            edit.run();
            return null;
        });

        awaitRequests(editor.featureRequests);
        onFx(() -> null);
    }

    private void type(String text) {
        for (String character : text.split("")) {
            editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, character, "", KeyCode.UNDEFINED, false, false, false,
                false));
        }
    }

    private void press(KeyCode code, boolean control) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, control, false, false));
    }

    private void assertEditor(String textWithCaret, List<String> suggestions) throws Exception {
        onFx(() -> {
            assertEquals(textWithCaret.replace("|", ""), editor.getText());
            assertEquals(textWithCaret.indexOf('|'), editor.getCaretPosition());
            RRListView<CompletionItem> list = editor.activeCompletionList.get();
            assertEquals(suggestions,
                list == null ? List.of() : list.getItems().stream().map(CompletionItem::insertText).toList());
            return null;
        });
    }

    private static SchemaMember field(String key, SchemaType type) {
        return new SchemaMember.Field(key, type, true, null, SchemaVersionRange.ALL);
    }
}
