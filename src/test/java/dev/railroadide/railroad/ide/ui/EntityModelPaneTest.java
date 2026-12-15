package dev.railroadide.railroad.ide.ui;

import dev.railroadide.modelrenderer.mesh.Face;
import dev.railroadide.modelrenderer.render.Hit;
import dev.railroadide.modelrenderer.scene.SceneNode;
import dev.railroadide.railroad.ide.WorkspaceModes;
import dev.railroadide.railroad.ide.language.EditorOpenView;
import dev.railroadide.railroad.ide.language.LanguageSupportRegistry;
import dev.railroadide.railroad.ide.language.LanguageSupports;
import dev.railroadide.railroad.ide.language.impl.JavaLanguageSupport;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.document.api.DefaultDocumentStore;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceConfigurationSnapshot;
import dev.railroadide.railroad.ide.sst.request.api.CancellationToken;
import dev.railroadide.railroad.ide.ui.JsonResourcePane.LayoutType;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorConfig;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorPane;
import dev.railroadide.railroad.minecraft.entity.MinecraftModelFixtures;
import dev.railroadide.railroad.project.RailroadProject;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javafx.scene.Node;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.onFx;
import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.startFx;
import static org.junit.jupiter.api.Assertions.*;

public class EntityModelPaneTest {
    private static final String FILE = "example/BoxModel.java";
    private static final String MODEL = """
        package example;

        import net.minecraft.client.model.geom.PartPose;
        import net.minecraft.client.model.geom.builders.CubeListBuilder;
        import net.minecraft.client.model.geom.builders.LayerDefinition;
        import net.minecraft.client.model.geom.builders.MeshDefinition;

        public class BoxModel {
            public static LayerDefinition createBodyLayer() {
                MeshDefinition mesh = new MeshDefinition();
                mesh.getRoot().addOrReplaceChild("body", CubeListBuilder.create().addBox(-4, 0, -2, 8, 12, 4),
                    PartPose.offset(0, 12, 0));
                return LayerDefinition.create(mesh, 64, 32);
            }
        }
        """;

    @TempDir
    public Path directory;
    private CodeEditorPane editor;
    private EntityModelPane pane;
    private EditorOpenView opened;
    private final AtomicInteger reads = new AtomicInteger();

    @BeforeAll
    public static void initializeFx() throws Exception {
        startFx();
        Platform.setImplicitExit(false);
    }

    @AfterEach
    public void close() throws Exception {
        onFx(() -> {
            if (opened != null) {
                opened.closeResources();
            } else if (pane != null) {
                pane.close();
            }

            if (editor == null)
                return null;

            editor.discardChangesOnClose();
            editor.close();
            editor.dispose();
            if (opened != null) {
                LanguageSupportRegistry.runtime().closeProject(editor.getProject());
            }

            return null;
        });
    }

    @Test
    public void javaEditorUsesTheWorkspaceClasspathAndFollowsUnsavedEdits() throws Exception {
        WorkspaceModes.initialize();
        LanguageSupports.initialize();
        JavaWorkspaceAnalysis analysis = MinecraftModelFixtures.libraryAnalysis(directory, FILE, MODEL);
        var configuration = new WorkspaceConfigurationSnapshot(0, Set.of(":"),
            Map.of("module.:.classpath", analysis.classpath().getFirst().toString(),
                "module.:.sources", directory + ":generated=false"));
        var store = new DefaultDocumentStore("preview", configuration);
        onFx(() -> {
            var project = new RailroadProject(directory, "Java model editor", new WritableImage(1, 1));
            var support = LanguageSupportRegistry.getExpected(JavaLanguageSupport.LANGUAGE_ID);
            opened = support.open(project, DocumentId.create(), directory.resolve(FILE));
            editor = assertInstanceOf(CodeEditorPane.class, opened.activeEditor());
            pane = assertInstanceOf(EntityModelPane.class, opened.content());
            assertSame(editor, opened.fileEditor());
            assertSame(editor.textEditorAccess(), opened.textEditor().orElseThrow());
            store.publishBacking(editor.captureSnapshot());
            editor.setDocumentStore(store);
            opened.setDocumentStore(store);
            new Scene(pane, 900, 500);
            pane.applyCss();
            pane.layout();
            ((ButtonBase) pane.lookup("#entity-layout-split")).fire();
            assertEquals(LayoutType.SPLIT, pane.layoutType());
            return null;
        });

        await(() -> !pane.models().isEmpty());
        onFx(() -> {
            assertEquals(32, pane.models().getFirst().model().model().textureHeight());
            editor.replaceText(MODEL.replace("64, 32", "64, 64"));
            assertTrue(pane.lookup("#entity-reset").isDisabled());
            return null;
        });

        await(() -> pane.models().getFirst().model().model().textureHeight() == 64);
        onFx(() -> {
            assertFalse(pane.lookup("#entity-reset").isDisabled());
            opened.closeResources();
            assertTrue(opened.textEditor().isEmpty());
            return null;
        });
    }

    @Test
    public void showsOnlyTheTextOfOtherJavaFiles() throws Exception {
        open("package example;\n\npublic class Plain {\n}\n");

        Thread.sleep(600);
        onFx(() -> {
            assertNull(pane.getTop());
            assertTrue(pane.models().isEmpty());
            return null;
        });

        assertEquals(0, reads.get());
    }

    @Test
    public void openingModelSourceDoesNotRunItUntilPreviewIsRequested() throws Exception {
        open(MODEL, false);
        onFx(() -> {
            assertEquals(LayoutType.TEXT, pane.layoutType());
            assertNotNull(pane.getTop());
            assertTrue(pane.models().isEmpty());
            assertEquals(0, reads.get());
            ((ButtonBase) pane.lookup("#entity-layout-view")).fire();
            assertEquals(LayoutType.VIEW, pane.layoutType());
            return null;
        });

        await(() -> !pane.models().isEmpty());
        assertEquals(1, reads.get());
    }

    @Test
    public void selectsOverloadedFactoriesAndKeepsTheirRenderStatesSeparate() throws Exception {
        String source = MinecraftModelFixtures.ROTOR_MODEL
            .replace("public static LayerDefinition createBodyLayer() {", """
                public static LayerDefinition createBodyLayer() {
                        return createBodyLayer(12);
                    }

                    public static LayerDefinition createBodyLayer(int y) {
                """).replace("PartPose.offset(0, 12, 0)", "PartPose.offset(0, y, 0)");
        open(source);
        await(() -> !pane.models().isEmpty());
        onFx(() -> {
            ComboBox<?> choice = (ComboBox<?>) pane.lookup(".entity-model-choice");
            assertEquals(List.of("BoxModel.createBodyLayer", "BoxModel.createBodyLayer(int)"), choice.getItems());
            assertEquals(0.75F, body().transform().m31());
            EntityRenderStateControls controls = (EntityRenderStateControls) pane.lookup(".entity-render-state");
            controls.setExpanded(true);
            pane.applyCss();
            pane.layout();
            ((TextField) pane.lookup("#entity-state-installed")).setText("7");

            choice.getSelectionModel().select(1);
            assertEquals(0F, body().transform().m31());
            EntityRenderStateControls second = (EntityRenderStateControls) pane.lookup(".entity-render-state");
            assertTrue(second.state().values().isEmpty());

            choice.getSelectionModel().select(0);
            EntityRenderStateControls first = (EntityRenderStateControls) pane.lookup(".entity-render-state");
            assertEquals("7", first.state().values().get("installed"));
            return null;
        });
    }

    @Test
    public void updatesIndividualSlidersWhenAnUnsavedAnimationChanges() throws Exception {
        String rotor = MinecraftModelFixtures.ROTOR_MODEL;
        String source = rotor.substring(0, rotor.indexOf("public enum Direction")) + """
                public void setupAnim(net.minecraft.client.renderer.entity.state.LivingEntityRenderState state) {
                    body.xRot = state.walkAnimationSpeed;
                }
            }
            """;
        open(source);
        await(() -> !pane.models().isEmpty());
        onFx(() -> {
            assertEquals(List.of(true, false, false), visibleMotionControls());
            editor.replaceText(source.replace("state.walkAnimationSpeed", "state.yRot + state.xRot"));
            return null;
        });

        await(() -> visibleMotionControls().equals(List.of(false, true, true)));
    }

    private List<Boolean> visibleMotionControls() {
        HBox row = (HBox) pane.lookup(".entity-model-controls");
        assertTrue(row.isVisible());
        assertTrue(row.isManaged());
        return row.getChildren().stream().map(child -> {
            assertEquals(child.isVisible(), child.isManaged());
            return child.isVisible();
        }).toList();
    }

    @Test
    public void showsGeometryBeforePlaybackAndAppliesTheLatestStateWithoutLosingSourceMapping() throws Exception {
        open(MinecraftModelFixtures.ROTOR_MODEL);
        await(() -> !pane.models().isEmpty());
        onFx(() -> {
            assertFalse(pane.viewer().isPlaying());
            assertNull(pane.viewer().getMotion());
            assertNotEquals(0F, body().transform().determinant3x3());
            assertFalse(body().mesh().faces().isEmpty());
            pane.applyCss();
            pane.layout();
            Node motion = pane.lookup(".entity-model-controls");
            assertFalse(motion.isVisible());
            assertFalse(motion.isManaged());
            EntityRenderStateControls controls = (EntityRenderStateControls) pane.lookup(".entity-render-state");
            assertNotNull(controls);
            assertTrue(controls.isVisible());
            controls.setExpanded(true);
            pane.applyCss();
            pane.layout();
            TextField installed = (TextField) pane.lookup("#entity-state-installed");
            installed.setText("255");
            ComboBox<?> hide = (ComboBox<?>) pane.lookup("#entity-state-hide");
            hide.getSelectionModel().select(1);
            return null;
        });

        await(() -> body().mesh().faces().isEmpty());
        onFx(() -> {
            ComboBox<?> hide = (ComboBox<?>) pane.lookup("#entity-state-hide");
            hide.getSelectionModel().select(2);
            TextField rotation = (TextField) pane.lookup("#entity-state-rotation");
            rotation.setText("0.25");
            rotation.setText("0.5");
            rotation.setText("1.5");
            return null;
        });

        await(() -> !body().mesh().faces().isEmpty()
            && Math.abs(body().transform().m00() - Math.cos(1.5)) < 1e-5);
        onFx(() -> {
            SceneNode body = body();
            pane.viewer().getOnPicked().accept(new Hit(List.of(body), body.mesh().faces().getFirst(), new Vector3f(),
                new Matrix4f()));
            assertTrue(editor.getSelectedText().startsWith("addBox"));
            ((ButtonBase) pane.lookup("#entity-play")).fire();
            assertTrue(pane.viewer().isPlaying());
            pane.viewer().getMotion().at(0);
            ((ButtonBase) pane.lookup("#entity-reset")).fire();
            assertFalse(pane.viewer().isPlaying());
            assertEquals(1F, body().transform().m00(), 1e-5);
            return null;
        });

        Thread.sleep(300);
        assertEquals(1F, onFx(() -> body().transform().m00()), 1e-5);
    }

    private SceneNode body() {
        return pane.viewer().getContent().find("body").orElseThrow();
    }

    @Test
    public void showsTheModelAndSelectsTheCodeOfAClickedBox() throws Exception {
        open(MODEL);
        await(() -> !pane.models().isEmpty());

        onFx(() -> {
            assertNotNull(pane.getTop());
            assertNotNull(pane.models().getFirst().model(), () -> String.valueOf(pane.models().getFirst().problem()));
            SceneNode body = pane.viewer().getContent().find("body").orElseThrow();
            Face face = body.mesh().faces().getFirst();
            pane.viewer().getOnPicked().accept(new Hit(List.of(body), face, new Vector3f(), new Matrix4f()));
            assertEquals("addBox(-4, 0, -2, 8, 12, 4)", editor.getSelectedText());
            return null;
        });
    }

    @Test
    public void keepsTheLastModelWhileTheCodeIsBroken() throws Exception {
        open(MODEL);
        await(() -> !pane.models().isEmpty() && pane.models().getFirst().model() != null);
        SceneNode shown = onFx(() -> pane.viewer().getContent());

        onFx(() -> {
            editor.replaceText(MODEL.replace("PartPose.offset(0, 12, 0)", "PartPose.offset(0, 12 / 0, 0)"));
            return null;
        });

        await(() -> pane.models().getFirst().problem() != null);

        onFx(() -> {
            assertSame(shown, pane.viewer().getContent());
            return null;
        });
    }

    @Test
    public void stopsFollowingTheTextWhenClosed() throws Exception {
        open(MODEL);
        await(() -> !pane.models().isEmpty());
        int before = reads.get();

        onFx(() -> {
            pane.close();
            editor.replaceText(MODEL.replace("64, 32", "64, 64"));
            return null;
        });

        Thread.sleep(800);

        assertEquals(before, reads.get());
    }

    private void open(String text) throws Exception {
        open(text, true);
    }

    private void open(String text, boolean preview) throws Exception {
        Path file = directory.resolve(FILE);
        JavaWorkspaceAnalysis analysis = MinecraftModelFixtures.libraryAnalysis(directory, FILE, text);
        var store = new DefaultDocumentStore("test", new WorkspaceConfigurationSnapshot(0, Set.of()));
        onFx(() -> {
            var project = new RailroadProject(directory, "Entity models", new WritableImage(1, 1));
            editor = new CodeEditorPane(project, DocumentId.create(), file,
                new CodeEditorConfig("java", null, null, null, null, null));
            store.publishBacking(editor.captureSnapshot());
            editor.setDocumentStore(store);
            pane = new EntityModelPane(editor, _ -> {
                reads.incrementAndGet();
                return analysis;
            }, CancellationToken.none());

            new Scene(pane, 900, 500);
            pane.attach(store);
            if (preview && pane.getTop() != null) {
                pane.applyLayout(LayoutType.SPLIT);
            }

            pane.applyCss();
            pane.layout();
            return null;
        });
    }

    private static void await(BooleanSupplier condition) {
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            while (!onFx(condition::getAsBoolean)) {
                Thread.sleep(25);
            }
        });
    }
}
