package dev.railroadide.railroad.ide.ui.resource;

import com.google.gson.JsonParseException;
import dev.railroadide.railroad.Railroad;
import dev.railroadide.railroad.ide.language.impl.json.JsonEdits;
import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.language.impl.json.JsonTreeParser;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorPane;
import dev.railroadide.railroad.ide.ui.codeeditor.TextEditorPane;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.recipe.ItemModelReader;
import dev.railroadide.railroad.minecraft.json.recipe.RecipeReader;
import dev.railroadide.railroad.minecraft.region.ClientJar;
import dev.railroadide.railroad.minecraft.region.GameAssets;
import dev.railroadide.railroad.plugin.spi.dto.Project;
import dev.railroadide.railroad.plugin.spi.editor.TextReplacement;
import dev.railroadide.railroad.project.facet.detector.ModModule;
import javafx.beans.value.ObservableValue;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.*;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

public final class RecipeView implements JsonResourceView {
    private static final String GUI_VERSION = "1.21.1";
    private static @Nullable Task<RecipeTextures> recipeTexturesTask;

    private final TextEditorPane editor;
    private final Label type = new Label();
    private final StackPane content = new StackPane(type);
    private @Nullable IconRequest iconRequest;
    private @Nullable Task<Map<String, Image>> iconTask;

    /**
     * Creates a view.
     *
     * @param editor editor of the recipe's text, which the view changes to edit the recipe
     */
    public RecipeView(TextEditorPane editor) {
        this.editor = editor;
    }

    @Override
    public Node content() {
        return content;
    }

    @Override
    public void update(FileSchema schema, @Nullable JsonNode root) {
        String type = root instanceof JsonNode.ObjectNode recipe
            && recipe.get("type") instanceof JsonNode.StringNode string
                ? string.value()
                : null;
        switch (type) {
            case "minecraft:crafting_shaped", "crafting_shaped" -> {
                RecipeReader.ShapedRecipe shapedRecipe = RecipeReader.readShaped(root);
                if (shapedRecipe != null) {
                    createShapedRecipeView(shapedRecipe, schema.resolver().release());
                }
            }

            case null -> {
                this.type.setText("No recipe type found");
                content.getChildren().setAll(this.type);
            }

            default -> {
                this.type.setText(type);
                content.getChildren().setAll(this.type);
            }
        }
    }

    private void createShapedRecipeView(RecipeReader.ShapedRecipe shapedRecipe, String release) {
        Task<RecipeTextures> textureTask = getRecipeTexturesTask();

        Set<String> items = shapedRecipe.key().values().stream()
            .flatMap(List::stream)
            .filter(id -> !id.startsWith("#"))
            .collect(Collectors.toUnmodifiableSet());
        Set<String> requestedItems = new HashSet<>(items);
        RecipeReader.CraftingResult result = shapedRecipe.result();
        if (result != null) {
            requestedItems.add(result.id());
        }

        Task<Map<String, Image>> icons = ingredientIcons(new IconRequest(release, editor.getFilePath(), requestedItems),
            textureTask);

        var grid = new GridPane();
        grid.borderProperty().bind(textureTask.valueProperty()
            .map(textures -> createPanelBorder(textures.panel())));
        grid.setPadding(new Insets(4));
        grid.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        ObservableValue<Image> slot = textureTask.valueProperty().map(RecipeTextures::slot);
        List<String> pattern = shapedRecipe.pattern();
        for (int y = 0; y < 3; y++) {
            String row = y < pattern.size() ? pattern.get(y) : "";

            for (int x = 0; x < 3; x++) {
                char key = x < row.length() ? row.charAt(x) : ' ';
                List<String> keyItem = shapedRecipe.key().get(key);
                ObservableValue<Image> icon = keyItem == null
                    ? null
                    : icons.valueProperty()
                        .map(images -> keyItem.stream()
                            .filter(images::containsKey)
                            .findFirst()
                            .map(images::get)
                            .orElse(null));
                var cell = new RecipeSlot(key, slot, icon);
                if (keyItem != null && !keyItem.isEmpty()) {
                    Tooltip.install(cell, new Tooltip(String.join("\n", keyItem)));
                }

                grid.add(cell, x, y);
            }
        }

        var outputSlot = new RecipeSlot(' ', slot, icons.valueProperty()
            .map(images -> result != null ? images.get(result.id()) : null));
        var countLabel = new Label(result != null && result.count() > 1 ? String.valueOf(result.count()) : "");
        outputSlot.getChildren().add(countLabel);
        StackPane.setAlignment(countLabel, Pos.BOTTOM_RIGHT);
        if (result != null) {
            var editCount = new MenuItem("Edit count...");
            editCount.setDisable(!editor.textEditorAccess().isEditable());
            editCount.setOnAction(_ -> editResultCount(result.count()));

            var menu = new ContextMenu(editCount);
            outputSlot.setOnContextMenuRequested(event -> {
                menu.show(outputSlot, event.getScreenX(), event.getScreenY());
                event.consume();
            });
        }

        var spacer = new Region();
        spacer.setMinSize(RecipeSlot.SIZE, RecipeSlot.SIZE);
        grid.add(spacer, 3, 1);
        grid.add(outputSlot, 4, 1);

        content.getChildren().setAll(grid);
    }

    private void editResultCount(int currentCount) {
        if (!editor.textEditorAccess().isEditable()) {
            showError("This recipe is read-only.");
            return;
        }

        var dialog = new TextInputDialog(Integer.toString(currentCount));
        dialog.initOwner(content.getScene().getWindow());
        dialog.setTitle("Edit result count");
        dialog.setHeaderText(null);
        dialog.setContentText("Count");

        Optional<String> answer = dialog.showAndWait();
        if (answer.isEmpty())
            return;

        try {
            setResultCount(Integer.parseInt(answer.get()));
        } catch (NumberFormatException _) {
            showError("Count must be a valid integer");
        }
    }

    /**
     * Sets the output count in the current recipe, recording a single source edit for undo.
     *
     * @param newCount number of items crafted
     */
    public void setResultCount(int newCount) {
        if (newCount < 1) {
            showError("Count must be at least 1");
            return;
        }

        String text = editor.getText();
        JsonNode root = JsonTreeParser.parse(text);
        if (!(root instanceof JsonNode.ObjectNode recipe)
            || !(recipe.get("result") instanceof JsonNode.ObjectNode result)) {
            showError("The recipe needs a result object.");
            return;
        }

        if (!editor.textEditorAccess().isEditable()) {
            showError("This recipe is read-only.");
            return;
        }

        TextReplacement edit = JsonEdits.setIntProperty(text, result, "count", newCount).orElse(null);
        if (edit == null) {
            showError(result.has("count")
                ? "The existing count must be a whole number."
                : "Finish the result object before adding a count.");
            return;
        }

        if (edit.text().equals(text.substring(edit.range().start, edit.range().end)))
            return;

        editor.getUndoManager().preventMerge();
        editor.replaceText(edit.range().start, edit.range().end, edit.text());
        editor.getUndoManager().preventMerge();
    }

    private void showError(String message) {
        var alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(content.getScene().getWindow());
        alert.setTitle("Error");
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    private Task<Map<String, Image>> ingredientIcons(IconRequest request, Task<RecipeTextures> guiTextures) {
        if (iconTask != null && request.equals(iconRequest))
            return iconTask;

        Project project = editor instanceof CodeEditorPane code ? code.getProject() : null;
        iconRequest = request;
        iconTask = new Task<>() {
            @Override
            protected Map<String, Image> call() throws Exception {
                if (request.items().isEmpty())
                    return Map.of();

                Path jar = ClientJar.find(request.release()).orElse(null);
                if (jar == null && GUI_VERSION.equals(request.release())) {
                    try {
                        jar = guiTextures.get().jar();
                    } catch (ExecutionException exception) {
                        Railroad.LOGGER.debug("Using project resources after the GUI textures failed to load",
                            exception);
                    }
                }

                try (var assets = new GameAssets(jar, assetFolders(project, request.file()))) {
                    return readIcons(assets, request);
                }
            }
        };

        iconTask.setOnFailed(event -> Railroad.LOGGER.warn("Could not load recipe item icons",
            event.getSource().getException()));
        Thread.ofVirtual().name("railroad-recipe-item-icons").start(iconTask);
        return iconTask;
    }

    private static Map<String, Image> readIcons(GameAssets assets, IconRequest request) {
        Map<String, Image> images = new HashMap<>();
        for (String id : request.items()) {
            try (InputStream input = ItemModelReader.openIcon(assets, request.release(), id)) {
                if (input == null)
                    continue;

                var image = new Image(input);
                if (!image.isError()) {
                    images.put(id, image);
                }
            } catch (IOException | JsonParseException | IllegalStateException exception) {
                Railroad.LOGGER.debug("Could not read recipe item icon {}", id, exception);
            }
        }

        return Map.copyOf(images);
    }

    private static List<Path> assetFolders(@Nullable Project project, Path recipe) {
        Set<Path> folders = new LinkedHashSet<>();
        for (Path parent = recipe.getParent(); parent != null; parent = parent.getParent()) {
            if (parent.endsWith("data") && parent.getParent() != null) {
                Path relative = parent.relativize(recipe);
                if (relative.getNameCount() >= 3
                    && Set.of("recipe", "recipes").contains(relative.getName(1).toString())) {
                    folders.add(parent.getParent());
                    break;
                }
            }
        }

        if (project == null)
            return List.copyOf(folders);

        try {
            List<ModModule> modules = ModModule.of(project);
            modules.stream()
                .sorted(Comparator.comparingInt(
                    (ModModule module) -> recipe.startsWith(module.directory()) ? module.directory().getNameCount() : 0)
                    .reversed())
                .forEach(module -> folders.addAll(module.assetDirectories()));
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Could not find additional asset folders for {}", recipe, exception);
        }

        return List.copyOf(folders);
    }

    private static Border createPanelBorder(Image image) {
        var panel = new BorderImage(
            image,
            new BorderWidths(8),
            Insets.EMPTY,
            new BorderWidths(4),
            true,
            BorderRepeat.REPEAT,
            BorderRepeat.REPEAT);
        return new Border(panel);
    }

    private static RecipeTextures readRecipeTextures() throws IOException {
        Path jar = ClientJar.find(GUI_VERSION).orElse(null);
        if (jar == null) {
            jar = ClientJar.download(GUI_VERSION);
        }

        try (var assets = new GameAssets(jar, List.of());
            InputStream slot = assets.open("assets/minecraft/textures/gui/sprites/container/slot.png");
            InputStream panel = assets.open("assets/minecraft/textures/gui/demo_background.png")) {
            if (slot == null)
                throw new IOException("Slot texture not found in game assets");

            if (panel == null)
                throw new IOException("Panel texture not found in game assets");

            return new RecipeTextures(jar, new Image(slot),
                new WritableImage(new Image(panel).getPixelReader(), 0, 0, 248, 166));
        }
    }

    private static Task<RecipeTextures> getRecipeTexturesTask() {
        if (recipeTexturesTask == null) {
            recipeTexturesTask = new Task<>() {
                @Override
                protected RecipeTextures call() throws IOException {
                    return readRecipeTextures();
                }
            };

            Thread.ofVirtual().name("railroad-recipe-textures").start(recipeTexturesTask);
        }

        return recipeTexturesTask;
    }

    private record RecipeTextures(Path jar, Image slot, Image panel) {
    }

    private record IconRequest(String release, Path file, Set<String> items) {
    }
}
