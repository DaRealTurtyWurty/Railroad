package dev.railroadide.railroad.ide.ui.resource;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.ui.codeeditor.TextEditorPane;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.minecraft.json.recipe.RecipeReader;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.StackPane;
import org.jspecify.annotations.Nullable;

import java.util.List;


public final class RecipeView implements JsonResourceView {
    private final TextEditorPane editor;
    private final Label type = new Label();
    private final StackPane content = new StackPane(type);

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
        RecipeReader.ShapedRecipe shapedRecipe = RecipeReader.readShaped(root);
        if (shapedRecipe == null) {
            type.setText(root instanceof JsonNode.ObjectNode recipe
                && recipe.get("type") instanceof JsonNode.StringNode string
                ? string.value()
                : "");
            content.getChildren().setAll(type);
            return;
        }

        var grid = new GridPane();
        List<String> pattern = shapedRecipe.pattern();
        for (int y = 0; y < pattern.size(); y++) {
            String row = pattern.get(y);
            for (int x = 0; x < row.length(); x++) {
                char key = row.charAt(x);
                List<String> keyItem = shapedRecipe.key().get(key);
                var itemLabel = new Label(keyItem == null ? "" : String.join(", ", keyItem));
                grid.add(itemLabel, x, y);
            }
        }

        content.getChildren().setAll(grid);
    }
}
