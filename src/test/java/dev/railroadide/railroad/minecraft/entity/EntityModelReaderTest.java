package dev.railroadide.railroad.minecraft.entity;

import dev.railroadide.modelrenderer.mesh.Direction;
import dev.railroadide.modelrenderer.minecraft.entity.EntityCube;
import dev.railroadide.modelrenderer.minecraft.entity.EntityModel;
import dev.railroadide.modelrenderer.minecraft.entity.EntityPart;
import dev.railroadide.modelrenderer.minecraft.entity.PartPose;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceConfigurationSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceSnapshot;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.impl.java.eval.CodeLocation;
import dev.railroadide.railroad.ide.sst.impl.java.eval.EvaluationException;
import dev.railroadide.railroad.ide.sst.impl.java.eval.JavaInterpreter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceUnit;
import dev.railroadide.railroad.minecraft.entity.EntityModelReader.ReadModel;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.Model;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.Motion;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.RenderState;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

public class EntityModelReaderTest {
    private static final String WISP = """
        package example;

        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.model.geom.ModelPart;
        import net.minecraft.client.model.geom.PartPose;
        import net.minecraft.client.model.geom.builders.CubeDeformation;
        import net.minecraft.client.model.geom.builders.CubeListBuilder;
        import net.minecraft.client.model.geom.builders.LayerDefinition;
        import net.minecraft.client.model.geom.builders.MeshDefinition;
        import net.minecraft.client.model.geom.builders.PartDefinition;
        import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;

        public class WispModel extends EntityModel<LivingEntityRenderState> {
            private final ModelPart head;

            public WispModel(ModelPart root) {
                super(root);
                this.head = root.getChild("head");
            }

            public static LayerDefinition createBodyLayer() {
                MeshDefinition mesh = new MeshDefinition();
                PartDefinition root = mesh.getRoot();
                root.addOrReplaceChild("head", CubeListBuilder.create().texOffs(0, 0).addBox(-4, -8, -4, 8, 8, 8),
                    PartPose.offset(0, 6, 0));
                for (int i = 0; i < 2; i++) {
                    root.addOrReplaceChild("arm" + i, CubeListBuilder.create().texOffs(32, 0).mirror()
                        .addBox(-1, 0, -1, 2, 10, 2, new CubeDeformation(0.25F)), PartPose.offset(i == 0 ? -5 : 5, 6, 0));
                }

                return LayerDefinition.create(mesh, 64, 32);
            }

            @Override
            public void setupAnim(LivingEntityRenderState state) {
                super.setupAnim(state);
                this.head.yRot = state.yRot * ((float) Math.PI / 180F);
                this.head.y = this.head.y + state.walkAnimationSpeed * 2;
            }
        }
        """;

    private static final WorkspaceSnapshot EMPTY = new WorkspaceSnapshot("entity-models", Map.of(),
        new WorkspaceConfigurationSnapshot(0, Set.of()), 0);

    @TempDir
    public Path directory;

    @Test
    public void readsModelsWithMinecraftsOwnBuilders() throws Exception {
        ReadModel read = read(WISP);

        var arm = new EntityCube(new Vector3f(-1, 0, -1), new Vector3f(2, 10, 2), new Vector3f(0.25F), 32, 0, true, 1,
            1, EnumSet.allOf(Direction.class));
        var expected = new EntityModel(new EntityPart(PartPose.ZERO)
            .withChild("head", new EntityPart(PartPose.offset(0, 6, 0),
                new EntityCube(new Vector3f(-4, -8, -4), new Vector3f(8), 0, 0)))
            .withChild("arm0", new EntityPart(PartPose.offset(-5, 6, 0), arm))
            .withChild("arm1", new EntityPart(PartPose.offset(5, 6, 0), arm)), 64, 32);
        assertEquals(expected, read.model());
    }

    @Test
    public void usesNoDeformationUnitScaleAndFalseForScaleFlags() throws Exception {
        String text = """
            package example;

            import net.minecraft.client.model.geom.PartPose;
            import net.minecraft.client.model.geom.builders.CubeDeformation;
            import net.minecraft.client.model.geom.builders.CubeListBuilder;
            import net.minecraft.client.model.geom.builders.MeshDefinition;

            public class ArmorModel {
                public static MeshDefinition createMesh(CubeDeformation grow, float scale, boolean scaled) {
                    MeshDefinition mesh = new MeshDefinition();
                    mesh.getRoot().addOrReplaceChild("plate",
                        CubeListBuilder.create().addBox(0, 0, 0, scale, scaled ? 2 : 1, 1, grow), PartPose.ZERO);
                    return mesh;
                }
            }
            """;
        JavaWorkspaceAnalysis analysis = MinecraftModelFixtures.analysis(directory, "example/ArmorModel.java", text);
        JavaInterpreter interpreter = MinecraftModelFixtures.interpreter(analysis);
        var unit = new SourceUnit(directory.resolve("example/ArmorModel.java"), text,
            JavaSemanticAnalyzer.analyzeFacts(text, analysis), true);
        SourceClass.Method factory = EntityModelReader.factories(interpreter.classes().load(unit).getFirst())
            .getFirst();
        interpreter.begin(() -> {
        });

        ReadModel read = new EntityModelReader(interpreter).read(factory);

        EntityCube plate = read.model().root().children().get("plate").cubes().getFirst();
        assertEquals(new Vector3f(1, 1, 1), plate.size());
        assertEquals(new Vector3f(), plate.grow());
        assertEquals(64, read.model().textureWidth());
    }

    @Test
    public void refreshesLibraryCodeWhenAConfiguredJarIsReplacedInPlace() throws Exception {
        String file = "example/BoxModel.java";
        String source = MinecraftModelFixtures.ROTOR_MODEL;
        var original = MinecraftModelFixtures.libraryAnalysis(directory, file, source);
        var session = new EntityModelSession();
        Model before = session.read(directory.resolve(file), source, original, EMPTY, () -> {
        }).getFirst();
        assertEquals(32, before.model().model().textureHeight());

        Map<String, String> library = new HashMap<>(MinecraftModelFixtures.MINECRAFT);
        library.compute("net.minecraft.client.model.geom.builders.MaterialDefinition",
            (_, text) -> text.replace("this.yTexSize = yTexSize;", "this.yTexSize = yTexSize * 2;"));
        var rebuilt = MinecraftModelFixtures.libraryAnalysis(directory, file, source, library);
        assertEquals(original.classpath(), rebuilt.classpath());
        var refreshed = new WorkspaceSnapshot(EMPTY.projectId(), Map.of(), new WorkspaceConfigurationSnapshot(1,
            Set.of()), 1);
        for (EntityModelSession preview : List.of(session, new EntityModelSession())) {
            Model after = preview.read(directory.resolve(file), source, rebuilt, refreshed, () -> {
            }).getFirst();
            assertEquals(64, after.model().model().textureHeight());
        }
    }

    @Test
    public void tracesEachBoxToTheCallThatAddedIt() throws Exception {
        ReadModel read = read(WISP);

        EntityCube head = read.model().root().children().get("head").cubes().getFirst();
        assertEquals("addBox(-4, -8, -4, 8, 8, 8)", text(read.locations().get(head)));
        EntityCube arm = read.model().root().children().get("arm1").cubes().getFirst();
        assertEquals("addBox(-1, 0, -1, 2, 10, 2, new CubeDeformation(0.25F))", text(read.locations().get(arm)));
        assertEquals(line(".addBox(-1, 0, -1"), read.locations().get(arm).line());
    }

    @Test
    public void reportsCodeThatFailsWhereTheUserWroteIt() throws Exception {
        String broken = WISP.replace("PartPose.offset(0, 6, 0)", "PartPose.offset(0, 6 / (1 - 1), 0)");

        EvaluationException problem = assertThrows(EvaluationException.class, () -> read(broken));

        assertInstanceOf(ArithmeticException.class, problem.thrown());
        assertEquals(line("PartPose.offset(0, 6 / (1 - 1), 0)"), problem.location().line());
    }

    @Test
    public void animatesWithTheModelsOwnCodeAndResetsEachFrame() throws Exception {
        JavaWorkspaceAnalysis analysis = MinecraftModelFixtures.analysis(directory, "example/WispModel.java", WISP);
        var session = new EntityModelSession();
        List<Model> models = session.read(directory.resolve("example/WispModel.java"), WISP, analysis,
            EMPTY, () -> {
            });

        Model model = models.getFirst();
        assertEquals("WispModel.createBodyLayer", model.name());
        assertNotNull(model.animation(), () -> String.valueOf(model.problem()));
        assertEquals(new MotionControls(true, true, false), model.animation().motionControls());
        EntityPart posed = session.animate(model.animation(), new Motion(0, 0, 1, 90, 0), () -> {
        });

        PartPose head = posed.children().get("head").pose();
        assertEquals((float) Math.PI / 2, head.yRot(), 1e-6);
        assertEquals(8, head.y(), 1e-6);

        posed = session.animate(model.animation(), new Motion(0, 0, 0.5F, 0, 0), () -> {
        });

        assertEquals(7, posed.children().get("head").pose().y(), 1e-6);
    }

    @Test
    public void followsStateReadsInHelpersAndIgnoresPartWritesAndUnusedStateFields() throws Exception {
        String source = WISP.substring(0, WISP.indexOf("this.head.yRot =")) + """
                    pose(state);
                    state.yRot = 0;
                }

                private void pose(LivingEntityRenderState input) {
                    head.yRot = 0;
                    if (input.ageInTicks > 0) head.xRot = input.xRot;
                }
            }
            """;
        assertEquals(new MotionControls(false, false, true), controls(source));
    }

    @Test
    public void usesOnlyReferencedFloatParametersForOlderAnimations() throws Exception {
        String source = WISP.substring(0, WISP.indexOf("@Override")) + """
                public void setAngles(Object entity, float pos, float speed, float age, float yaw, float pitch) {
                    this.head.xRot = pitch;
                    this.head.yRot = age;
                }
            }
            """;
        source = source.replace("extends EntityModel<LivingEntityRenderState>", "").replace("super(root);", "");
        assertEquals(new MotionControls(false, false, true), controls(source));
    }

    @Test
    public void leavesMachinePitchInTheCustomRenderState() throws Exception {
        String source = WISP.substring(0, WISP.indexOf("@Override")) + """
                public record Panel(float pitch, float yaw) {}
                public void setupAnim(Panel state) {
                    head.xRot = state.pitch();
                    head.yRot = state.yaw();
                }
            }
            """;
        var analysis = MinecraftModelFixtures.analysis(directory, "example/WispModel.java", source);
        var session = new EntityModelSession();
        EntityModelSession.Animation animation = session
            .read(directory.resolve("example/WispModel.java"), source, analysis, EMPTY, () -> {
            })
            .getFirst().animation();
        assertNotNull(animation);
        assertEquals(MotionControls.NONE, animation.motionControls());
        var motion = new Motion(0, 0, 0, 0, 30);
        EntityPart pose = session.animate(animation, motion, () -> {
        });

        assertEquals(0F, pose.children().get("head").pose().xRot());
        var panel = new RenderState(Map.of("pitch", "0.8"), Set.of());
        EntityPart adjusted = session.animate(animation, motion, panel, () -> {
        });

        assertEquals(0.8F, adjusted.children().get("head").pose().xRot());
    }

    private MotionControls controls(String source) throws Exception {
        var analysis = MinecraftModelFixtures.analysis(directory, "example/WispModel.java", source);
        Model model = new EntityModelSession().read(directory.resolve("example/WispModel.java"), source, analysis,
            EMPTY, () -> {
            }).getFirst();
        assertNotNull(model.animation());
        return model.animation().motionControls();
    }

    @Test
    public void controlsRecordStateAndRestoresVisibilityAndRotationBetweenFrames() throws Exception {
        String text = MinecraftModelFixtures.ROTOR_MODEL;
        var analysis = MinecraftModelFixtures.analysis(directory, "example/BoxModel.java", text);
        var session = new EntityModelSession();
        Model model = session.read(directory.resolve("example/BoxModel.java"), text, analysis, EMPTY, () -> {
        })
            .getFirst();
        EntityModelSession.Animation animation = model.animation();
        assertNotNull(animation);
        assertEquals(MotionControls.NONE, animation.motionControls());
        assertEquals(List.of("installed", "rotation", "hide", "direction"),
            animation.inputs().stream().map(RenderStateInput::name).toList());
        assertEquals(List.of("FORWARD", "REVERSE"), animation.inputs().getLast().choices());
        var motion = new Motion(20, 0, 0, 0, 0);
        EntityPart original = model.model().model().root().children().get("body");
        assertEquals(1F, original.pose().xScale());
        var hidden = new RenderState(Map.of("hide", "true"), Set.of());
        EntityPart first = session.animate(animation, motion, hidden, () -> {
        }).children().get("body");
        assertTrue(first.cubes().isEmpty());
        assertEquals(0F, first.pose().xScale());

        var reverse = new RenderState(Map.of("installed", "255", "direction", "REVERSE"), Set.of("rotation"));
        for (int i = 0; i < 2; i++) {
            EntityPart next = session.animate(animation, motion, reverse, () -> {
            }).children().get("body");
            assertSame(original.cubes().getFirst(), next.cubes().getFirst());
            assertEquals(1F, next.pose().xScale());
            assertEquals(-Math.PI / 2, next.pose().zRot(), 1e-6);
        }

        assertThrows(IllegalArgumentException.class, () -> animation.inputs().getFirst().parse("2.5"));
        assertThrows(IllegalArgumentException.class, () -> animation.inputs().get(1).parse("NaN"));
        assertThrows(IllegalArgumentException.class, () -> animation.inputs().getLast().parse("MISSING"));
        assertThrows(CancellationException.class,
            () -> session.animate(animation, motion, () -> {
                throw new CancellationException();
            }));
    }

    @Test
    public void treatsAnErasedAnimationParameterAsStaticAndAcceptsBoxedRotation() throws Exception {
        String original = MinecraftModelFixtures.ROTOR_MODEL;
        String prefix = original.substring(0, original.indexOf("public enum Direction"));
        String generic = prefix.replace("class BoxModel", "class BoxModel<T>") + "public void setupAnim(T state) {} }";
        var session = new EntityModelSession();
        Path file = directory.resolve("example/BoxModel.java");
        var analysis = MinecraftModelFixtures.analysis(directory, "example/BoxModel.java", generic);
        Model simple = session.read(file, generic, analysis, EMPTY, () -> {
        }).getFirst();
        assertNotNull(simple.model());
        assertNull(simple.animation());

        String scalar = prefix + "public void setupAnim(Float rotation) { body.xRot = rotation; } }";
        var updated = MinecraftModelFixtures.analysis(directory, "example/BoxModel.java", scalar);
        EntityModelSession.Animation animation = session.read(file, scalar, updated, EMPTY, () -> {
        }).getFirst().animation();
        assertNotNull(animation);
        assertEquals(MotionControls.NONE, animation.motionControls());
        var override = new RenderState(Map.of("rotation", "1.25"), Set.of());
        EntityPart next = session.animate(animation, new Motion(0, 0, 0, 0, 0), override, () -> {
        });

        assertEquals(1.25F, next.children().get("body").pose().xRot());
    }

    @Test
    public void stopsWhenTheResultIsNoLongerWanted() throws Exception {
        JavaWorkspaceAnalysis analysis = MinecraftModelFixtures.analysis(directory, "example/WispModel.java", WISP);
        String endless = WISP.replace("return LayerDefinition.create", "while (true) { }\n        // ");
        var session = new EntityModelSession();
        int[] checks = {0};

        assertThrows(CancellationException.class, () -> session.read(directory.resolve("example/WispModel.java"),
            endless, analysis, EMPTY, () -> {
                if (++checks[0] > 5)
                    throw new CancellationException();
            }));
    }

    private ReadModel read(String text) throws Exception {
        JavaWorkspaceAnalysis analysis = MinecraftModelFixtures.analysis(directory, "example/WispModel.java", text);
        JavaInterpreter interpreter = MinecraftModelFixtures.interpreter(analysis);
        var reader = new EntityModelReader(interpreter);
        var unit = new SourceUnit(directory.resolve("example/WispModel.java"), text,
            JavaSemanticAnalyzer.analyzeFacts(text, analysis), true);
        SourceClass type = interpreter.classes().load(unit).getFirst();
        interpreter.begin(() -> {
        });

        List<SourceClass.Method> factories = EntityModelReader.factories(type);
        assertEquals(List.of("createBodyLayer"), factories.stream().map(SourceClass.Method::name).toList());
        return reader.read(factories.getFirst());
    }

    private static int line(String text) {
        List<String> lines = WISP.replace("PartPose.offset(0, 6, 0)", "PartPose.offset(0, 6 / (1 - 1), 0)").lines()
            .toList();
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).contains(text))
                return index + 1;
        }

        throw new AssertionError(text);
    }

    private static String text(CodeLocation location) {
        return location.unit().text().substring(location.start(), location.end());
    }
}
