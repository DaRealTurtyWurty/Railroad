package dev.railroadide.railroad.ide.ui.resource;

import dev.railroadide.railroad.ide.ui.codeeditor.TextEditorPane;
import dev.railroadide.railroad.registry.Registry;
import dev.railroadide.railroad.registry.RegistryManager;

/**
 * Creates the views of one type of resource.
 */
@FunctionalInterface
public interface JsonResourceViewFactory {
    /**
     * Registry of the factories by the type of resource they are for, such as {@code recipe}, {@code worldgen/biome} or
     * {@code tag/item}. Files of other types are only shown as text.
     */
    Registry<JsonResourceViewFactory> REGISTRY = RegistryManager.createRegistry("railroad:json_resource_view",
        JsonResourceViewFactory.class);

    /**
     * Creates a view for an open file.
     *
     * @param editor editor of the file's text, which the view changes to edit the resource
     * @return new view
     */
    JsonResourceView create(TextEditorPane editor);
}
