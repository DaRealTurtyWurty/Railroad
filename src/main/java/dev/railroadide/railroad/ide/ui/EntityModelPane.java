package dev.railroadide.railroad.ide.ui;

import dev.railroadide.modelrenderer.javafx.ModelViewer;
import dev.railroadide.modelrenderer.mesh.Mesh;
import dev.railroadide.modelrenderer.minecraft.entity.EntityCubeFace;
import dev.railroadide.modelrenderer.minecraft.entity.EntityModel;
import dev.railroadide.modelrenderer.minecraft.entity.EntityPart;
import dev.railroadide.modelrenderer.render.Lighting;
import dev.railroadide.modelrenderer.scene.SceneNode;
import dev.railroadide.modelrenderer.texture.Texture;
import dev.railroadide.railroad.Railroad;
import dev.railroadide.railroad.Services;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.document.api.DocumentStore;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceSnapshot;
import dev.railroadide.railroad.ide.sst.impl.java.eval.CodeLocation;
import dev.railroadide.railroad.ide.sst.impl.java.eval.EvaluationException;
import dev.railroadide.railroad.ide.sst.request.api.CancellationTokenSource;
import dev.railroadide.railroad.ide.sst.request.api.CancellationToken;
import dev.railroadide.railroad.ide.sst.request.api.RequestContext;
import dev.railroadide.railroad.ide.sst.request.api.Deadline;
import dev.railroadide.railroad.ide.sst.request.api.DeadlineExceededException;
import dev.railroadide.railroad.ide.sst.request.api.FeatureRequestContext;
import dev.railroadide.railroad.ide.ui.JsonResourcePane.LayoutType;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorPane;
import dev.railroadide.railroad.localization.L18n;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.Model;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.Motion;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.RenderState;
import dev.railroadide.railroad.minecraft.entity.MotionControls;
import dev.railroadide.railroad.ui.RRButton;
import dev.railroadide.railroad.ui.RRToggleButton;
import dev.railroadide.railroad.ui.localized.LocalizedLabel;
import dev.railroadide.railroad.ui.localized.LocalizedTooltip;
import dev.railroadide.railroad.ui.styling.ButtonSize;
import dev.railroadide.railroad.ui.styling.ButtonVariant;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.jspecify.annotations.Nullable;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.reactfx.Subscription;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Shows a Java file as text and, when it defines entity models, a live view of them. The view follows the text,
 * including unsaved edits, can play the model's animation code, and a click on a box selects the code that added it.
 */
public class EntityModelPane extends BorderPane {
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");
    private static final Duration FRAME_BUDGET = Duration.ofSeconds(3);
    private static final Duration READ_BUDGET = Duration.ofSeconds(60);
    private static final Pattern MODEL_TYPES = Pattern.compile(
        "\\b(LayerDefinition|TexturedModelData|MeshDefinition|ModelData)\\b");
    private static final Texture PLAIN = Texture.solid(0xFFB9B9B9);

    private final CodeEditorPane editor;
    private final VirtualizedScrollPane<CodeEditorPane> source;
    private final SplitPane splitPane = new SplitPane();
    private @Nullable HBox toolbar;
    private final Map<LayoutType, RRToggleButton> layoutButtons = new EnumMap<>(LayoutType.class);
    private final ComboBox<String> modelChoice = new ComboBox<>();
    private RRToggleButton animate;
    private @Nullable ModelViewer viewer;
    private final HBox playback = new HBox(4);
    private final VBox animationControls = new VBox();
    private final VBox stateControls = new VBox();
    private final Map<String, RenderState> overrides = new HashMap<>();
    private final PauseTransition debounce = new PauseTransition(javafx.util.Duration.millis(400));
    private DocumentStore.@Nullable ChangeSubscription workspaceChanges;
    private final Slider walkSpeed = new Slider(0, 1, 0);
    private final Slider headYaw = new Slider(-60, 60, 0);
    private final Slider headPitch = new Slider(-45, 45, 0);
    private final Label status = new Label();
    private final BorderPane view = new BorderPane();
    private final Subscription textSubscription;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon()
        .stackSize(16 << 20).name("entity-model-preview").factory());
    private final EntityModelSession session = new EntityModelSession();
    private final Function<RequestContext, JavaWorkspaceAnalysis> analyses;
    private final CancellationToken providerLifetime;
    private @Nullable CancellationTokenSource reading;
    private @Nullable DocumentStore store;
    private Path file;
    private LayoutType layout = LayoutType.TEXT;
    private double dividerPosition = 0.5;
    private boolean closed;
    private List<Model> models = List.of();
    private @Nullable Model shown;
    private @Nullable Texture texture;
    private @Nullable SceneNode base;
    private volatile @Nullable SceneNode posed;
    private boolean candidate;
    private boolean changing;
    private boolean poseRequested;
    private boolean framePending;
    private boolean frameQueued;
    private volatile long generation;
    private double age;
    private double walkPosition;
    private double lastTicks = Double.NaN;

    /**
     * Creates a pane. The caller keeps ownership of the editor and closes it.
     *
     * @param editor editor of the Java text
     * @param analyses captures the same project analysis as the Java editor
     * @param providerLifetime cancellation of the owning language session
     */
    public EntityModelPane(
        CodeEditorPane editor,
        Function<RequestContext, JavaWorkspaceAnalysis> analyses,
        CancellationToken providerLifetime
    ) {
        this.editor = editor;
        this.analyses = analyses;
        this.providerLifetime = providerLifetime;
        file = editor.getFilePath();
        source = new VirtualizedScrollPane<>(editor);
        getStyleClass().add("entity-model");
        setCenter(splitPane);
        splitPane.getItems().add(source);
        editor.setRevealAction(() -> {
            if (layout == LayoutType.VIEW) {
                showLayout(LayoutType.SPLIT);
            }
        });

        debounce.setOnFinished(_ -> refresh());
        textSubscription = editor.multiPlainChanges().subscribe(_ -> scheduleRefresh());
    }

    private void initializeControls() {
        var group = new ToggleGroup();
        animate = new RRToggleButton("", FontAwesomeSolid.PLAY);
        styleButton(animate, "railroad.entity.model.animate");
        animate.setId("entity-play");
        animate.setOnAction(_ -> updateMotion());
        var reset = new RRButton("", FontAwesomeSolid.UNDO);
        reset.setId("entity-reset");
        styleButton(reset, "railroad.entity.model.reset");
        reset.setOnAction(_ -> resetPose());
        var textureButton = new RRButton("", FontAwesomeSolid.IMAGE);
        styleButton(textureButton, "railroad.entity.model.texture");
        textureButton.setOnAction(_ -> chooseTexture());
        modelChoice.getStyleClass().add("entity-model-choice");
        modelChoice.setOnAction(_ -> {
            if (!changing) {
                show(selected());
            }
        });

        playback.getChildren().addAll(animate, reset, textureButton);
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        toolbar = new HBox(new HBox(
            createLayoutButton(LayoutType.TEXT, FontAwesomeSolid.CODE, "railroad.entity.model.layout.text", group),
            createLayoutButton(LayoutType.SPLIT, FontAwesomeSolid.COLUMNS, "railroad.entity.model.layout.split",
                group),
            createLayoutButton(LayoutType.VIEW, FontAwesomeSolid.EYE, "railroad.entity.model.layout.view", group)),
            modelChoice, spacer, playback);
        toolbar.getStyleClass().addAll("editor-toolbar", "entity-model-toolbar");
        layoutButtons.get(layout).setSelected(true);

        var controls = new HBox(control("railroad.entity.model.walk", walkSpeed),
            control("railroad.entity.model.head_yaw", headYaw), control("railroad.entity.model.head_pitch", headPitch));
        controls.getStyleClass().add("entity-model-controls");
        controls.visibleProperty().bind(walkSpeed.visibleProperty().or(headYaw.visibleProperty())
            .or(headPitch.visibleProperty()));
        controls.managedProperty().bind(controls.visibleProperty());
        for (Slider slider : List.of(walkSpeed, headYaw, headPitch)) {
            slider.valueProperty().subscribe(this::previewPose);
        }

        status.getStyleClass().add("entity-model-status");
        status.setWrapText(true);
        animationControls.getChildren().addAll(controls, stateControls);
        animationControls.managedProperty().bind(animationControls.visibleProperty());
        animationControls.setVisible(false);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        view.setBottom(new VBox(animationControls, status));
        view.getStyleClass().add("entity-model-view");
    }

    private static Node control(String key, Slider slider) {
        var box = new VBox(new LocalizedLabel(key), slider);
        box.getStyleClass().add("entity-model-control");
        box.visibleProperty().bind(slider.visibleProperty());
        box.managedProperty().bind(box.visibleProperty());
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    private static void styleButton(ButtonBase button, String tooltipKey) {
        if (button instanceof RRToggleButton toggle) {
            toggle.setSquare(true);
            toggle.setVariant(ButtonVariant.GHOST);
            toggle.setButtonSize(ButtonSize.SMALL);
        } else if (button instanceof RRButton plain) {
            plain.setSquare(true);
            plain.setVariant(ButtonVariant.GHOST);
            plain.setButtonSize(ButtonSize.SMALL);
        }

        button.setAccessibleText(L18n.localize(tooltipKey));
        button.setTooltip(new LocalizedTooltip(tooltipKey));
        button.getStyleClass().add("icon-button");
    }

    /**
     * Starts following the project's documents, which the analysis needs.
     *
     * @param store documents of the project
     */
    public void attach(DocumentStore store) {
        if (closed)
            return;

        stopObservingWorkspace();
        this.store = store;
        refresh();
    }

    private void stopObservingWorkspace() {
        if (workspaceChanges != null) {
            workspaceChanges.close();
            workspaceChanges = null;
        }
    }

    /**
     * Follows the file to its new location.
     *
     * @param path new location of the file
     */
    public void rebind(Path path) {
        file = path;
        texture = null;
        overrides.clear();
        clearPreview();
        refresh();
    }

    /**
     * Stops following the text and ends work in the background.
     */
    public void close() {
        if (closed)
            return;

        closed = true;
        debounce.stop();
        textSubscription.unsubscribe();
        editor.setRevealAction(null);
        stopObservingWorkspace();
        store = null;
        cancelWork();
        if (viewer != null) {
            viewer.setOnPicked(null);
            viewer.setContent(SceneNode.EMPTY);
        }

        worker.shutdownNow();
    }

    /**
     * Returns the selected layout. Files without models are shown as text in every layout.
     *
     * @return selected layout
     */
    public LayoutType layoutType() {
        return layout;
    }

    /**
     * Opens the preview on explicit request. Text-only tabs never interpret project code.
     *
     * @param layoutType requested layout
     */
    public void applyLayout(LayoutType layoutType) {
        if (closed || !candidate)
            return;

        boolean opening = layout == LayoutType.TEXT && layoutType != LayoutType.TEXT;
        showLayout(layoutType);
        if (layoutType == LayoutType.TEXT) {
            stopObservingWorkspace();
            cancelWork();
            animate.setSelected(false);
        } else if (opening) {
            refresh();
        }
    }

    /**
     * Returns the models found in the file, in the order of the file.
     *
     * @return models, empty while none are known
     */
    public List<Model> models() {
        return models;
    }

    /**
     * Returns the viewer of the models.
     *
     * @return viewer
     */
    public ModelViewer viewer() {
        if (viewer == null) {
            viewer = new ModelViewer();
            viewer.setLighting(Lighting.ENTITY);
            viewer.setGridVisible(true);
            viewer.setHoverHighlighted(true);
            viewer.setOnPicked(hit -> {
                if (hit.face().origin() instanceof EntityCubeFace face && shown != null && shown.model() != null) {
                    CodeLocation location = shown.model().locations().get(face.cube());
                    if (location != null) {
                        reveal(location);
                    }
                }
            });

            view.setCenter(viewer);
        }

        return viewer;
    }

    @Override
    public void requestFocus() {
        applyCss();
        (candidate && layout == LayoutType.VIEW ? viewer() : editor).requestFocus();
    }

    private RRToggleButton createLayoutButton(LayoutType type, Ikon icon, String tooltipKey, ToggleGroup group) {
        var button = new RRToggleButton("", icon);
        styleButton(button, tooltipKey);
        button.setId("entity-layout-" + type.name().toLowerCase(Locale.ROOT));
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
        boolean hasView = candidate;
        List<Node> items = new ArrayList<>();
        if (!hasView || layout != LayoutType.VIEW) {
            items.add(source);
        }

        if (hasView && layout != LayoutType.TEXT) {
            items.add(view);
        }

        setTop(hasView ? toolbar : null);
        boolean preview = hasView && layout != LayoutType.TEXT;
        playback.setManaged(preview);
        playback.setVisible(preview);
        modelChoice.setManaged(preview && models.size() > 1);
        modelChoice.setVisible(modelChoice.isManaged());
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

    private void invalidateFrame() {
        generation++;
        frameQueued = false;
        if (viewer != null) {
            viewer.setMotion(null);
            viewer.setPlaying(false);
        }
    }

    private void cancelWork() {
        invalidateFrame();
        if (reading != null) {
            reading.cancel();
            reading = null;
        }
    }

    private void scheduleRefresh() {
        if (closed)
            return;

        if (layout != LayoutType.TEXT) {
            suspendPreview();
        }

        debounce.playFromStart();
    }

    private void suspendPreview() {
        cancelWork();
        modelChoice.setDisable(true);
        playback.setDisable(true);
        animationControls.setDisable(true);
    }

    private void refresh() {
        if (closed)
            return;

        debounce.stop();
        candidate = MODEL_TYPES.matcher(editor.getText()).find();
        if (!candidate) {
            if (toolbar != null) {
                stopObservingWorkspace();
                clearPreview();
                showLayout(LayoutType.TEXT);
            }

            return;
        }

        if (toolbar == null) {
            initializeControls();
        }

        arrange();
        if (layout == LayoutType.TEXT || store == null)
            return;

        suspendPreview();
        if (workspaceChanges == null) {
            DocumentStore observed = store;
            workspaceChanges = observed.onChange(() -> Platform.runLater(() -> {
                if (store == observed && layout != LayoutType.TEXT) {
                    scheduleRefresh();
                }
            }));
        }

        WorkspaceSnapshot workspace = store.capture();
        if (!(workspace.document(editor.getDocumentId()).orElse(null) instanceof TextDocumentSnapshot snapshot))
            return;

        var cancellation = new CancellationTokenSource(providerLifetime);
        reading = cancellation;
        var context = new FeatureRequestContext(workspace, snapshot, cancellation.token(), Deadline.after(READ_BUDGET));
        Path path = file;
        Path root = editor.getProject().getPath();
        boolean autoTexture = texture == null;
        status.pseudoClassStateChanged(ERROR, false);
        status.setText(L18n.localize("railroad.entity.model.loading"));
        worker.execute(() -> {
            try {
                context.checkActive();
                JavaWorkspaceAnalysis analysis = analyses.apply(context);
                List<Model> found = session.read(path, snapshot.text().toString(), analysis, workspace,
                    context::checkActive);
                context.checkActive();
                Texture image = autoTexture && root != null && !found.isEmpty()
                    ? findTexture(root, found.getFirst().name()).orElse(null)
                    : null;
                context.checkActive();
                Platform.runLater(() -> {
                    if (!finishRead(cancellation, workspace))
                        return;

                    if (image != null) {
                        texture = image;
                    }

                    apply(found);
                });
            } catch (RuntimeException exception) {
                if (!(exception instanceof CancellationException)) {
                    Railroad.LOGGER.error("Failed to read the entity models of {}", path, exception);
                }

                Platform.runLater(() -> {
                    if (finishRead(cancellation, workspace)) {
                        showFailure(exception);
                    }
                });
            }
        });
    }

    private boolean finishRead(CancellationTokenSource cancellation, WorkspaceSnapshot captured) {
        if (closed || reading != cancellation || store == null)
            return false;

        reading = null;
        if (store.capture().revision() != captured.revision()) {
            scheduleRefresh();
            return false;
        }

        return true;
    }

    private void clearPreview() {
        if (toolbar == null)
            return;

        cancelWork();
        shown = null;
        models = List.of();
        base = null;
        posed = null;
        modelChoice.getItems().clear();
        modelChoice.setValue(null);
        animate.setSelected(false);
        animationControls.setVisible(false);
        stateControls.getChildren().clear();
        if (viewer != null) {
            viewer.setContent(SceneNode.EMPTY);
        }
    }

    private void apply(List<Model> found) {
        if (found.isEmpty()) {
            clearPreview();
            arrange();
            status.setText(L18n.localize("railroad.entity.model.no_model"));
            return;
        }

        String previous = modelChoice.getValue();
        models = found;
        modelChoice.setDisable(false);
        changing = true;
        try {
            modelChoice.setItems(FXCollections.observableArrayList(found.stream().map(Model::name).toList()));
            modelChoice.setValue(found.stream().map(Model::name).filter(name -> name.equals(previous)).findFirst()
                .orElse(found.stream().filter(model -> model.model() != null).map(Model::name).findFirst()
                    .orElse(found.getFirst().name())));
        } finally {
            changing = false;
        }

        arrange();
        show(selected());
    }

    private @Nullable Model selected() {
        String name = modelChoice.getValue();
        return models.stream().filter(model -> model.name().equals(name)).findFirst().orElse(null);
    }

    private void show(@Nullable Model model) {
        if (model == null || closed)
            return;

        invalidateFrame();
        if (model.model() == null) {
            // Keep the last valid scene visible while the user edits an incomplete factory.
            playback.setDisable(true);
            animationControls.setDisable(true);
            showFailure(Objects.requireNonNull(model.problem()));
            return;
        }

        if (shown == null || !shown.name().equals(model.name())) {
            clearMotion();
        }

        shown = model;
        status.setText("");
        playback.setDisable(false);
        animationControls.setDisable(false);
        EntityModel entity = model.model().model();
        base = entity.scene(texture == null || entity.textureWidth() == 0 ? PLAIN : texture);
        posed = base.transformedBy(EntityModel.STANDING);
        viewer().setContent(posed);
        boolean canAnimate = model.animation() != null;
        MotionControls motion = canAnimate ? model.animation().motionControls() : MotionControls.NONE;
        walkSpeed.setVisible(motion.walking());
        headYaw.setVisible(motion.headYaw());
        headPitch.setVisible(motion.headPitch());
        animate.setDisable(!canAnimate);
        animationControls.setVisible(canAnimate);
        if (!canAnimate) {
            animate.setSelected(false);
        }

        configureState(model);
        updateMotion();
        if (!animate.isSelected() && (poseRequested || overrides.containsKey(model.name()))) {
            requestFrame();
        }
    }

    private void configureState(Model model) {
        boolean expanded = !stateControls.getChildren().isEmpty()
            && stateControls.getChildren().getFirst() instanceof EntityRenderStateControls previous
            && previous.isExpanded();
        stateControls.getChildren().clear();
        if (model.animation() == null || model.animation().inputs().isEmpty()) {
            overrides.remove(model.name());
            return;
        }

        var fields = new EntityRenderStateControls(model.animation().inputs(),
            overrides.getOrDefault(model.name(), RenderState.DEFAULT), state -> {
                overrides.put(model.name(), state);
                previewPose();
            });

        fields.setExpanded(expanded);
        if (overrides.containsKey(model.name())) {
            overrides.put(model.name(), fields.state());
        }

        stateControls.getChildren().add(fields);
    }

    private void clearMotion() {
        changing = true;
        try {
            animate.setSelected(false);
            walkSpeed.setValue(0);
            headYaw.setValue(0);
            headPitch.setValue(0);
            age = 0;
            walkPosition = 0;
            poseRequested = false;
        } finally {
            changing = false;
        }
    }

    private void resetPose() {
        if (shown == null || base == null)
            return;

        invalidateFrame();
        clearMotion();
        overrides.remove(shown.name());
        configureState(shown);
        status.setText("");
        posed = base.transformedBy(EntityModel.STANDING);
        viewer().setContent(posed);
        updateMotion();
    }

    private void showFailure(RuntimeException problem) {
        animate.setSelected(false);
        invalidateFrame();
        status.pseudoClassStateChanged(ERROR, true);
        animate.setIcon(FontAwesomeSolid.PLAY);
        if (problem instanceof CancellationException) {
            status.setText(L18n.localize("railroad.entity.model.timeout"));
            return;
        }

        CodeLocation location = problem instanceof EvaluationException evaluation ? evaluation.location() : null;
        String message = Objects.requireNonNullElse(problem.getMessage(), problem.getClass().getSimpleName());
        status.setText(location == null
            ? L18n.localize("railroad.entity.model.problem", message)
            : L18n.localize("railroad.entity.model.problem_at", location.line(), message));
    }

    private void previewPose() {
        if (changing || shown == null || shown.animation() == null || reading != null || closed)
            return;

        poseRequested = true;
        generation++;
        status.setText("");
        requestFrame();
    }

    private void updateMotion() {
        invalidateFrame();
        lastTicks = Double.NaN;
        boolean playing = animate.isSelected() && shown != null && shown.animation() != null;
        animate.setIcon(playing ? FontAwesomeSolid.PAUSE : FontAwesomeSolid.PLAY);
        if (!playing)
            return;

        poseRequested = true;
        status.setText("");
        viewer().setMotion(ticks -> {
            double elapsed = Double.isNaN(lastTicks) ? 0 : Math.max(0, ticks - lastTicks);
            lastTicks = ticks;
            age += elapsed;
            walkPosition += walkSpeed.getValue() * elapsed;
            if (!framePending) {
                requestFrame();
            }

            return Objects.requireNonNull(posed);
        });

        viewer().setPlaying(true);
    }

    private void requestFrame() {
        Model model = shown;
        if (closed || reading != null || model == null || model.animation() == null || base == null
            || layout == LayoutType.TEXT)
            return;

        if (framePending) {
            frameQueued = true;
            return;
        }

        long request = generation;
        var motion = new Motion((float) age, (float) walkPosition, (float) walkSpeed.getValue(),
            (float) headYaw.getValue(), (float) headPitch.getValue());
        RenderState state = overrides.getOrDefault(model.name(), RenderState.DEFAULT);
        SceneNode scene = base;
        framePending = true;
        worker.execute(() -> {
            try {
                Deadline deadline = Deadline.after(FRAME_BUDGET);
                EntityPart parts = session.animate(model.animation(), motion, state, () -> {
                    if (request != generation || providerLifetime.isCancellationRequested())
                        throw new CancellationException();

                    if (deadline.isExpired())
                        throw new DeadlineExceededException();
                });

                SceneNode next = pose(scene, parts).transformedBy(EntityModel.STANDING);
                Platform.runLater(() -> finishFrame(request, next, null));
            } catch (RuntimeException exception) {
                Platform.runLater(() -> finishFrame(request, null, exception));
            }
        });
    }

    private void finishFrame(long request, @Nullable SceneNode next, @Nullable RuntimeException failure) {
        framePending = false;
        if (closed)
            return;

        if (request == generation) {
            if (failure != null) {
                showFailure(failure);
            } else {
                posed = next;
                if (!animate.isSelected()) {
                    viewer().setContent(Objects.requireNonNull(next));
                }
            }
        }

        if (frameQueued) {
            frameQueued = false;
            requestFrame();
        }
    }

    /**
     * Gives the parts of a scene the poses of a model, keeping their meshes.
     */
    private static SceneNode pose(SceneNode node, EntityPart part) {
        List<SceneNode> children = new ArrayList<>(node.children().size());
        for (SceneNode child : node.children()) {
            EntityPart posed = part.children().get(child.name());
            children.add(posed == null ? child : pose(child, posed));
        }

        return node.toBuilder().transform(part.pose().matrix())
            .mesh(part.cubes().isEmpty() ? Mesh.EMPTY : node.mesh()).children(children).build();
    }

    private void reveal(CodeLocation location) {
        Path target = location.unit().path();
        if (file.equals(target)) {
            if (!location.unit().text().equals(editor.getText()))
                return;

            editor.selectRange(location.start(), location.end());
            editor.requestFollowCaret();
            if (layout == LayoutType.VIEW) {
                showLayout(LayoutType.SPLIT);
            }

            editor.requestFocus();
        } else if (target != null) {
            Services.EDITOR_TAB_MANAGER.openAndFocus(target);
        }
    }

    private void chooseTexture() {
        var chooser = new FileChooser();
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG", "*.png"));
        File chosen = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (chosen == null)
            return;

        try (InputStream input = Files.newInputStream(chosen.toPath())) {
            texture = texture(chosen.getName(), new Image(input));
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to read the texture {}", chosen, exception);
            return;
        }

        show(shown);
    }

    /**
     * Looks for a texture named like the model in the project's entity textures, such as {@code allay.png} for
     * {@code AllayModel}.
     */
    private static Optional<Texture> findTexture(Path root, String modelName) {
        String name = modelName.substring(0, modelName.indexOf('.')).replaceAll("(Entity)?Model$", "")
            .replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
        if (name.isEmpty())
            return Optional.empty();

        try (var files = Files.find(root.resolve("src"), 12, (path, attributes) -> attributes.isRegularFile()
            && path.getFileName().toString().equals(name + ".png")
            && path.toString().replace('\\', '/').contains("/textures/entity/"))) {
            Path found = files.findFirst().orElse(null);
            if (found == null)
                return Optional.empty();

            try (InputStream input = Files.newInputStream(found)) {
                return Optional.of(texture(found.getFileName().toString(), new Image(input)));
            }
        } catch (IOException exception) {
            return Optional.empty();
        }
    }

    private static Texture texture(String name, Image image) {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        int[] pixels = new int[width * height];
        PixelReader reader = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                pixels[y * width + x] = reader.getArgb(x, y);
            }
        }

        return Texture.of(name, width, height, pixels);
    }
}
