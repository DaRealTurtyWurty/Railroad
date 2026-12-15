package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSyntaxKinds;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Field;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Method;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Signature;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import dev.railroadide.railroad.ide.sst.request.internal.ActivityCheckpoint;
import dev.railroadide.railroad.ide.sst.semantic.api.Symbol;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxKind;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxNode;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * State and resource budgets for one editor evaluation. Project objects stay in this request.
 * Library operations are explicit and never use reflective dispatch.
 */
public final class SelectionEvaluation {
    private static final int MAX_STEPS = 100_000;
    private static final int MAX_DEPTH = 32;
    private static final int MAX_CHARACTERS = 64 * 1024 / Character.BYTES;
    private final ActivityCheckpoint activity;
    private final SourceClasses classes;
    private final Set<SourceClass> failed = new HashSet<>();
    private final Map<Object, String> arrayTypes = new IdentityHashMap<>();
    private final Set<Field> initializing = new HashSet<>();
    private final Set<SourceClass> initialized = new HashSet<>();
    private final Set<Method> validated = new HashSet<>();
    private int remainingSteps = MAX_STEPS;
    private int remainingAllocations = 100_000;
    private int remainingCharacters = MAX_CHARACTERS;
    private @Nullable Code current;

    public SelectionEvaluation(Runnable check, SourceClasses classes) {
        activity = new ActivityCheckpoint(check);
        this.classes = classes;
    }

    public void check() {
        activity.run();
    }

    public void allocate(Code code, int units) {
        charge(code);
        if (units < 0 || units > remainingAllocations)
            throw limit(code, "Evaluation exceeded the allocation budget");

        remainingAllocations -= units;
    }

    /**
     * Keeps the Java component type even when project references are stored in an Object array.
     */
    public void recordArray(Object array, String component) {
        arrayTypes.put(array, component + "[]");
    }

    public @Nullable String arrayType(Object array) {
        return arrayTypes.get(array);
    }

    public void charge(Code code) {
        ActivityCheckpoint.poll(activity);
        current = code;
        if (--remainingSteps < 0)
            throw limit(code, "Evaluation exceeded 100,000 steps");
    }

    public void step(Code code) {
        charge(code);
        switch (code.kind()) {
            case "LITERAL_EXPRESSION" -> {
                if (code.memo() == null) {
                    int width = code.parts().getFirst().node().width();
                    if (width > MAX_CHARACTERS || Values.isString(code.type()) && width > remainingCharacters)
                        throw limit(code, "The literal exceeds the evaluation text budget");

                    if (Values.isString(code.type())) {
                        remainingCharacters -= width;
                    }
                }
            }

            case "RETURN_STATEMENT", "FOR_STATEMENT", "CAST_EXPRESSION", "THIS_EXPRESSION",
                "CLASS_INSTANCE_CREATION_EXPRESSION", "ARRAY_INITIALIZER_EXPRESSION", "ARRAY_CREATION_EXPRESSION",
                "ARRAY_ACCESS_EXPRESSION", "LAMBDA_EXPRESSION", "METHOD_REFERENCE_EXPRESSION",
                "LABELED_STATEMENT", "SWITCH_STATEMENT", "SWITCH_EXPRESSION", "YIELD_STATEMENT",
                "THROW_STATEMENT", "TRY_STATEMENT", "INSTANCEOF_EXPRESSION",
                "NAME_EXPRESSION", "FIELD_ACCESS_EXPRESSION", "PARENTHESIZED_EXPRESSION",
                "METHOD_INVOCATION_EXPRESSION", "ASSIGNMENT_EXPRESSION", "BINARY_EXPRESSION",
                "UNARY_EXPRESSION", "POSTFIX_EXPRESSION", "CONDITIONAL_EXPRESSION", "BLOCK",
                "EXPRESSION_STATEMENT", "LOCAL_VARIABLE_DECLARATION_STATEMENT",
                "BREAK_STATEMENT", "CONTINUE_STATEMENT", "IF_STATEMENT", "WHILE_STATEMENT",
                "DO_WHILE_STATEMENT", "EMPTY_STATEMENT", "VARIABLE_DECLARATOR" -> {
            }

            default -> throw unsupported(code, "Cannot evaluate " + code.kind().toLowerCase(Locale.ROOT)
                .replace('_', ' '));
        }
    }

    public void beforeCombine(String operator, @Nullable Object left, @Nullable Object right) {
        if (!operator.equals("+") || !(left instanceof String || right instanceof String))
            return;

        int length = String.valueOf(left).length() + String.valueOf(right).length();
        if (length > remainingCharacters)
            throw limit(current, "Evaluation exceeded 64 KiB of generated text");

        remainingCharacters -= length;
    }

    private void checkDepth(Code code, int depth) {
        if (depth + initializing.size() >= MAX_DEPTH)
            throw limit(code, "Evaluation exceeded 32 nested calls or initializers");
    }

    public void enterField(Code code, Field field, int depth) {
        checkDepth(code, depth);
        if (!initializing.add(field))
            throw unknown(code, "Circular initializer for " + field.name());

        validateSyntax(field.declaration());
    }

    public boolean needsInitialization(SourceClass owner) {
        if (failed.contains(owner))
            throw new EvaluationException("Initialization failed for " + owner.name(), owner.code().location(),
                new NoClassDefFoundError(owner.name()));

        return initialized.add(owner);
    }

    public void initializationFailed(SourceClass owner) {
        failed.add(owner);
    }

    public void beforeCall(Code code, int depth) {
        charge(code);
        checkDepth(code, depth);
    }

    public void leaveField(Field field) {
        initializing.remove(field);
    }

    public EvaluationResult.Value result(Code expression, @Nullable Object value) {
        if (value != null && value.getClass() == Object.class)
            return new EvaluationResult.Value("java.lang.Object", new EvaluationResult.Preview("{}"));

        if (value instanceof Instance || value instanceof Lambda || ExceptionValues.isException(value)
            || arrayTypes.containsKey(value)) {
            String type = switch (value) {
                case Instance instance -> instance.constant() == null
                    ? instance.type().name()
                    : instance.constant().owner().name();
                case Lambda lambda -> Objects.requireNonNullElse(lambda.targetType(), "lambda");
                case ExceptionValues exception -> exception.type();
                case Throwable exception -> exception.getClass().getName();
                default -> arrayType(value);
            };

            return new EvaluationResult.Value(type, new ValuePreview(this, classes, expression).render(value));
        }

        String type = switch (value) {
            case null -> expression.type() == null ? "null" : expression.type();
            case Integer _ -> "int";
            case Double _ -> "double";
            case Long _ -> "long";
            case Float _ -> "float";
            case Boolean _ -> "boolean";
            case Character _ -> "char";
            case Byte _ -> "byte";
            case Short _ -> "short";
            case String _ -> "java.lang.String";
            default -> throw unsupported(expression, "The result is not a scalar");
        };

        return new EvaluationResult.Value(type, value);
    }

    public static Symbol binding(Code code) {
        Symbol symbol = code.symbol();
        if (symbol == null)
            throw unknown(code, "Cannot resolve this expression");

        return symbol;
    }

    public static boolean matches(Symbol symbol, Code declaration) {
        return symbol.id().isPresent() && symbol.id().equals(declaration.unit().model()
            .declaredSymbol(declaration.node()).flatMap(Symbol::id));
    }

    public void validateSyntax(Code declaration) {
        Deque<SyntaxNode> pending = new ArrayDeque<>();
        pending.push(declaration.node());
        while (!pending.isEmpty()) {
            SyntaxNode node = pending.pop();
            ActivityCheckpoint.poll(activity);
            SyntaxKind kind = node.kind();
            if (kind.equals(JavaSyntaxKinds.ERROR) || kind.equals(JavaSyntaxKinds.LEXICAL_ERROR)
                || kind.equals(SyntaxKind.MISSING_TOKEN) || JavaSemanticAnalyzer.isMissingTokenKind(kind.id()))
                throw unknown(new Code(declaration.unit(), node), "The declaration is incomplete");

            pending.addAll(node.children());
        }
    }

    public void validate(Method method) {
        if (validated.add(method)) {
            validateSyntax(method.code());
        }
    }

    public @Nullable Method method(
        Code code,
        SourceClass owner,
        @Nullable Signature signature,
        List<Object> arguments,
        boolean constructor
    ) {
        List<Method> candidates = new ArrayList<>();
        int phase = Integer.MAX_VALUE;
        for (SourceClass type : constructor ? List.of(owner) : classes.ancestors(owner)) {
            for (Method candidate : constructor ? type.constructors() : type.methods()) {
                charge(code);
                if (!constructor && !candidate.name().equals(signature.name()))
                    continue;

                int applicability = phase(code, signature, candidate, arguments);
                if (applicability < 0 || applicability > phase)
                    continue;

                if (applicability < phase) {
                    candidates.clear();
                    phase = applicability;
                }

                if (candidates.stream().noneMatch(previous -> sameParameters(code, previous, candidate))) {
                    candidates.add(candidate);
                }
            }
        }

        if (candidates.isEmpty())
            return null;

        // A recovered symbol can be the first member of an ambiguous overload set.
        for (Method candidate : candidates) {
            if (candidates.stream().allMatch(other -> candidate == other
                || moreSpecific(candidate, other, arguments.size(), expands(code, candidate, arguments)))) {
                validate(candidate);
                return candidate;
            }
        }

        throw unknown(code, "Ambiguous overload in " + owner.name());
    }

    private boolean sameParameters(Code code, Method first, Method second) {
        charge(code);
        if (first.owner() == second.owner() || first.parameters().size() != second.parameters().size())
            return false;

        for (int index = 0; index < first.parameters().size(); index++) {
            if (!Objects.equals(first.parameters().get(index).type(), second.parameters().get(index).type()))
                return false;
        }

        return true;
    }

    private boolean expands(Code code, Method method, List<Object> arguments) {
        return method.isVarargs() && expandVarargs(code, arguments, method.parameters().size() - 1,
            method.parameters().getLast().type());
    }

    /**
     * Fixed-arity calls pass the array itself. A value declared as Object can hold the same array
     * and still be one element of a variable-arity invocation.
     */
    public boolean expandVarargs(Code call, List<Object> arguments, int last, String arrayType) {
        if (arguments.size() != last + 1)
            return true;

        Code list = call.first("ARGUMENT_LIST");
        if (list != null && list.nodes().size() == arguments.size()) {
            String source = list.nodes().getLast().type();
            if (source != null && !source.equals("null"))
                return !classes.subtype(source, arrayType);
        }

        Object value = arguments.getLast();
        return value != null && !classes.isInstance(value, arrayType);
    }

    private static String parameter(Method method, int index, boolean expanded) {
        if (expanded && index >= method.parameters().size() - 1) {
            String array = method.parameters().getLast().type();
            return array.substring(0, array.length() - 2);
        }

        return Objects.requireNonNullElse(method.parameters().get(index).type(), "java.lang.Object");
    }

    private int phase(Code code, @Nullable Signature signature, Method method, List<Object> arguments) {
        int size = method.parameters().size();
        if (method.isVarargs() ? arguments.size() < size - 1 : size != arguments.size())
            return -1;

        boolean expanded = expands(code, method, arguments);
        int phase = expanded ? 2 : 0;
        Code list = code.first("ARGUMENT_LIST");
        for (int index = 0; index < arguments.size(); index++) {
            charge(code);
            Object value = arguments.get(index);
            String target = parameter(method, index, expanded);
            String source = value instanceof Lambda lambda
                ? lambda.targetType()
                : list != null && list.nodes().size() == arguments.size()
                    ? list.nodes().get(index).type()
                    : null;
            if (code.kind().equals("METHOD_REFERENCE_EXPRESSION") && signature != null
                && signature.parameters() != null && signature.parameters().size() == arguments.size()) {
                source = signature.parameters().get(index);
            }

            boolean primitive = Values.isPrimitive(target);
            if (primitive) {
                String unboxed = Values.unboxed(source);
                if (source == null
                    ? !Values.canAssign(value, target, false)
                    : unboxed == null || !classes.subtype(unboxed, target))
                    return -1;
            } else if (source != null && !source.equals("null") && !Values.isPrimitive(source)) {
                if (!classes.subtype(source, target))
                    return -1;
            } else if (value != null && !(value instanceof Lambda) && !classes.isInstance(value, target))
                return -1;

            if (source != null && Values.isPrimitive(source) != primitive) {
                phase = Math.max(phase, 1);
            }
        }

        return phase;
    }

    private boolean moreSpecific(Method method, Method other, int size, boolean expanded) {
        boolean different = false;
        for (int index = 0; index < (expanded ? Math.max(size, method.parameters().size()) : size); index++) {
            charge(method.code());
            String first = parameter(method, index, expanded);
            String second = parameter(other, index, expanded);
            if (!classes.subtype(first, second))
                return false;

            different |= !first.equals(second);
        }

        return different;
    }

    public static Object libraryCall(Code code, Signature signature, @Nullable Object receiver, List<Object> args) {
        String name = signature.name();
        if (receiver instanceof Number number && args.isEmpty())
            return switch (name) {
                case "intValue" -> number.intValue();
                case "longValue" -> number.longValue();
                case "doubleValue" -> number.doubleValue();
                case "floatValue" -> number.floatValue();
                case "byteValue" -> number.byteValue();
                case "shortValue" -> number.shortValue();
                case "toString" -> number.toString();
                default -> throw unsupported(code, "Unsupported number method " + name);
            };

        if (receiver instanceof String text) {
            if (args.isEmpty())
                return switch (name) {
                    case "length" -> text.length();
                    case "isEmpty" -> text.isEmpty();
                    case "toString" -> text;
                    case "hashCode" -> text.hashCode();
                    default -> throw unsupported(code, "Unsupported string method " + name);
                };

            if (name.equals("equals") && args.size() == 1)
                return text.equals(args.getFirst());

            if (name.equals("charAt") && args.size() == 1)
                return text.charAt(integer(args.getFirst()));
        }

        if (receiver == null && "java.lang.String".equals(signature.owner())
            && Set.of("length", "isEmpty", "charAt", "equals", "toString").contains(name))
            throw new NullPointerException("Null String receiver");

        if ("java.lang.Math".equals(signature.owner())) {
            if (args.size() == 2 && name.equals("min"))
                return Math.min(integer(args.getFirst()), integer(args.getLast()));

            if (args.size() == 2 && name.equals("max"))
                return Math.max(integer(args.getFirst()), integer(args.getLast()));

            if (args.size() == 1 && name.equals("abs"))
                return Math.abs(integer(args.getFirst()));
        }

        throw unsupported(code, "Library call is unavailable: " + signature.owner() + "." + name);
    }

    private static int integer(Object value) {
        return (int) Values.assign(value, "int");
    }

    public static EvaluationException unknown(Code code, String message) {
        return new EvaluationException(Kind.UNKNOWN, message, code.location());
    }

    public static EvaluationException unsupported(Code code, String message) {
        return new EvaluationException(Kind.UNSUPPORTED, message, code.location());
    }

    public static EvaluationException limit(@Nullable Code code, String message) {
        return new EvaluationException(Kind.LIMIT_EXCEEDED, message, code == null ? null : code.location());
    }
}
