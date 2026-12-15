package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.java.api.JavaTypes;
import dev.railroadide.railroad.ide.sst.semantic.api.Type;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The single abstract method a lambda implements. Library interfaces supply only a signature.
 * Their implementations and default methods never run.
 */
public record FunctionalMethod(String name, String result, List<String> parameters) {
    private static final String OBJECT = "java.lang.Object";

    private FunctionalMethod(String name, String result, String... parameters) {
        this(name, result, List.of(parameters));
    }

    public static FunctionalMethod resolve(
        Code call,
        Lambda lambda,
        SourceClasses classes,
        SelectionEvaluation budget
    ) {
        if (call.nodes().isEmpty())
            throw SelectionEvaluation.unknown(call, "Cannot determine the functional interface");

        Code receiver = call.nodes().getFirst();
        String target = lambda.targetType() == null ? receiver.type() : lambda.targetType();
        if (target == null)
            throw SelectionEvaluation.unknown(call, "Cannot determine the functional interface");

        Type inferred = receiver.unit().model().inferredType(receiver.node()).orElse(null);
        List<Type> arguments = inferred instanceof JavaTypes.DeclaredType declared
            ? declared.typeArguments()
            : List.of();
        if (target.startsWith("java.")) {
            FunctionalMethod method = library(target, arguments);
            if (method == null)
                throw SelectionEvaluation.unsupported(call, "Unsupported functional interface " + target);

            return method;
        }

        SourceClass type = classes.findSource(target);
        if (type == null || !type.isInterface())
            throw SelectionEvaluation.unknown(call, "Cannot resolve the functional interface " + target);

        FunctionalMethod found = null;
        for (SourceClass source : classes.ancestors(type)) {
            for (String parent : source.interfaces()) {
                budget.charge(call);
                FunctionalMethod inherited = library(parent, arguments);
                if (inherited != null) {
                    found = combine(call, found, inherited);
                }
            }

            Map<String, String> substitutions = new HashMap<>();
            Code variables = source.code().first("TYPE_PARAMETERS");
            if (variables != null) {
                for (int index = 0; index < variables.nodes().size(); index++) {
                    budget.charge(call);
                    substitutions.put(variables.nodes().get(index).name(), argument(arguments, index));
                }
            }

            for (SourceClass.Method method : source.methods()) {
                budget.charge(call);
                if (method.isStatic() || method.body() != null)
                    continue;

                Code list = method.code().first("PARAMETER_LIST");
                if (list == null)
                    throw SelectionEvaluation.unknown(method.code(), "The functional method is incomplete");

                budget.allocate(call, list.nodes().size());
                List<String> parameters = list.nodes().stream()
                    .filter(parameter -> parameter.kind().equals("PARAMETER"))
                    .map(parameter -> substitute(parameter, SourceClass.typeOf(parameter), substitutions)).toList();
                String result = substitute(method.code(), method.returnType(), substitutions);
                var candidate = new FunctionalMethod(method.name(), result, parameters);
                if (!candidate.isObjectMethod()) {
                    found = combine(call, found, candidate);
                }
            }
        }

        if (found == null)
            throw SelectionEvaluation.unknown(call, "Cannot identify the abstract method of " + target);

        return found;
    }

    private static FunctionalMethod combine(Code call, @Nullable FunctionalMethod previous, FunctionalMethod next) {
        if (previous != null && !previous.equals(next))
            throw SelectionEvaluation.unsupported(call, "This interface has multiple abstract methods");

        return next;
    }

    private static String substitute(Code declaration, @Nullable String type, Map<String, String> substitutions) {
        if (type != null)
            return type;

        Code reference = declaration.first("TYPE_REFERENCE");
        return reference == null ? OBJECT : substitutions.getOrDefault(reference.text(), OBJECT);
    }

    private static String argument(List<Type> arguments, int index) {
        return index < arguments.size() && arguments.get(index) instanceof JavaTypes.DeclaredType type
            ? type.displayName()
            : OBJECT;
    }

    private boolean isObjectMethod() {
        return switch (name) {
            case "equals" -> parameters.equals(List.of(OBJECT));
            case "hashCode", "toString" -> parameters.isEmpty();
            default -> false;
        };
    }

    private static @Nullable FunctionalMethod library(String type, List<Type> arguments) {
        if (type.equals("java.lang.Runnable"))
            return new FunctionalMethod("run", "void");

        if (!type.startsWith("java.util.function."))
            return null;

        String first = argument(arguments, 0);
        String second = argument(arguments, 1);
        return switch (type.substring("java.util.function.".length())) {
            case "Supplier" -> new FunctionalMethod("get", first);
            case "BooleanSupplier" -> new FunctionalMethod("getAsBoolean", "boolean");
            case "IntSupplier" -> new FunctionalMethod("getAsInt", "int");
            case "LongSupplier" -> new FunctionalMethod("getAsLong", "long");
            case "DoubleSupplier" -> new FunctionalMethod("getAsDouble", "double");
            case "Consumer" -> new FunctionalMethod("accept", "void", first);
            case "BiConsumer" -> new FunctionalMethod("accept", "void", first, second);
            case "IntConsumer" -> new FunctionalMethod("accept", "void", "int");
            case "LongConsumer" -> new FunctionalMethod("accept", "void", "long");
            case "DoubleConsumer" -> new FunctionalMethod("accept", "void", "double");
            case "ObjIntConsumer" -> new FunctionalMethod("accept", "void", first, "int");
            case "ObjLongConsumer" -> new FunctionalMethod("accept", "void", first, "long");
            case "ObjDoubleConsumer" -> new FunctionalMethod("accept", "void", first, "double");
            case "Predicate" -> new FunctionalMethod("test", "boolean", first);
            case "BiPredicate" -> new FunctionalMethod("test", "boolean", first, second);
            case "IntPredicate" -> new FunctionalMethod("test", "boolean", "int");
            case "LongPredicate" -> new FunctionalMethod("test", "boolean", "long");
            case "DoublePredicate" -> new FunctionalMethod("test", "boolean", "double");
            case "Function" -> new FunctionalMethod("apply", second, first);
            case "UnaryOperator" -> new FunctionalMethod("apply", first, first);
            case "BiFunction" -> new FunctionalMethod("apply", argument(arguments, 2), first, second);
            case "BinaryOperator" -> new FunctionalMethod("apply", first, first, first);
            case "IntFunction" -> new FunctionalMethod("apply", first, "int");
            case "LongFunction" -> new FunctionalMethod("apply", first, "long");
            case "DoubleFunction" -> new FunctionalMethod("apply", first, "double");
            case "IntUnaryOperator" -> new FunctionalMethod("applyAsInt", "int", "int");
            case "IntBinaryOperator" -> new FunctionalMethod("applyAsInt", "int", "int", "int");
            case "LongUnaryOperator" -> new FunctionalMethod("applyAsLong", "long", "long");
            case "LongBinaryOperator" -> new FunctionalMethod("applyAsLong", "long", "long", "long");
            case "DoubleUnaryOperator" -> new FunctionalMethod("applyAsDouble", "double", "double");
            case "DoubleBinaryOperator" -> new FunctionalMethod("applyAsDouble", "double", "double", "double");
            case "ToIntFunction" -> new FunctionalMethod("applyAsInt", "int", first);
            case "ToLongFunction" -> new FunctionalMethod("applyAsLong", "long", first);
            case "ToDoubleFunction" -> new FunctionalMethod("applyAsDouble", "double", first);
            case "ToIntBiFunction" -> new FunctionalMethod("applyAsInt", "int", first, second);
            case "ToLongBiFunction" -> new FunctionalMethod("applyAsLong", "long", first, second);
            case "ToDoubleBiFunction" -> new FunctionalMethod("applyAsDouble", "double", first, second);
            case "IntToLongFunction" -> new FunctionalMethod("applyAsLong", "long", "int");
            case "IntToDoubleFunction" -> new FunctionalMethod("applyAsDouble", "double", "int");
            case "LongToIntFunction" -> new FunctionalMethod("applyAsInt", "int", "long");
            case "LongToDoubleFunction" -> new FunctionalMethod("applyAsDouble", "double", "long");
            case "DoubleToIntFunction" -> new FunctionalMethod("applyAsInt", "int", "double");
            case "DoubleToLongFunction" -> new FunctionalMethod("applyAsLong", "long", "double");
            default -> null;
        };
    }
}
