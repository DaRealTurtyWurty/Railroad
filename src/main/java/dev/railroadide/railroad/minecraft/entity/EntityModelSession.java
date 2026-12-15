package dev.railroadide.railroad.minecraft.entity;

import dev.railroadide.modelrenderer.minecraft.entity.EntityPart;
import dev.railroadide.railroad.ide.classparser.stub.ClassStub;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceSnapshot;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.impl.java.eval.EvaluationException;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Instance;
import dev.railroadide.railroad.ide.sst.impl.java.eval.JavaInterpreter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Placeholder;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Field;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Method;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Parameter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClasses;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceUnit;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Values;
import dev.railroadide.railroad.minecraft.entity.EntityModelReader.ReadModel;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads the entity models of one Java file and runs their animation code. Minecraft's classes stay loaded between
 * runs until the workspace configuration or classpath changes.
 *
 * <p>
 * A session must not be used by two threads at once.
 */
public final class EntityModelSession {
    private static final List<String> ANIMATIONS = List.of("setupAnim", "setAngles", "setRotationAngles");
    private static final List<String> MODEL_PARTS = List.of("ModelPart", "ModelRenderer");

    private final Map<String, SourceUnit> libraries = new HashMap<>();
    private final Sources sources = new Sources();
    private @Nullable JavaWorkspaceAnalysis analysis;
    private @Nullable WorkspaceSnapshot workspace;
    private @Nullable JavaInterpreter interpreter;
    private @Nullable EntityModelReader reader;

    /**
     * Reads every model that a file defines.
     *
     * @param file path of the file
     * @param text current text of the file
     * @param analysis project analysis that the code is analyzed with
     * @param workspace open documents, whose text is newer than the files
     * @param activityCheck throws when the result is no longer wanted
     * @return one result for each method that makes a model, those without parameters first
     */
    public List<Model> read(
        Path file,
        String text,
        JavaWorkspaceAnalysis analysis,
        WorkspaceSnapshot workspace,
        Runnable activityCheck
    ) {
        if (this.analysis == null || !this.analysis.classpath().equals(analysis.classpath())
            || this.workspace == null || !this.workspace.configuration().equals(workspace.configuration())) {
            libraries.clear();
            interpreter = null;
        }

        this.analysis = analysis;
        this.workspace = workspace;
        if (interpreter == null) {
            interpreter = new JavaInterpreter(sources);
            reader = new EntityModelReader(interpreter);
        }

        sources.current = new EntityModelSources(analysis, workspace, activityCheck, libraries);
        interpreter.classes().forgetProject();
        try {
            var unit = new SourceUnit(file, text, JavaSemanticAnalyzer.analyzeFacts(text, analysis, activityCheck),
                true);
            List<Model> models = new ArrayList<>();
            for (SourceClass type : interpreter.classes().load(unit)) {
                for (Method factory : EntityModelReader.factories(type)) {
                    interpreter.begin(activityCheck);
                    String name = name(factory);
                    try {
                        ReadModel model = reader.read(factory);
                        models.add(new Model(name, model, null, animation(factory.owner(), model)));
                    } catch (EvaluationException problem) {
                        models.add(new Model(name, null, problem, null));
                    }
                }
            }

            return models;
        } finally {
            sources.current.close();
            sources.current = null;
        }
    }

    private static String name(Method factory) {
        String owner = factory.owner().name();
        String name = owner.substring(owner.lastIndexOf('.') + 1) + "." + factory.name();
        if (factory.parameters().isEmpty())
            return name;

        return name + factory.parameters().stream().map(Parameter::type).collect(Collectors.joining(", ", "(", ")"));
    }

    private @Nullable Animation animation(SourceClass owner, ReadModel model) {
        Method setup = null;
        for (String name : ANIMATIONS) {
            for (int count = 1; count <= 7 && setup == null; count++) {
                setup = interpreter.classes().findMethod(owner, name, count);
            }
        }

        boolean takesRoot = owner.constructors().stream().anyMatch(constructor -> constructor.parameters().size() == 1
            && constructor.parameters().getFirst().type() != null
            && MODEL_PARTS.stream().anyMatch(constructor.parameters().getFirst().type()::endsWith));
        if (setup == null || !takesRoot)
            return null;

        Parameter first = setup.parameters().getFirst();
        String type = first.type();
        boolean single = setup.parameters().size() == 1;
        if (single && (type == null || "java.lang.Void".equals(type)))
            return null;

        try {
            Instance object = (Instance) interpreter.create(owner, List.of(model.root()));
            SourceClass state = single && Values.unboxed(type) == null ? interpreter.classes().find(type) : null;
            List<RenderStateInput> inputs = state == null
                ? scalarInputs(setup)
                : stateInputs(state);
            MotionControls motionControls = MotionControls.detect(interpreter.classes(), setup, state);
            return new Animation(object, setup, state, model, reader.capturePose(model), inputs, motionControls);
        } catch (EvaluationException | ClassCastException _) {
            // A layer factory may build parts for another model whose constructor needs different children.
            return null;
        }
    }

    private static List<RenderStateInput> scalarInputs(Method setup) {
        Parameter parameter = setup.parameters().getFirst();
        if (setup.parameters().size() != 1 || Values.unboxed(parameter.type()) == null)
            return List.of();

        return List.of(new RenderStateInput(parameter.name(), parameter.type(), List.of()));
    }

    private List<RenderStateInput> stateInputs(SourceClass state) {
        Map<String, RenderStateInput> inputs = new LinkedHashMap<>();
        for (SourceClass owner : interpreter.classes().ancestors(state)) {
            for (Field field : owner.fields().values()) {
                String type = field.type();
                if (field.isStatic() || type == null || inputs.containsKey(field.name()))
                    continue;

                List<String> choices = List.of();
                if (Values.unboxed(type) == null && !Values.isString(type)) {
                    if (!owner.code().unit().project()) {
                        ClassStub stub = analysis.lookupClassStub(type);
                        if (stub == null || (stub.modifiers() & Opcodes.ACC_ENUM) == 0)
                            continue;
                    }

                    SourceClass enumeration = interpreter.classes().find(type);
                    if (enumeration == null || !enumeration.isEnum() || enumeration.constants().isEmpty())
                        continue;

                    choices = enumeration.constants().stream().map(Field::name).toList();
                }

                inputs.put(field.name(), new RenderStateInput(field.name(), type, choices));
            }
        }

        return List.copyOf(inputs.values());
    }

    public EntityPart animate(Animation animation, Motion motion, Runnable activityCheck) {
        return animate(animation, motion, RenderState.DEFAULT, activityCheck);
    }

    /**
     * Evaluates one pose with the current request's cancellation check, including any new source lookups.
     */
    public EntityPart animate(Animation animation, Motion motion, RenderState controls, Runnable activityCheck) {
        interpreter.begin(activityCheck);
        sources.current = new EntityModelSources(analysis, workspace, activityCheck, libraries);
        try {
            animation.restore.run();
            List<Object> arguments = arguments(animation, motion, controls);
            interpreter.invoke(animation.setup, animation.object, arguments);
            activityCheck.run();
            return reader.posedPart(animation.model, animation.model.model().root());
        } finally {
            sources.current.close();
            sources.current = null;
        }
    }

    private List<Object> arguments(Animation animation, Motion motion, RenderState controls) {
        if (animation.state != null) {
            Instance state = interpreter.createDeferred(animation.state);
            animation.motionControls.apply(interpreter, state, motion);
            for (RenderStateInput input : animation.inputs) {
                Object value = controls.value(input, motion.age());
                if (value == null)
                    continue;

                if (!input.choices().isEmpty()) {
                    value = interpreter.get(interpreter.classes().find(input.type()), (String) value);
                }

                interpreter.set(state, input.name(), value);
            }

            return List.of(state);
        }

        if (!animation.inputs.isEmpty()) {
            RenderStateInput input = animation.inputs.getFirst();
            Object value = controls.value(input, motion.age());
            if (value == null) {
                String type = Values.unboxed(input.type());
                value = input.supportsRotation()
                    ? Values.convert((1 - Math.cos(motion.age() / 10)) / 2, type)
                    : Values.defaultValue(type);
            }

            return List.of(value);
        }

        // Older models take the entity followed by walk, age and head angles.

        List<Float> values = List.of(motion.walkPosition(), motion.walkSpeed(), motion.age(), motion.headYaw(),
            motion.headPitch(), 0.0625F);
        List<Object> arguments = new ArrayList<>();
        int next = 0;
        for (Parameter parameter : animation.setup.parameters()) {
            arguments.add("float".equals(parameter.type()) && next < values.size()
                ? values.get(next++)
                : new Placeholder(parameter.type()));
        }

        return arguments;
    }

    /**
     * Values for one frame. Unspecified fields retain the model's defaults or the standard motion inputs.
     */
    public record RenderState(Map<String, String> values, Set<String> rotating) {
        public static final RenderState DEFAULT = new RenderState(Map.of(), Set.of());

        public RenderState {
            values = Map.copyOf(values);
            rotating = Set.copyOf(rotating);
        }

        private @Nullable Object value(RenderStateInput input, float ticks) {
            if (input.supportsRotation() && rotating.contains(input.name()))
                return Values.convert(ticks * Math.TAU / 80, Values.unboxed(input.type()));

            String value = values.get(input.name());
            return value == null ? null : input.parse(value);
        }
    }

    /**
     * What an entity is doing while its model is animated.
     *
     * @param age time the entity has existed, in ticks
     * @param walkPosition distance walked, which moves the legs
     * @param walkSpeed how fast the entity walks, from 0 to 1
     * @param headYaw head angle to the side, in degrees
     * @param headPitch head angle up and down, in degrees
     */
    public record Motion(float age, float walkPosition, float walkSpeed, float headYaw, float headPitch) {
    }

    /**
     * A model that a file defines.
     *
     * @param name name of the class and method that make it, including parameter types for overloaded factories
     * @param model the model, or null when the code failed
     * @param problem why the code failed, or null
     * @param animation the model's animation code, or null when it has none that can run
     */
    public record Model(
        String name,
        @Nullable ReadModel model,
        @Nullable EvaluationException problem,
        @Nullable Animation animation
    ) {
    }

    /**
     * The code that poses a model.
     */
    public static final class Animation {
        private final Instance object;
        private final Method setup;
        private final @Nullable SourceClass state;
        private final ReadModel model;
        private final Runnable restore;
        private final List<RenderStateInput> inputs;
        private final MotionControls motionControls;

        private Animation(
            Instance object,
            Method setup,
            @Nullable SourceClass state,
            ReadModel model,
            Runnable restore,
            List<RenderStateInput> inputs,
            MotionControls motionControls
        ) {
            this.object = object;
            this.setup = setup;
            this.state = state;
            this.model = model;
            this.restore = restore;
            this.inputs = inputs;
            this.motionControls = motionControls;
        }

        public MotionControls motionControls() {
            return motionControls;
        }

        public List<RenderStateInput> inputs() {
            return inputs;
        }
    }

    /**
     * Passes class lookups to the sources of the current run, as animation runs after reading.
     */
    private static final class Sources implements SourceClasses.Sources {
        private @Nullable EntityModelSources current;

        @Override
        public @Nullable SourceUnit find(String name) {
            return current == null ? null : current.find(name);
        }
    }
}
