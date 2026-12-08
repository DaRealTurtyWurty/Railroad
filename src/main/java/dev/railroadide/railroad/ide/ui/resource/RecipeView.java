package dev.railroadide.railroad.ide.ui.resource;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.ide.ui.codeeditor.TextEditorPane;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import org.jspecify.annotations.Nullable;

/**
 * Shows a recipe.
 */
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
        type.setText(root instanceof JsonNode.ObjectNode recipe
            && recipe.get("type") instanceof JsonNode.StringNode string
                ? string.value()
                : "");
    }
}
