package dev.railroadide.railroad.ide.ui.resource;

/**
 * Registers Railroad's built-in resource views.
 */
public final class JsonResourceViews {
    /**
     * Creates the views of recipes.
     */
    public static final JsonResourceViewFactory RECIPE = JsonResourceViewFactory.REGISTRY.register("recipe",
        RecipeView::new);

    private JsonResourceViews() {
    }

    /**
     * Triggers class initialization and registration of the built-in views.
     */
    public static void initialize() {
    }
}
