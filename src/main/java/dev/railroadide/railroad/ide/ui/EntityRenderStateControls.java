package dev.railroadide.railroad.ide.ui;

import dev.railroadide.railroad.ide.sst.impl.java.eval.Values;
import dev.railroadide.railroad.localization.L18n;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.RenderState;
import dev.railroadide.railroad.minecraft.entity.RenderStateInput;
import dev.railroadide.railroad.ui.RRTextField;
import dev.railroadide.railroad.ui.RRToggleButton;
import dev.railroadide.railroad.ui.localized.LocalizedLabel;
import dev.railroadide.railroad.ui.localized.LocalizedTooltip;
import dev.railroadide.railroad.ui.styling.ButtonSize;
import dev.railroadide.railroad.ui.styling.ButtonVariant;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Edits only data. The model worker receives an immutable snapshot of valid literal values.
 */
public final class EntityRenderStateControls extends TitledPane {
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("invalid");
    private final Map<String, String> values = new HashMap<>();
    private final Set<String> rotating = new HashSet<>();
    private final Consumer<RenderState> onChange;

    public EntityRenderStateControls(
        List<RenderStateInput> inputs,
        RenderState previous,
        Consumer<RenderState> onChange
    ) {
        this.onChange = onChange;
        for (RenderStateInput input : inputs) {
            String text = previous.values().get(input.name());
            if (text != null && valid(input, text)) {
                values.put(input.name(), text);
            }

            if (input.supportsRotation() && previous.rotating().contains(input.name())) {
                rotating.add(input.name());
            }
        }

        setGraphic(new LocalizedLabel("railroad.entity.model.state"));
        setAnimated(false);
        setExpanded(false);
        getStyleClass().add("entity-render-state");
        expandedProperty().subscribe(open -> {
            if (open && getContent() == null) {
                setContent(fields(inputs));
            }
        });
    }

    public RenderState state() {
        return new RenderState(values, rotating);
    }

    private Node fields(List<RenderStateInput> inputs) {
        var grid = new GridPane(10, 6);
        grid.getStyleClass().add("entity-state-fields");
        int row = 0;
        for (RenderStateInput input : inputs) {
            var label = new Label(input.name());
            label.setTooltip(new Tooltip(input.type() + " " + input.name()));
            label.setMaxWidth(200);
            List<String> options = "boolean".equals(Values.unboxed(input.type()))
                ? List.of("true", "false")
                : input.choices();
            Node control = options.isEmpty() ? literal(input) : choices(input, options);
            control.setId("entity-state-" + input.name());
            control.setAccessibleText(input.name());
            GridPane.setHgrow(control, Priority.ALWAYS);
            label.setLabelFor(control);
            grid.addRow(row++, label, control);
            if (input.supportsRotation()) {
                grid.add(rotation(input, control), 2, row - 1);
            }
        }

        var scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.min(180, row * 40 + 12));
        scroll.setMaxHeight(196);
        return scroll;
    }

    private Node choices(RenderStateInput input, List<String> options) {
        var box = new ComboBox<String>();
        box.getItems().add(L18n.localize("railroad.entity.model.default"));
        box.getItems().addAll(options);
        box.setMaxWidth(Double.MAX_VALUE);
        box.getSelectionModel().select(options.indexOf(values.getOrDefault(input.name(), "")) + 1);
        box.setOnAction(_ -> {
            int selected = box.getSelectionModel().getSelectedIndex();
            if (selected > 0) {
                values.put(input.name(), options.get(selected - 1));
            } else {
                values.remove(input.name());
            }

            onChange.accept(state());
        });

        return box;
    }

    private Node literal(RenderStateInput input) {
        var field = new RRTextField("railroad.entity.model.auto_type", input.type());
        field.setPrefColumnCount(10);
        field.setText(values.getOrDefault(input.name(), ""));
        field.textProperty().addListener((_, _, text) -> {
            boolean invalid = !text.isEmpty() && !valid(input, text);
            field.pseudoClassStateChanged(INVALID, invalid);
            field.setTooltip(invalid ? new LocalizedTooltip("railroad.entity.model.invalid", input.type()) : null);
            if (invalid)
                return;

            if (text.isEmpty()) {
                values.remove(input.name());
            } else {
                values.put(input.name(), text);
            }

            onChange.accept(state());
        });

        return field;
    }

    private static boolean valid(RenderStateInput input, String text) {
        try {
            input.parse(text);
            return true;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private Node rotation(RenderStateInput input, Node field) {
        var spin = new RRToggleButton("", FontAwesomeSolid.SYNC_ALT);
        spin.setSquare(true);
        spin.setButtonSize(ButtonSize.SMALL);
        spin.setVariant(ButtonVariant.GHOST);
        spin.setTooltip(new LocalizedTooltip("railroad.entity.model.spin"));
        spin.setAccessibleText(L18n.localize("railroad.entity.model.spin"));
        spin.setId("entity-spin-" + input.name());
        spin.setSelected(rotating.contains(input.name()));
        field.disableProperty().bind(spin.selectedProperty());
        spin.setOnAction(_ -> {
            if (spin.isSelected()) {
                rotating.add(input.name());
            } else {
                rotating.remove(input.name());
            }

            onChange.accept(state());
        });

        return spin;
    }
}
