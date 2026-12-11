package dev.railroadide.railroad.ide.ui.resource;

import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import javafx.scene.image.PixelReader;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.onFx;
import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.startFx;
import static org.junit.jupiter.api.Assertions.*;

public class RecipeSlotTest {
    @BeforeAll
    public static void initializeFx() throws Exception {
        startFx();
    }

    @Test
    public void drawsExactTexturePixelsAndUpdatesWhenTheIconArrives() throws Exception {
        onFx(() -> {
            var background = new SimpleObjectProperty<Image>();
            var icon = new SimpleObjectProperty<Image>();
            var slot = new RecipeSlot('S', background, icon);
            new Scene(slot, 36, 36);
            slot.applyCss();
            slot.resize(36, 36);
            slot.layout();
            Label label = (Label) slot.lookup(".label");
            assertTrue(label.isVisible());

            WritableImage tile = checkerboard(18, 0xff775533, 0xff99aabb);
            WritableImage item = checkerboard(16, 0xffee0022, 0x00000000);
            background.set(tile);
            icon.set(item);
            assertFalse(label.isVisible());
            PixelReader pixels = slot.snapshot(null, null).getPixelReader();
            for (int y = 0; y < 36; y++) {
                for (int x = 0; x < 36; x++) {
                    int expected = tile.getPixelReader().getArgb(x / 2, y / 2);
                    if (x >= 2 && x < 34 && y >= 2 && y < 34) {
                        int foreground = item.getPixelReader().getArgb((x - 2) / 2, (y - 2) / 2);
                        if (foreground != 0) {
                            expected = foreground;
                        }
                    }

                    assertEquals(expected, pixels.getArgb(x, y), "Pixel at " + x + ", " + y);
                }
            }

            icon.set(null);
            assertTrue(label.isVisible());
            return null;
        });
    }

    private static WritableImage checkerboard(int size, int first, int second) {
        var image = new WritableImage(size, size);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                image.getPixelWriter().setArgb(x, y, (x + y) % 2 == 0 ? first : second);
            }
        }

        return image;
    }
}
