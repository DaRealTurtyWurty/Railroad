package dev.railroadide.railroad.ide.ui.resource;

import dev.railroadide.railroad.ide.language.impl.json.JsonNode;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import javafx.scene.Node;
import org.jspecify.annotations.Nullable;

/**
 * Shows a Minecraft resource next to its JSON text. All methods are called on the JavaFX thread.
 */
public interface JsonResourceView {
    /**
     * Gets what to show next to the text.
     *
     * @return the same node every time
     */
    Node content();

    /**
     * Shows the current text. This is called before the view is first shown, and after the text or the schema changes.
     *
     * @param schema schema of the file
     * @param root parsed text, which can be incomplete while the user is typing, or null if there is no JSON
     */
    void update(FileSchema schema, @Nullable JsonNode root);
}
