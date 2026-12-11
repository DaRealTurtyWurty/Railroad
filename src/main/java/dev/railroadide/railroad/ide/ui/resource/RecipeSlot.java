package dev.railroadide.railroad.ide.ui.resource;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ObservableValue;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import org.jspecify.annotations.Nullable;

/**
 * A crafting slot drawn at double the game's GUI scale.
 */
public final class RecipeSlot extends StackPane {
    public static final int SIZE = 36;
    private static final int ICON_SIZE = 32;

    private final Canvas canvas = new Canvas(SIZE, SIZE);
    private final ObjectProperty<Image> backgroundImage = new SimpleObjectProperty<>();
    private final ObjectProperty<Image> itemImage = new SimpleObjectProperty<>();

    public RecipeSlot(char key, ObservableValue<Image> slot, @Nullable ObservableValue<Image> icon) {
        var label = new Label(key == ' ' ? "" : String.valueOf(key));
        label.visibleProperty().bind(itemImage.isNull());
        getChildren().addAll(canvas, label);
        backgroundImage.addListener(_ -> draw());
        itemImage.addListener(_ -> draw());
        backgroundImage.bind(slot);
        if (icon != null) {
            itemImage.bind(icon);
        }

        draw();
    }

    private void draw() {
        GraphicsContext graphics = canvas.getGraphicsContext2D();
        graphics.setImageSmoothing(false);
        graphics.clearRect(0, 0, SIZE, SIZE);
        Image background = backgroundImage.get();
        if (background != null) {
            graphics.drawImage(background, 0, 0, SIZE, SIZE);
        }

        Image icon = itemImage.get();
        if (icon != null) {
            double scale = ICON_SIZE / Math.max(icon.getWidth(), icon.getHeight());
            int width = (int) Math.round(icon.getWidth() * scale);
            int height = (int) Math.round(icon.getHeight() * scale);
            graphics.drawImage(icon, (double) (SIZE - width) / 2, (double) (SIZE - height) / 2, width, height);
        }
    }
}
