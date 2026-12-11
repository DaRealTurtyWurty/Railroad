package dev.railroadide.railroad.ide.ui;

import dev.railroadide.railroad.ide.WorkspaceModes;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.ui.JsonResourcePane.LayoutType;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorConfig;
import dev.railroadide.railroad.ide.ui.codeeditor.JsonEditorTest;
import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.ui.resource.JsonResourceView;
import dev.railroadide.railroad.ide.ui.resource.JsonResourceViewFactory;
import dev.railroadide.railroad.ide.ui.resource.JsonResourceViews;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaService;
import dev.railroadide.railroad.project.RailroadProject;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Pane;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.onFx;
import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.startFx;
import static org.junit.jupiter.api.Assertions.*;

public class JsonResourcePaneTest {
    private static final String RECIPE = "data/mymod/recipe/sword.json";

    @TempDir
    public Path directory;
    private SchemaService schemas;
    private JsonCodeEditorPane editor;
    private JsonResourcePane pane;

    @BeforeAll
    public static void initializeFx() throws Exception {
        WorkspaceModes.initialize();
        JsonResourceViews.initialize();
        startFx();
        Platform.setImplicitExit(false);
    }

    @AfterEach
    public void close() throws Exception {
        onFx(() -> {
            editor.discardChangesOnClose();
            editor.close();
            editor.dispose();
            pane.close();
            return null;
        });
    }

    @Test
    public void showsOnlyTheTextOfOtherFiles() throws Exception {
        saveSchemas();
        open("data/mymod/loot_table/sword.json", "{}");
        loadSchemas();

        Thread.sleep(300);
        onFx(() -> {
            VirtualizedScrollPane<?> source = assertInstanceOf(VirtualizedScrollPane.class, items().getFirst());
            assertSame(editor, source.getContent());
            assertEquals(1, items().size());
            assertNull(pane.getTop());
            assertTrue(editor.getWidth() > 700);
            return null;
        });
    }

    @Test
    public void showsTheViewWhenTheSchemasArrive() throws Exception {
        openRecipe();
        assertEquals(2, onFx(() -> items().size()));
    }

    @Test
    public void showsRegisteredViews() throws Exception {
        var label = new Label();
        var content = new Pane(label);
        JsonResourceViewFactory.REGISTRY.register("loot_table", opened -> new JsonResourceView() {
            @Override
            public Node content() {
                assertSame(editor, opened);
                return content;
            }

            @Override
            public void update(FileSchema schema, @Nullable JsonNode root) {
                label.setText(schema.resourceType().orElseThrow());
            }
        });

        try {
            saveSchemas();
            open("data/mymod/loot_table/sword.json", "{}");
            awaitType("loot_table");
            assertSame(content, onFx(() -> items().getLast()));
        } finally {
            JsonResourceViewFactory.REGISTRY.unregister("loot_table");
        }
    }

    @Test
    public void switchesBetweenTheTextAndTheView() throws Exception {
        openRecipe();
        onFx(() -> {
            Node source = items().getFirst();
            Node view = items().getLast();
            assertLayout(LayoutType.SPLIT, source, view);
            ((SplitPane) pane.getCenter()).setDividerPositions(0.3);

            for (int clicks = 0; clicks < 2; clicks++) {
                button(LayoutType.TEXT).fire();
                assertLayout(LayoutType.TEXT, source);
            }

            button(LayoutType.VIEW).fire();
            assertLayout(LayoutType.VIEW, view);

            button(LayoutType.SPLIT).fire();
            assertLayout(LayoutType.SPLIT, source, view);
            assertEquals(0.3, ((SplitPane) pane.getCenter()).getDividerPositions()[0], 0.01);
            return null;
        });
    }

    @Test
    public void remembersTheLayout() throws Exception {
        openRecipe();
        onFx(() -> {
            button(LayoutType.VIEW).fire();
            return null;
        });

        close();
        open(RECIPE, "{\"type\": \"smelting\"}");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (onFx(() -> pane.getTop() == null)) {
                Thread.sleep(10);
            }
        });

        onFx(() -> {
            assertEquals(LayoutType.VIEW, pane.layoutType());
            assertEquals(1, items().size());
            assertFalse(items().getFirst() instanceof VirtualizedScrollPane<?>);
            return null;
        });
    }

    @Test
    public void showsHiddenTextWhenItIsNeeded() throws Exception {
        openRecipe();
        onFx(() -> {
            pane.applyLayout(LayoutType.VIEW);
            editor.textEditorAccess().reveal();
            assertEquals(LayoutType.SPLIT, pane.layoutType());
            assertEquals(2, items().size());

            pane.applyLayout(LayoutType.VIEW);
            return null;
        });

        rebind("other/sword.json");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (!onFx(() -> items().getFirst() instanceof VirtualizedScrollPane<?>)) {
                Thread.sleep(10);
            }
        });
    }

    private void assertLayout(LayoutType layout, Node... items) {
        assertEquals(layout, pane.layoutType());
        assertEquals(List.of(items), items());
        for (LayoutType type : LayoutType.values()) {
            assertEquals(type == layout, button(type).isSelected(), type.name());
        }
    }

    private ToggleButton button(LayoutType layout) {
        Pane buttons = (Pane) ((Pane) pane.getTop()).getChildren().getFirst();
        return (ToggleButton) buttons.getChildren().get(layout.ordinal());
    }

    @Test
    public void followsTheText() throws Exception {
        openRecipe();
        Node view = onFx(() -> items().getLast());

        for (String[] change : new String[][]{{"{\"type\": \"blasting\"}", "blasting"}, {"", "No recipe type found"},
            {"{\"type\": \"smok", "smok"}, {"[]", "No recipe type found"}}) {
            onFx(() -> {
                editor.replaceText(change[0]);
                return null;
            });

            awaitType(change[1]);
        }

        assertSame(view, onFx(() -> items().getLast()));
    }

    @Test
    public void followsTheFileToANewLocation() throws Exception {
        openRecipe();

        rebind("other/sword.json");
        awaitType(null);
        assertEquals(1, onFx(() -> items().size()));

        rebind(RECIPE);
        awaitType("smelting");
    }

    @Test
    public void stopsFollowingTheTextWhenClosed() throws Exception {
        openRecipe();

        onFx(() -> {
            pane.close();
            editor.replaceText("{\"type\": \"blasting\"}");
            return null;
        });

        loadSchemas();
        Thread.sleep(500);
        assertEquals("smelting", onFx(this::shownType));
    }

    private void openRecipe() throws Exception {
        saveSchemas();
        open(RECIPE, "{\"type\": \"smelting\"}");
        awaitType("smelting");
    }

    private void open(String path, String json) throws Exception {
        Files.writeString(directory.resolve("gradle.properties"), "minecraft_version=26.1");
        Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
        schemas = JsonEditorTest.schemaService(directory.resolve("schemas"));
        onFx(() -> {
            var project = new RailroadProject(directory, "JSON resource", new WritableImage(1, 1));
            editor = new JsonCodeEditorPane(project, DocumentId.create(), file,
                new CodeEditorConfig("json", null, null, null, null, null), schemas);
            pane = new JsonResourcePane(project, editor, schemas);
            new Scene(pane, 800, 400);
            pane.applyCss();
            pane.layout();
            return null;
        });
    }

    private void rebind(String path) throws Exception {
        onFx(() -> {
            pane.rebind(directory.resolve(path));
            return null;
        });
    }

    private void saveSchemas() throws Exception {
        Files.createDirectories(directory.resolve("schemas"));
        Files.writeString(directory.resolve("schemas/symbols.json"), """
            {"mcdoc": {}, "mcdoc/dispatcher": {"minecraft:resource": {
              "recipe": {"kind": "struct", "fields": []}, "loot_table": {"kind": "struct", "fields": []}
            }}}
            """);
    }

    private void loadSchemas() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (schemas.schemas().isEmpty()) {
                Thread.sleep(10);
            }
        });
    }

    private void awaitType(@Nullable String type) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (!Objects.equals(type, onFx(this::shownType))) {
                Thread.sleep(10);
            }
        });
    }

    private @Nullable String shownType() {
        return items().size() == 1
            ? null
            : ((Label) ((Pane) items().getLast()).getChildren().getFirst()).getText();
    }

    private List<Node> items() {
        return ((SplitPane) pane.getCenter()).getItems();
    }
}
