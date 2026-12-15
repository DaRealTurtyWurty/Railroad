package dev.railroadide.railroad.minecraft.entity;

import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.impl.java.eval.JavaInterpreter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceUnit;
import dev.railroadide.railroad.ide.sst.project.CompositeJavaSymbolIndex;
import dev.railroadide.railroad.ide.sst.project.JavaJdkSymbolIndex;
import dev.railroadide.railroad.ide.sst.project.JavaLibrarySymbolIndex;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticExtractor;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticIndex;

import javax.tools.ToolProvider;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/**
 * Small versions of Minecraft's model classes under Mojang's names. They behave like the real ones where the reader
 * depends on it: boxes are defined when they are added and only made when the model is baked.
 */
public final class MinecraftModelFixtures {
    /**
     * Minecraft's classes by qualified name.
     */
    public static final Map<String, String> MINECRAFT = Map.ofEntries(
        Map.entry("net.minecraft.core.Direction", """
            package net.minecraft.core;

            public enum Direction {
                DOWN, UP, NORTH, SOUTH, WEST, EAST
            }
            """),
        Map.entry("net.minecraft.client.model.geom.PartPose", """
            package net.minecraft.client.model.geom;

            public record PartPose(float x, float y, float z, float xRot, float yRot, float zRot, float xScale,
                float yScale, float zScale) {
                public static final PartPose ZERO = offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);

                public static PartPose offset(float x, float y, float z) {
                    return offsetAndRotation(x, y, z, 0.0F, 0.0F, 0.0F);
                }

                public static PartPose offsetAndRotation(float x, float y, float z, float xRot, float yRot,
                    float zRot) {
                    return new PartPose(x, y, z, xRot, yRot, zRot, 1.0F, 1.0F, 1.0F);
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.ModelPart", """
            package net.minecraft.client.model.geom;

            import java.util.List;
            import java.util.Map;
            import java.util.NoSuchElementException;
            import java.util.Set;
            import net.minecraft.core.Direction;

            public final class ModelPart {
                public float x;
                public float y;
                public float z;
                public float xRot;
                public float yRot;
                public float zRot;
                public float xScale = 1.0F;
                public float yScale = 1.0F;
                public float zScale = 1.0F;
                public boolean visible = true;
                public boolean skipDraw;
                private final List<ModelPart.Cube> cubes;
                private final Map<String, ModelPart> children;
                private PartPose initialPose = PartPose.ZERO;

                public ModelPart(List<ModelPart.Cube> cubes, Map<String, ModelPart> children) {
                    this.cubes = cubes;
                    this.children = children;
                }

                public ModelPart getChild(String name) {
                    ModelPart result = this.children.get(name);
                    if (result == null) {
                        throw new NoSuchElementException("Can't find part " + name);
                    }

                    return result;
                }

                public void setInitialPose(PartPose pose) {
                    this.initialPose = pose;
                }

                public void resetPose() {
                    this.loadPose(this.initialPose);
                    this.children.values().forEach(ModelPart::resetPose);
                }

                public void loadPose(PartPose pose) {
                    this.x = pose.x();
                    this.y = pose.y();
                    this.z = pose.z();
                    this.xRot = pose.xRot();
                    this.yRot = pose.yRot();
                    this.zRot = pose.zRot();
                }

                public static class Cube {
                    public final float minX;

                    public Cube(int u, int v, float x, float y, float z, float width, float height, float depth,
                        float growX, float growY, float growZ, boolean mirror, float textureWidth,
                        float textureHeight, Set<Direction> faces) {
                        throw new IllegalStateException("Boxes are made into polygons only in the game");
                    }
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.CubeDeformation", """
            package net.minecraft.client.model.geom.builders;

            public class CubeDeformation {
                public static final CubeDeformation NONE = new CubeDeformation(0.0F);
                final float growX;
                final float growY;
                final float growZ;

                public CubeDeformation(float growX, float growY, float growZ) {
                    this.growX = growX;
                    this.growY = growY;
                    this.growZ = growZ;
                }

                public CubeDeformation(float grow) {
                    this(grow, grow, grow);
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.CubeDefinition", """
            package net.minecraft.client.model.geom.builders;

            import java.util.EnumSet;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.core.Direction;

            public final class CubeDefinition {
                private final int u;
                private final int v;
                private final float[] box;
                private final CubeDeformation grow;
                private final boolean mirror;

                public CubeDefinition(int u, int v, float[] box, CubeDeformation grow, boolean mirror) {
                    this.u = u;
                    this.v = v;
                    this.box = box;
                    this.grow = grow;
                    this.mirror = mirror;
                }

                public ModelPart.Cube bake(int textureWidth, int textureHeight) {
                    return new ModelPart.Cube(u, v, box[0], box[1], box[2], box[3], box[4], box[5], grow.growX,
                        grow.growY, grow.growZ, mirror, textureWidth, textureHeight, EnumSet.allOf(Direction.class));
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.CubeListBuilder", """
            package net.minecraft.client.model.geom.builders;

            import java.util.ArrayList;
            import java.util.List;

            public class CubeListBuilder {
                private final List<CubeDefinition> cubes = new ArrayList<>();
                private int xTexOffs;
                private int yTexOffs;
                private boolean mirror;

                public static CubeListBuilder create() {
                    return new CubeListBuilder();
                }

                public CubeListBuilder texOffs(int x, int y) {
                    this.xTexOffs = x;
                    this.yTexOffs = y;
                    return this;
                }

                public CubeListBuilder mirror() {
                    this.mirror = true;
                    return this;
                }

                public CubeListBuilder addBox(float x, float y, float z, float width, float height, float depth) {
                    return this.addBox(x, y, z, width, height, depth, CubeDeformation.NONE);
                }

                public CubeListBuilder addBox(float x, float y, float z, float width, float height, float depth,
                    CubeDeformation grow) {
                    this.cubes.add(new CubeDefinition(this.xTexOffs, this.yTexOffs,
                        new float[] {x, y, z, width, height, depth}, grow, this.mirror));
                    return this;
                }

                public List<CubeDefinition> getCubes() {
                    return List.copyOf(this.cubes);
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.PartDefinition", """
            package net.minecraft.client.model.geom.builders;

            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;
            import java.util.Map.Entry;
            import java.util.stream.Collectors;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.client.model.geom.PartPose;

            public class PartDefinition {
                private final List<CubeDefinition> cubes;
                private final PartPose partPose;
                private final Map<String, PartDefinition> children = new HashMap<>();

                PartDefinition(List<CubeDefinition> cubes, PartPose partPose) {
                    this.cubes = cubes;
                    this.partPose = partPose;
                }

                public PartDefinition addOrReplaceChild(String name, CubeListBuilder cubes, PartPose pose) {
                    PartDefinition child = new PartDefinition(cubes.getCubes(), pose);
                    PartDefinition previous = this.children.put(name, child);
                    if (previous != null) {
                        child.children.putAll(previous.children);
                    }

                    return child;
                }

                public ModelPart bake(int textureWidth, int textureHeight) {
                    Map<String, ModelPart> baked = this.children.entrySet().stream().collect(Collectors.toMap(
                        Entry::getKey, entry -> entry.getValue().bake(textureWidth, textureHeight)));
                    ModelPart result = new ModelPart(this.cubes.stream()
                        .map(cube -> cube.bake(textureWidth, textureHeight)).toList(), baked);
                    result.setInitialPose(this.partPose);
                    result.loadPose(this.partPose);
                    return result;
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.MeshDefinition", """
            package net.minecraft.client.model.geom.builders;

            import java.util.List;
            import net.minecraft.client.model.geom.PartPose;

            public class MeshDefinition {
                private final PartDefinition root = new PartDefinition(List.of(), PartPose.ZERO);

                public PartDefinition getRoot() {
                    return this.root;
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.LayerDefinition", """
            package net.minecraft.client.model.geom.builders;

            import net.minecraft.client.model.geom.ModelPart;

            public class LayerDefinition {
                private final MeshDefinition mesh;
                private final MaterialDefinition material;

                private LayerDefinition(MeshDefinition mesh, MaterialDefinition material) {
                    this.mesh = mesh;
                    this.material = material;
                }

                public ModelPart bakeRoot() {
                    return this.mesh.getRoot().bake(this.material.xTexSize, this.material.yTexSize);
                }

                public static LayerDefinition create(MeshDefinition mesh, int width, int height) {
                    return new LayerDefinition(mesh, new MaterialDefinition(width, height));
                }
            }
            """),
        Map.entry("net.minecraft.client.model.geom.builders.MaterialDefinition", """
            package net.minecraft.client.model.geom.builders;

            public class MaterialDefinition {
                final int xTexSize;
                final int yTexSize;

                public MaterialDefinition(int xTexSize, int yTexSize) {
                    this.xTexSize = xTexSize;
                    this.yTexSize = yTexSize;
                }
            }
            """),
        Map.entry("net.minecraft.client.model.EntityModel", """
            package net.minecraft.client.model;

            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.client.renderer.entity.state.EntityRenderState;

            public abstract class EntityModel<T extends EntityRenderState> {
                protected final ModelPart root;

                protected EntityModel(ModelPart root) {
                    this.root = root;
                }

                public void setupAnim(T state) {
                    this.root.resetPose();
                }
            }
            """),
        Map.entry("net.minecraft.client.renderer.entity.state.EntityRenderState", """
            package net.minecraft.client.renderer.entity.state;

            import net.minecraft.core.Direction;

            public class EntityRenderState {
                public float ageInTicks;
                public Direction facing = Direction.valueOf(System.getProperty("facing"));
            }
            """),
        Map.entry("net.minecraft.client.renderer.entity.state.LivingEntityRenderState", """
            package net.minecraft.client.renderer.entity.state;

            public class LivingEntityRenderState extends EntityRenderState {
                public float walkAnimationPos;
                public float walkAnimationSpeed;
                public float yRot;
                public float xRot;
            }
            """));

    public static final String ROTOR_MODEL = """
        package example;

        import net.minecraft.client.model.geom.ModelPart;
        import net.minecraft.client.model.geom.PartPose;
        import net.minecraft.client.model.geom.builders.CubeListBuilder;
        import net.minecraft.client.model.geom.builders.LayerDefinition;
        import net.minecraft.client.model.geom.builders.MeshDefinition;

        public class BoxModel {
            private final ModelPart body;

            public BoxModel(ModelPart root) {
                this.body = root.getChild("body");
            }

            public static LayerDefinition createBodyLayer() {
                MeshDefinition mesh = new MeshDefinition();
                mesh.getRoot().addOrReplaceChild("body", CubeListBuilder.create().addBox(-4, 0, -2, 8, 12, 4),
                    PartPose.offset(0, 12, 0));
                return LayerDefinition.create(mesh, 64, 32);
            }

            public enum Direction { FORWARD, REVERSE }
            public record RotorState(int installed, float rotation, boolean hide, Direction direction) {}

            public void setupAnim(RotorState state) {
                if (state.installed() == 0) body.visible = false;
                if (state.hide()) body.skipDraw = true;
                body.zRot += state.direction() == Direction.REVERSE ? -state.rotation() : state.rotation();
            }
        }
        """;

    private MinecraftModelFixtures() {
    }

    /**
     * Writes Minecraft's classes and a file of the user to a folder and analyzes them together.
     *
     * @param directory folder to write to
     * @param userFile name of the user's file inside the folder
     * @param userText text of the user's file
     * @return analysis of the folder with the JDK
     * @throws Exception if a file can't be written
     */
    public static JavaWorkspaceAnalysis analysis(Path directory, String userFile, String userText) throws Exception {
        Map<Path, String> sources = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : MINECRAFT.entrySet()) {
            sources.put(directory.resolve(entry.getKey().replace('.', '/') + ".java"), entry.getValue());
        }

        sources.put(directory.resolve(userFile), userText);
        var builder = JavaProjectSemanticIndex.builder();
        for (Map.Entry<Path, String> entry : sources.entrySet()) {
            Files.createDirectories(entry.getKey().getParent());
            Files.writeString(entry.getKey(), entry.getValue());
            builder.putFile(new JavaProjectSemanticExtractor().extract(entry.getKey(), entry.getValue()));
        }

        JavaProjectSemanticIndex index = builder.build();
        return new JavaWorkspaceAnalysis(index, new CompositeJavaSymbolIndex(List.of(index,
            JavaJdkSymbolIndex.fromCurrentRuntime())), sources, List.of(), Path.of(System.getProperty("java.home")));
    }

    /**
     * Compiles Minecraft's classes into a jar and analyzes a file of the user with it on the classpath, the way a mod
     * sees Minecraft.
     *
     * @param directory folder to write to
     * @param userFile name of the user's file inside the folder
     * @param userText text of the user's file
     * @return analysis of the user's file with the jar and the JDK
     * @throws Exception if the classes can't be compiled or written
     */
    public static JavaWorkspaceAnalysis libraryAnalysis(Path directory, String userFile, String userText)
        throws Exception {
        return libraryAnalysis(directory, userFile, userText, MINECRAFT);
    }

    public static JavaWorkspaceAnalysis libraryAnalysis(
        Path directory,
        String userFile,
        String userText,
        Map<String, String> minecraft
    ) throws Exception {
        Path sources = directory.resolve("minecraft-sources");
        Path classes = directory.resolve("minecraft-classes");
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> entry : minecraft.entrySet()) {
            Path file = sources.resolve(entry.getKey().replace('.', '/') + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, entry.getValue());
            files.add(file);
        }

        List<String> arguments = new ArrayList<>(List.of("-d", classes.toString(), "-proc:none"));
        files.stream().map(Path::toString).forEach(arguments::add);
        if (ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)) != 0)
            throw new IllegalStateException("Minecraft's classes don't compile");

        Path jar = directory.resolve("minecraft.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar)); var walk = Files.walk(classes)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                output.putNextEntry(new JarEntry(classes.relativize(file).toString().replace(File.separatorChar, '/')));
                output.write(Files.readAllBytes(file));
                output.closeEntry();
            }
        }

        Path user = directory.resolve(userFile);
        Files.createDirectories(user.getParent());
        Files.writeString(user, userText);
        JavaProjectSemanticIndex index = JavaProjectSemanticIndex.builder()
            .putFile(new JavaProjectSemanticExtractor().extract(user, userText)).build();
        return new JavaWorkspaceAnalysis(index, new CompositeJavaSymbolIndex(List.of(index,
            JavaLibrarySymbolIndex.build(List.of(jar)), JavaJdkSymbolIndex.fromCurrentRuntime())), Map.of(user,
                userText),
            List.of(jar), Path.of(System.getProperty("java.home")));
    }

    /**
     * Creates an interpreter that finds Minecraft's classes as library code, the way they are found in a mod.
     *
     * @param analysis analysis of the classes
     * @return interpreter
     */
    public static JavaInterpreter interpreter(JavaWorkspaceAnalysis analysis) {
        return new JavaInterpreter(name -> {
            String text = MINECRAFT.get(name);
            return text == null
                ? null
                : new SourceUnit(null, text, JavaSemanticAnalyzer.analyzeFacts(text, analysis),
                    false);
        });
    }
}
