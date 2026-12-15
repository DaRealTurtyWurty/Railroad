package dev.railroadide.railroad.ide.ui.codeeditor;

import dev.railroadide.railroad.ide.WorkspaceModes;
import dev.railroadide.railroad.ide.completion.CompletionItem;
import dev.railroadide.railroad.ide.completion.JsonCompletionProvider;
import dev.railroadide.railroad.ide.diagnostics.EditorDiagnostic;
import dev.railroadide.railroad.ide.diagnostics.JsonDiagnosticsProvider;
import dev.railroadide.railroad.ide.hover.JsonHoverProvider;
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
import dev.railroadide.railroad.minecraft.json.SchemaService;
import dev.railroadide.railroad.minecraft.json.SchemaType;
import dev.railroadide.railroad.minecraft.json.SchemaVariant;
import dev.railroadide.railroad.minecraft.json.SchemaVersionRange;
import dev.railroadide.railroad.project.RailroadProject;
import dev.railroadide.railroad.ui.RRListView;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import okhttp3.OkHttpClient;
import org.fxmisc.richtext.event.MouseOverTextEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

public class JsonEditorTest {
    private static final FileSchema SCHEMA = new FileSchema(
        new SchemaResolver(new MinecraftSchemas(Map.of(), Map.of("model", Map.of(
            "bundle/selected_item", new SchemaVariant(new SchemaType.Any(), SchemaVersionRange.ALL)))), "26.1"),
        new SchemaType.Struct(List.of(field("type", new SchemaType.Text("model_type")),
            field("group", new SchemaType.Any()), field("result", new SchemaType.Bool()),
            new SchemaMember.Spread(new SchemaType.Dispatch("model", new DispatchKey.Lookup(List.of("type"))),
                SchemaVersionRange.ALL))));

    private static final FileSchema PLAIN_SCHEMA = new FileSchema(SCHEMA.resolver(),
        new SchemaType.Struct(List.of(field("group", new SchemaType.Any()))));

    @TempDir
    public Path directory;
    private final AtomicReference<FileSchema> checkedSchema = new AtomicReference<>(PLAIN_SCHEMA);
    private SchemaService schemas;
    private JsonCodeEditorPane editor;
    private Stage stage;

    @BeforeAll
    public static void initializeFx() throws Exception {
        WorkspaceModes.initialize();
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

    @Test
    public void offersTypesWithoutTypingTheNamespace() throws Exception {
        open("{\"type\":|}");

        edit(() -> type("\""));
        edit(() -> type("sel"));
        assertEditor("{\"type\":\"sel|\"}", List.of("minecraft:bundle/selected_item"));

        edit(() -> press(KeyCode.ENTER, false));
        assertEditor("{\"type\":\"minecraft:bundle/selected_item|\"}", List.of());
    }

    @Test
    public void offersTrueWhileItIsTyped() throws Exception {
        open("{\"result\": |}");

        edit(() -> type("t"));
        assertEditor("{\"result\": t|}", List.of("true"));

        edit(() -> press(KeyCode.ENTER, false));
        assertEditor("{\"result\": true|}", List.of());
    }

    @Test
    public void marksOnlyUnknownProperties() throws Exception {
        open("{|\"group\": 1, \"goup\": 1}");

        edit(() -> editor.refreshDiagnostics());
        assertEquals(List.of("Unknown property 'goup'"), onFx(this::messages));
        assertEquals(List.of(), onFx(() -> List.copyOf(editor.getStyleOfChar(3))));
        assertEquals(List.of("warning"), onFx(() -> List.copyOf(editor.getStyleOfChar(15))));

        edit(() -> {
            editor.replaceText("{\"group\": 1}");
            editor.refreshDiagnostics();
        });

        assertEquals(List.of(), onFx(this::messages));
    }

    @Test
    public void marksSyntaxErrors() throws Exception {
        open("{|\"group\": 1,}");

        edit(() -> editor.refreshDiagnostics());
        assertEquals(List.of("Unexpected comma"), onFx(this::messages));
        assertEquals(List.of("error"), onFx(() -> List.copyOf(editor.getStyleOfChar(11))));
    }

    @Test
    public void checksTheDocumentAgainWhenSchemasArrive() throws Exception {
        checkedSchema.set(null);
        open("{|\"goup\": 1}");
        edit(() -> editor.refreshDiagnostics());
        assertEquals(List.of(), onFx(this::messages));

        checkedSchema.set(PLAIN_SCHEMA);
        Files.writeString(directory.resolve("symbols.json"), "{\"mcdoc\": {}, \"mcdoc/dispatcher\": {}}");
        schemas.schemas();

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (onFx(this::messages).isEmpty()) {
                Thread.sleep(10);
            }
        });

        assertEquals(List.of("Unknown property 'goup'"), onFx(this::messages));
    }

    @Test
    public void stopsListeningForSchemasWhenClosed() throws Exception {
        open("{|}");
        assertEquals(1, schemaListeners());

        onFx(() -> {
            editor.close();
            return null;
        });

        assertEquals(0, schemaListeners());
    }

    @Test
    public void describesTheTextUnderTheMouse() throws Exception {
        open("{|\"group\": 1, \"other\": 1}");

        edit(() -> pointAt(3));
        assertTrue(onFx(() -> editor.hoverPopup.isShowing()));
        assertEquals(List.of("group", "Optional, any value"), onFx(this::hoverText));

        edit(() -> editor.fireEvent(MouseOverTextEvent.end()));
        assertFalse(onFx(() -> editor.hoverPopup.isShowing()));

        edit(() -> pointAt(3));
        edit(() -> editor.insertText(0, " "));
        assertFalse(onFx(() -> editor.hoverPopup.isShowing()));

        edit(() -> pointAt(16));
        assertFalse(onFx(() -> editor.hoverPopup.isShowing()));
    }

    @Test
    public void dropsADescriptionAfterTheMouseMoves() throws Exception {
        open("{|\"group\": 1}");

        edit(() -> {
            pointAt(3);
            editor.fireEvent(MouseOverTextEvent.end());
        });

        assertFalse(onFx(() -> editor.hoverPopup.isShowing()));
    }

    private void pointAt(int index) {
        editor.fireEvent(MouseOverTextEvent.beginAt(new Point2D(5, 5), index));
    }

    private List<String> hoverText() {
        VBox content = (VBox) editor.hoverPopup.getContent().getFirst();
        return content.getChildren().stream().map(child -> ((Label) child).getText()).toList();
    }

    private int schemaListeners() throws ReflectiveOperationException {
        Field listeners = SchemaService.class.getDeclaredField("listeners");
        listeners.setAccessible(true);
        return ((List<?>) listeners.get(schemas)).size();
    }

    public static SchemaService schemaService(Path folder) {
        return new SchemaService(new OkHttpClient(), "http://127.0.0.1:1", folder, InstantSource.system());
    }

    private List<String> messages() {
        return editor.visibleDiagnostics.stream().map(EditorDiagnostic.TextEditorDiagnostic::message).toList();
    }

    private void open(String textWithCaret) throws Exception {
        schemas = schemaService(directory);
        Path file = directory.resolve("sword.json");
        Files.writeString(file, textWithCaret.replace("|", ""));
        onFx(() -> {
            var provider = new JsonCompletionProvider(_ -> Optional.of(SCHEMA));
            var store = new DefaultDocumentStore("test", new WorkspaceConfigurationSnapshot(0, Set.of()));
            editor = new JsonCodeEditorPane(
                new RailroadProject(directory, "JSON completion", new WritableImage(1, 1)), DocumentId.create(), file,
                new CodeEditorConfig("json", provider,
                    new JsonDiagnosticsProvider(_ -> Optional.ofNullable(checkedSchema.get())),
                    null, null, null, null, new JsonHoverProvider(_ -> Optional.of(SCHEMA)), null, null, null,
                    CancellationToken.none()),
                schemas);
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
