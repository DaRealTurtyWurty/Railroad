package dev.railroadide.railroad.ide.ui;

import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.ui.codeeditor.TextEditorPane;
import dev.railroadide.railroad.ide.ui.resource.JsonResourceView;
import dev.railroadide.railroad.ide.ui.resource.JsonResourceViewFactory;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.SchemaService;
import dev.railroadide.railroad.plugin.spi.dto.Project;
import dev.railroadide.railroad.ui.RRToggleButton;
import dev.railroadide.railroad.ui.localized.LocalizedTooltip;
import dev.railroadide.railroad.ui.styling.ButtonSize;
import dev.railroadide.railroad.ui.styling.ButtonVariant;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.jspecify.annotations.Nullable;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.reactfx.Subscription;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Shows a JSON file as text, with a view of the resource next to it if one is
 * registered for its type. The view follows the text,
 * including unsaved edits.
 */
public class JsonResourcePane extends BorderPane {
    private static final Duration REFRESH_DELAY = Duration.ofMillis(250);

    private static final String LAYOUT_LOCATION = "json-resource.json";

    private final Project project;
    private final TextEditorPane editor;
    private final VirtualizedScrollPane<TextEditorPane> source;
    private final HBox toolbar;
    private final Map<LayoutType, RRToggleButton> layoutButtons = new EnumMap<>(LayoutType.class);
    private final SchemaService schemas;
    private final SplitPane splitPane = new SplitPane();
    private final ModuleVersionTracker version;
    private final Subscription textSubscription;
    private final Runnable schemaListener = () -> Platform.runLater(this::refresh);
    private Path file;
    private boolean closed;
    private LayoutType layout;
    private double dividerPosition = 0.5;
    private @Nullable String resourceType;
    private @Nullable JsonResourceView view;

    /**
     * Creates a pane. The caller keeps ownership of the editor and closes it.
     *
     * @param project project that contains the file
     * @param editor editor of the JSON text
     * @param schemas source of the schemas that decide which type of resource the file is
     */
    public JsonResourcePane(Project project, TextEditorPane editor, SchemaService schemas) {
        this.project = project;
        this.editor = editor;
        this.schemas = schemas;
        file = editor.getFilePath();
        source = new VirtualizedScrollPane<>(editor);
        getStyleClass().add("json-resource");
        setCenter(splitPane);

        var group = new ToggleGroup();
        toolbar = new HBox(new HBox(
            createLayoutButton(LayoutType.TEXT, FontAwesomeSolid.CODE, "railroad.json.resource.layout.text", group),
            createLayoutButton(LayoutType.SPLIT, FontAwesomeSolid.COLUMNS, "railroad.json.resource.layout.split",
                group),
            createLayoutButton(LayoutType.VIEW, FontAwesomeSolid.EYE, "railroad.json.resource.layout.view", group)));
        toolbar.getStyleClass().add("editor-toolbar");
        editor.setRevealAction(() -> {
            if (layout == LayoutType.VIEW) {
                showLayout(LayoutType.SPLIT);
            }
        });

        showLayout(project.getDataStore().readJson(LAYOUT_LOCATION, JsonResourceLayout.class)
            .map(JsonResourceLayout::layoutType).orElse(LayoutType.SPLIT));

        version = new ModuleVersionTracker(project, file, this::refresh);
        textSubscription = editor.multiPlainChanges().successionEnds(REFRESH_DELAY)
            .subscribe(_ -> refresh());
        schemas.addListener(schemaListener);
    }

    /**
     * Returns the selected layout. Files without a view are shown as text in every layout.
     *
     * @return selected layout
     */
    public LayoutType layoutType() {
        return layout;
    }

    /**
     * Selects a layout and remembers it for resources opened later in the project.
     *
     * @param layoutType requested layout
     */
    public void applyLayout(LayoutType layoutType) {
        showLayout(layoutType);
        project.getDataStore().writeJson(LAYOUT_LOCATION, new JsonResourceLayout(layoutType));
    }

    /**
     * Shows the view for the new location after the file has been moved.
     *
     * @param path new location of the file
     */
    public void rebind(Path path) {
        file = path;
        version.rebind(path);
    }

    /**
     * Stops following the text, the schemas and the version of the project.
     */
    public void close() {
        closed = true;
        version.close();
        editor.setRevealAction(null);
        textSubscription.unsubscribe();
        schemas.removeListener(schemaListener);
    }

    @Override
    public void requestFocus() {
        applyCss();
        (view != null && layout == LayoutType.VIEW ? view.content() : editor).requestFocus();
    }

    private RRToggleButton createLayoutButton(LayoutType type, Ikon icon, String tooltipKey, ToggleGroup group) {
        var button = new RRToggleButton("", icon);
        button.setSquare(true);
        button.setVariant(ButtonVariant.GHOST);
        button.setButtonSize(ButtonSize.SMALL);
        button.setTooltip(new LocalizedTooltip(tooltipKey));
        button.getStyleClass().add("icon-button");
        button.setToggleGroup(group);
        button.setOnAction(_ -> applyLayout(type));
        layoutButtons.put(type, button);
        return button;
    }

    private void showLayout(LayoutType layoutType) {
        layout = layoutType;
        layoutButtons.get(layoutType).setSelected(true);
        arrange();
    }

    private void arrange() {
        List<Node> items = new ArrayList<>();
        if (view == null || layout != LayoutType.VIEW) {
            items.add(source);
        }

        if (view != null && layout != LayoutType.TEXT) {
            items.add(view.content());
        }

        setTop(view == null ? null : toolbar);
        if (splitPane.getItems().equals(items))
            return;

        if (splitPane.getItems().size() == 2) {
            dividerPosition = splitPane.getDividerPositions()[0];
        }

        splitPane.getItems().setAll(items);
        if (items.size() == 2) {
            splitPane.setDividerPositions(dividerPosition);
        }
    }

    private void refresh() {
        if (closed)
            return;

        FileSchema schema = findSchema().orElse(null);
        showView(schema == null ? null : schema.resourceType().orElse(null));
        if (view != null) {
            view.update(schema, JsonTreeParser.parse(editor.getText()));
        }
    }

    private Optional<FileSchema> findSchema() {
        String id = version.version();
        return id == null
            ? Optional.empty()
            : FileSchema.find(id, schemas::schemas, () -> schemas.registries(id), file);
    }

    private void showView(@Nullable String type) {
        if (Objects.equals(type, resourceType))
            return;

        resourceType = type;
        JsonResourceViewFactory factory = type == null ? null : JsonResourceViewFactory.REGISTRY.get(type);
        view = factory == null ? null : factory.create(editor);
        arrange();
    }

    /**
     * Stores the selected layout of resources.
     *
     * @param layoutType text, split, or view layout to display
     */
    public record JsonResourceLayout(LayoutType layoutType) {
    }

    /**
     * Selects which of the text and the view of a resource are visible.
     */
    public enum LayoutType {
        /**
         * Display only the text editor.
         */
        TEXT,
        /**
         * Display the text and the view side by side.
         */
        SPLIT,
        /**
         * Display only the view.
         */
        VIEW
    }
}
