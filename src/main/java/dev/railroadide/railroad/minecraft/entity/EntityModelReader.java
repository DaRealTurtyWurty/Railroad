package dev.railroadide.railroad.minecraft.entity;

import dev.railroadide.modelrenderer.mesh.Direction;
import dev.railroadide.modelrenderer.minecraft.entity.EntityCube;
import dev.railroadide.modelrenderer.minecraft.entity.EntityModel;
import dev.railroadide.modelrenderer.minecraft.entity.EntityPart;
import dev.railroadide.modelrenderer.minecraft.entity.PartPose;
import dev.railroadide.railroad.ide.sst.impl.java.eval.CodeLocation;
import dev.railroadide.railroad.ide.sst.impl.java.eval.EvaluationException;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Instance;
import dev.railroadide.railroad.ide.sst.impl.java.eval.JavaInterpreter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Field;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Method;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Signature;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Values;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Builds entity models by running the code that defines them, such as a model's {@code createBodyLayer} method, with
 * Minecraft's own builder classes from source.
 *
 * <p>
 * Minecraft's classes are used under Mojang's names and under Yarn's. Only the boxes are made differently: they are
 * recorded instead of being turned into polygons, together with the code that added them.
 */
public final class EntityModelReader {
    private static final Set<String> CUBES = Set.of("net.minecraft.client.model.geom.ModelPart.Cube",
        "net.minecraft.client.model.ModelPart.Cuboid", "net.minecraft.client.renderer.model.ModelRenderer.ModelBox",
        "net.minecraft.client.renderer.model.ModelBox", "net.minecraft.client.model.ModelBox");
    private static final Set<String> DEFINITIONS = Set.of("net.minecraft.client.model.geom.builders.CubeDefinition",
        "net.minecraft.client.model.ModelCuboidData");
    private static final Set<String> LAYERS = Set.of("LayerDefinition", "TexturedModelData");
    private static final Set<String> MESHES = Set.of("MeshDefinition", "ModelData");
    private static final Set<String> DEFORMATIONS = Set.of("CubeDeformation", "Dilation");
    private static final int DEFAULT_TEXTURE_SIZE = 64;

    private final JavaInterpreter interpreter;

    /**
     * Prepares an interpreter to read models.
     *
     * @param interpreter interpreter that finds Minecraft's classes
     */
    public EntityModelReader(JavaInterpreter interpreter) {
        this.interpreter = interpreter;
        CUBES.forEach(name -> interpreter.replaceConstructor(name, this::cube));
        DEFINITIONS.forEach(interpreter::trackOrigins);
    }

    /**
     * Finds the methods of a class that make a model. Parameters may only be numbers, flags and a deformation, which
     * are given neutral values: no deformation, zero, false, and one for a scale.
     *
     * @param type class to look in, with the classes nested in it
     * @return static methods that return a layer or mesh definition, those without parameters first
     */
    public static List<Method> factories(SourceClass type) {
        List<Method> factories = new ArrayList<>();
        for (Method method : type.methods()) {
            String name = simpleName(method.returnType());
            if (method.isStatic() && method.body() != null && (LAYERS.contains(name) || MESHES.contains(name))
                && method.parameters().stream().allMatch(parameter -> parameter.type() != null
                    && (Values.isPrimitive(parameter.type()) || DEFORMATIONS.contains(simpleName(parameter.type()))))) {
                factories.add(method);
            }
        }

        type.nested().forEach(nested -> factories.addAll(factories(nested)));
        factories.sort(Comparator.comparingInt(method -> method.parameters().size()));
        return factories;
    }

    private static String simpleName(@Nullable String type) {
        return type == null ? "" : type.substring(type.lastIndexOf('.') + 1);
    }

    private List<Object> neutralArguments(Method factory) {
        List<Object> arguments = new ArrayList<>();
        for (SourceClass.Parameter parameter : factory.parameters()) {
            String type = Objects.requireNonNull(parameter.type());
            if (DEFORMATIONS.contains(simpleName(type))) {
                SourceClass deformation = interpreter.classes().find(type);
                if (deformation == null)
                    throw new EvaluationException("The source of %s isn't available".formatted(type), null, null);

                arguments.add(interpreter.get(deformation, "NONE"));
            } else if (!type.equals("boolean") && parameter.name().toLowerCase(Locale.ROOT).contains("scale")) {
                arguments.add(Values.convert(1, type));
            } else {
                arguments.add(Values.defaultValue(type));
            }
        }

        return arguments;
    }

    /**
     * Runs a method that makes a model.
     *
     * @param factory static method that returns a layer or mesh definition
     * @return the model with the code behind each box
     * @throws EvaluationException if the code can't be run
     */
    public ReadModel read(Method factory) {
        Object result = interpreter.invoke(factory, null, neutralArguments(factory));
        if (!(result instanceof Instance definition))
            throw new EvaluationException("%s doesn't return a model".formatted(factory.name()), null, null);

        int width = DEFAULT_TEXTURE_SIZE;
        int height = DEFAULT_TEXTURE_SIZE;
        Instance root;
        if (LAYERS.contains(simpleName(definition))) {
            Instance size = (Instance) field(definition, "material", "dimensions");
            width = (int) field(size, "xTexSize", "width");
            height = (int) field(size, "yTexSize", "height");
            root = (Instance) call(definition, "bakeRoot", "createModel");
        } else {
            Instance mesh = (Instance) field(definition, "root", "data");
            root = (Instance) call(mesh, "bake", "createPart", width, height);
        }

        Map<EntityCube, CodeLocation> found = new IdentityHashMap<>();
        Map<EntityPart, Instance> parts = new IdentityHashMap<>();
        var model = new EntityModel(part(root, width, height, found, parts), width, height);
        return new ReadModel(model, root, found, parts);
    }

    private PartPose pose(Instance part) {
        float scale = number(part, 1, "xScale");
        boolean visible = (boolean) field(part, "visible", "showModel");
        return new PartPose(number(part, 0, "x", "originX", "pivotX", "rotationPointX"),
            number(part, 0, "y", "originY", "pivotY", "rotationPointY"),
            number(part, 0, "z", "originZ", "pivotZ", "rotationPointZ"),
            number(part, 0, "xRot", "pitch", "rotateAngleX"), number(part, 0, "yRot", "yaw", "rotateAngleY"),
            number(part, 0, "zRot", "roll", "rotateAngleZ"),
            visible ? scale : 0, visible ? number(part, 1, "yScale") : 0, visible ? number(part, 1, "zScale") : 0);
    }

    private EntityPart part(
        Instance part,
        int width,
        int height,
        Map<EntityCube, CodeLocation> found,
        Map<EntityPart, Instance> parts
    ) {
        List<EntityCube> cubes = new ArrayList<>();
        for (Object value : (Collection<?>) field(part, "cubes", "cuboids", "cubeList")) {
            if (!(value instanceof Cube cube))
                throw new EvaluationException("A box of this model can't be read", null, null);

            EntityCube made = cube.toEntityCube(width, height);
            cubes.add(made);
            if (cube.location != null) {
                found.put(made, cube.location);
            }
        }

        Map<String, EntityPart> children = new LinkedHashMap<>();
        Object kids = field(part, "children", "childModels");
        if (kids instanceof Map<?, ?> map) {
            map.forEach((name, child) -> children.put(String.valueOf(name),
                part((Instance) child, width, height, found, parts)));
        } else if (kids instanceof Collection<?> list) {
            int index = 0;
            for (Object child : list) {
                children.put("child" + index++, part((Instance) child, width, height, found, parts));
            }
        }

        var result = new EntityPart(pose(part), cubes, children);
        parts.put(result, part);
        return result;
    }

    /**
     * Restores mutable part fields between samples, including visibility flags that resetPose can leave behind.
     */
    public Runnable capturePose(ReadModel model) {
        List<Runnable> restore = new ArrayList<>();
        for (Instance part : model.parts().values()) {
            for (SourceClass owner : interpreter.classes().ancestors(part.type())) {
                for (Field field : owner.fields().values()) {
                    if (field.isStatic() || field.isFinal() || !Values.isPrimitive(field.type()))
                        continue;

                    Object initial = part.get(field);
                    restore.add(() -> part.set(field, initial));
                }
            }
        }

        return () -> restore.forEach(Runnable::run);
    }

    /**
     * Reuses the original cubes so picking still points to the source after a pose change.
     */
    public EntityPart posedPart(ReadModel model, EntityPart original) {
        Instance part = model.parts().get(original);
        boolean hidden = Boolean.TRUE.equals(optional(part, "skipDraw", "hidden", "isHidden"));
        Map<String, EntityPart> children = new LinkedHashMap<>();
        original.children().forEach((name, child) -> children.put(name, posedPart(model, child)));
        return new EntityPart(pose(part), hidden ? List.of() : original.cubes(), children);
    }

    private Object cube(List<Object> arguments, @Nullable CodeLocation location) {
        if (arguments.size() >= 14) {
            Set<Direction> sides = EnumSet.allOf(Direction.class);
            if (arguments.size() > 14 && arguments.get(14) instanceof Collection<?> visible) {
                sides = EnumSet.noneOf(Direction.class);
                for (Object side : visible) {
                    sides.add(Direction.valueOf(side.toString().toUpperCase(Locale.ROOT)));
                }
            }

            return new Cube(vector(arguments, 2), vector(arguments, 5), vector(arguments, 8),
                (int) number(arguments.get(0)), (int) number(arguments.get(1)), (boolean) arguments.get(11),
                number(arguments.get(12)), number(arguments.get(13)), sides, location);
        }

        // Before 1.14 a box took its part, whose texture size applies, and a single growth.

        Instance owner = (Instance) arguments.getFirst();
        float grow = number(arguments.get(9));
        boolean mirror = arguments.size() > 10
            ? (boolean) arguments.get(10)
            : (boolean) field(owner, "mirror");
        return new Cube(vector(arguments, 3), vector(arguments, 6), new Vector3f(grow),
            (int) number(arguments.get(1)), (int) number(arguments.get(2)), mirror,
            number(field(owner, "textureWidth")), number(field(owner, "textureHeight")),
            EnumSet.allOf(Direction.class), location);
    }

    private static Vector3f vector(List<Object> arguments, int start) {
        return new Vector3f(number(arguments.get(start)), number(arguments.get(start + 1)),
            number(arguments.get(start + 2)));
    }

    private static float number(@Nullable Object value) {
        return value instanceof Number number ? number.floatValue() : 0;
    }

    private float number(Instance part, float fallback, String... names) {
        Object value = optional(part, names);
        return value == null ? fallback : number(value);
    }

    private @Nullable Object call(Instance target, String first, String second, Object... arguments) {
        String name = interpreter.classes().findMethod(target.type(), first, arguments.length) == null
            ? second
            : first;
        return interpreter.callValue(target, new Signature(null, name, null), List.of(arguments));
    }

    private Object field(Instance target, String... names) {
        Object value = optional(target, names);
        if (value == null)
            throw new EvaluationException("%s has none of the fields %s".formatted(target.type(), List.of(names)),
                null, null);

        return value;
    }

    private @Nullable Object optional(Instance target, String... names) {
        for (String name : names) {
            if (interpreter.classes().findField(target.type(), name) != null)
                return interpreter.get(target, name);
        }

        return null;
    }

    private static String simpleName(Instance instance) {
        return simpleName(instance.type().name());
    }

    /**
     * A box as Minecraft's model part holds it.
     *
     * @param from corner with the smallest coordinates, before growing
     * @param size size along each axis
     * @param grow growth on each side
     * @param textureX horizontal texture offset
     * @param textureY vertical texture offset
     * @param mirror whether the texture is mirrored
     * @param textureWidth width of the texture the box is laid out on, with its scale applied
     * @param textureHeight height of the texture the box is laid out on, with its scale applied
     * @param sides sides that are drawn
     * @param location code that added the box, or null when it isn't the user's
     */
    public record Cube(
        Vector3f from,
        Vector3f size,
        Vector3f grow,
        int textureX,
        int textureY,
        boolean mirror,
        float textureWidth,
        float textureHeight,
        Set<Direction> sides,
        @Nullable CodeLocation location
    ) {
        private EntityCube toEntityCube(int modelWidth, int modelHeight) {
            float scaleX = modelWidth == 0 ? 1 : textureWidth / modelWidth;
            float scaleY = modelHeight == 0 ? 1 : textureHeight / modelHeight;
            return new EntityCube(from, size, grow, textureX, textureY, mirror, scaleX, scaleY, sides);
        }
    }

    /**
     * A model and where its parts come from.
     *
     * @param model model in its starting pose
     * @param root Minecraft's model part, which animation code can pose
     * @param locations code that added each box, for the user's own code
     * @param parts interpreted part for each node of the immutable base model, by identity
     */
    public record ReadModel(
        EntityModel model,
        Instance root,
        Map<EntityCube, CodeLocation> locations,
        Map<EntityPart, Instance> parts
    ) {
    }
}
