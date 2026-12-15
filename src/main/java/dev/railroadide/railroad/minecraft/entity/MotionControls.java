package dev.railroadide.railroad.minecraft.entity;

import dev.railroadide.railroad.ide.sst.impl.java.eval.Code;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Instance;
import dev.railroadide.railroad.ide.sst.impl.java.eval.JavaInterpreter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Field;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Method;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClasses;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Values;
import dev.railroadide.railroad.minecraft.entity.EntityModelSession.Motion;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Standard motion sliders supported by a model's animation code.
 */
public record MotionControls(boolean walking, boolean headYaw, boolean headPitch) {
    public static final MotionControls NONE = new MotionControls(false, false, false);
    private static final List<String> AGE = List.of("ageInTicks", "age", "ticks");
    private static final List<String> WALK_POSITION = List.of("walkAnimationPos", "limbSwingAnimationProgress",
        "limbFrequency");
    private static final List<String> WALK_SPEED = List.of("walkAnimationSpeed", "limbSwingAmplitude",
        "limbAmplitudeMultiplier");
    private static final List<String> HEAD_YAW = List.of("yRot", "relativeHeadYaw", "netHeadYaw");
    private static final List<String> HEAD_PITCH = List.of("xRot", "pitch");

    /**
     * Checks all branches without running an extra animation frame or changing the model.
     */
    public static MotionControls detect(SourceClasses classes, Method setup, @Nullable SourceClass state) {
        if (setup.parameters().size() > 1)
            return legacy(setup);

        if (state == null)
            return NONE;

        // Machines can have a pitch or a rotation of their own, with no head to control.
        boolean walking = motionField(classes, state, WALK_POSITION) != null
            || motionField(classes, state, WALK_SPEED) != null;
        if (!walking && classes.findField(state, "relativeHeadYaw") == null
            && classes.findField(state, "netHeadYaw") == null
            && classes.ancestors(state).stream().noneMatch(type -> type.name().endsWith(".EntityRenderState")))
            return NONE;

        Set<String> fields = new HashSet<>();
        var argument = new StateArgument(setup, setup.parameters().getFirst().name());
        argument.collect(classes, new HashSet<>(), fields);
        return new MotionControls(
            used(classes, state, fields, WALK_POSITION) || used(classes, state, fields, WALK_SPEED),
            used(classes, state, fields, HEAD_YAW), used(classes, state, fields, HEAD_PITCH));
    }

    private static boolean used(SourceClasses classes, SourceClass state, Set<String> fields, List<String> names) {
        Field field = motionField(classes, state, names);
        return field != null && fields.contains(field.name());
    }

    private static @Nullable Field motionField(SourceClasses classes, SourceClass type, List<String> names) {
        for (String name : names) {
            Field field = classes.findField(type, name);
            if (field != null && !field.isStatic() && Values.unboxed(field.type()) != null
                && !"boolean".equals(Values.unboxed(field.type())))
                return field;
        }

        return null;
    }

    public void apply(JavaInterpreter interpreter, Instance state, Motion motion) {
        set(interpreter, state, motion.age(), AGE);
        if (walking) {
            set(interpreter, state, motion.walkPosition(), WALK_POSITION);
            set(interpreter, state, motion.walkSpeed(), WALK_SPEED);
        }

        if (headYaw) {
            set(interpreter, state, motion.headYaw(), HEAD_YAW);
        }

        if (headPitch) {
            set(interpreter, state, motion.headPitch(), HEAD_PITCH);
        }
    }

    private static void set(JavaInterpreter interpreter, Instance state, float value, List<String> names) {
        Field field = motionField(interpreter.classes(), state.type(), names);
        if (field != null) {
            interpreter.set(state, field.name(), Values.convert(value, Values.unboxed(field.type())));
        }
    }

    private static MotionControls legacy(Method setup) {
        List<String> floats = setup.parameters().stream().filter(parameter -> "float".equals(parameter.type()))
            .map(SourceClass.Parameter::name).toList();
        Set<String> names = new HashSet<>();
        if (setup.body() != null) {
            collectNames(setup.body(), names);
        }

        return new MotionControls(floats.stream().limit(2).anyMatch(names::contains),
            floats.size() > 3 && names.contains(floats.get(3)), floats.size() > 4 && names.contains(floats.get(4)));
    }

    private static void collectNames(Code code, Set<String> names) {
        if (code.kind().equals("NAME_EXPRESSION")) {
            names.add(code.name());
        }

        if (code.kind().equals("FIELD_ACCESS_EXPRESSION") && !code.nodes().isEmpty()) {
            collectNames(code.nodes().getFirst(), names);
            return;
        }

        for (Code child : code.nodes()) {
            if (!writeOnly(code, child)) {
                collectNames(child, names);
            }
        }
    }

    private static boolean writeOnly(Code parent, Code child) {
        return parent.kind().equals("ASSIGNMENT_EXPRESSION") && parent.nodes().getFirst() == child
            && parent.parts().stream().anyMatch(part -> part.isToken() && part.text().equals("="));
    }

    /**
     * Follow the state through calls on this model, including super.setupAnim and helpers with renamed parameters.
     */
    private record StateArgument(Method method, String parameter) {
        private void collect(SourceClasses classes, Set<StateArgument> visited, Set<String> fields) {
            if (method.body() != null && visited.add(this)) {
                visit(method.body(), classes, visited, fields);
            }
        }

        private boolean isState(Code code) {
            return code.kind().equals("NAME_EXPRESSION") && code.name().equals(parameter);
        }

        private void visit(Code code, SourceClasses classes, Set<StateArgument> visited, Set<String> fields) {
            List<Code> nodes = code.nodes();
            if (code.kind().equals("FIELD_ACCESS_EXPRESSION") && nodes.size() >= 2 && isState(nodes.getFirst())) {
                fields.add(nodes.getLast().name());
            }

            if (code.kind().equals("METHOD_INVOCATION_EXPRESSION")) {
                Code arguments = code.first("ARGUMENT_LIST");
                int index = arguments == null ? -1 : nodes.indexOf(arguments) - 1;
                if (index >= 0) {
                    String name = nodes.get(index).name();
                    Code receiver = index == 0 ? null : nodes.getFirst();
                    if (receiver != null && isState(receiver) && arguments.nodes().isEmpty()) {
                        fields.add(name);
                    } else {
                        follow(classes, visited, fields, receiver, name, arguments.nodes());
                    }
                }
            }

            for (Code child : nodes) {
                if (!writeOnly(code, child)) {
                    visit(child, classes, visited, fields);
                }
            }
        }

        private void follow(
            SourceClasses classes,
            Set<StateArgument> visited,
            Set<String> fields,
            @Nullable Code receiver,
            String name,
            List<Code> arguments
        ) {
            if (arguments.stream().noneMatch(this::isState))
                return;

            SourceClass owner = method.owner();
            if (receiver != null && receiver.kind().equals("SUPER_EXPRESSION")) {
                owner = classes.superclass(owner);
            } else if (receiver != null && !receiver.kind().equals("THIS_EXPRESSION"))
                return;

            if (owner == null)
                return;

            for (SourceClass type : classes.ancestors(owner)) {
                for (Method target : type.methods()) {
                    if (!target.name().equals(name) || target.parameters().size() != arguments.size())
                        continue;

                    for (int i = 0; i < arguments.size(); i++) {
                        if (isState(arguments.get(i))) {
                            var next = new StateArgument(target, target.parameters().get(i).name());
                            next.collect(classes, visited, fields);
                        }
                    }

                    return;
                }
            }
        }
    }
}
