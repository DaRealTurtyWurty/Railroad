package dev.railroadide.railroad.ide.sst.impl.java.eval;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Data carried by an interpreted exception or by the Throwable superclass of a source object.
 * Class literals supply the hierarchy for catch matching. User code cannot load a class or invoke a
 * host constructor through this list.
 */
public final class ExceptionValues {
    private static final Map<String, Class<? extends Throwable>> TYPES = Stream.<Class<? extends Throwable>>of(
        Throwable.class, Exception.class, RuntimeException.class, IOException.class, ArithmeticException.class,
        IllegalArgumentException.class, IllegalStateException.class, UnsupportedOperationException.class,
        NullPointerException.class, NumberFormatException.class, NoSuchElementException.class, ClassCastException.class,
        IndexOutOfBoundsException.class, ArrayIndexOutOfBoundsException.class, StringIndexOutOfBoundsException.class,
        ArrayStoreException.class, NegativeArraySizeException.class, SecurityException.class, Error.class,
        AssertionError.class, MatchException.class, ExceptionInInitializerError.class, NoClassDefFoundError.class,
        LinkageError.class).collect(Collectors.toUnmodifiableMap(Class::getName, Function.identity()));

    private final Class<? extends Throwable> type;
    private final @Nullable String message;
    private final @Nullable Object cause;
    private final List<Object> suppressed = new ArrayList<>();

    private ExceptionValues(Class<? extends Throwable> type, @Nullable String message, @Nullable Object cause) {
        this.type = type;
        this.message = message;
        this.cause = cause;
    }

    public static ExceptionValues initializerFailure(Object cause) {
        return new ExceptionValues(ExceptionInInitializerError.class, null, cause);
    }

    public String type() {
        return type.getName();
    }

    public static boolean supports(@Nullable String type) {
        return type != null && TYPES.containsKey(type);
    }

    public static boolean subtype(String from, String to) {
        Class<? extends Throwable> source = TYPES.get(from);
        Class<? extends Throwable> target = TYPES.get(to);
        return source != null && target != null && target.isAssignableFrom(source);
    }

    public static ExceptionValues create(SelectionEvaluation selection, Code code, String type, List<Object> args) {
        Class<? extends Throwable> kind = TYPES.get(type);
        if (kind == null)
            throw SelectionEvaluation.unsupported(code, "Unsupported exception type " + type);

        if (args.isEmpty() && kind != MatchException.class)
            return new ExceptionValues(kind, null, null);

        boolean acceptsCause = kind == Throwable.class || kind == Exception.class || kind == RuntimeException.class
            || kind == IOException.class || kind == IllegalArgumentException.class
            || kind == IllegalStateException.class
            || kind == SecurityException.class || kind == UnsupportedOperationException.class
            || kind == NoSuchElementException.class || kind == Error.class;
        if (args.isEmpty() || args.size() > 2)
            throw SelectionEvaluation.unsupported(code, "Unsupported exception constructor for " + type);

        Object first = args.getFirst();
        if (args.size() == 1 && kind != MatchException.class) {
            if (first == null || first instanceof String)
                return new ExceptionValues(kind, (String) first, null);

            if ((acceptsCause || kind == AssertionError.class) && isException(first))
                return new ExceptionValues(kind, describe(selection, first), first);

            if (kind == AssertionError.class && (Values.isNumber(first) || first instanceof Boolean))
                return new ExceptionValues(kind, String.valueOf(first), null);

            if (first instanceof Integer index) {
                if (kind == ArrayIndexOutOfBoundsException.class)
                    return new ExceptionValues(kind, "Array index out of range: " + index, null);

                if (kind == StringIndexOutOfBoundsException.class)
                    return new ExceptionValues(kind, "String index out of range: " + index, null);
            }

            if (kind == IndexOutOfBoundsException.class && (first instanceof Integer || first instanceof Long))
                return new ExceptionValues(kind, "Index out of range: " + first, null);
        }

        if (args.size() == 2 && (acceptsCause || kind == AssertionError.class || kind == MatchException.class)
            && (first == null || first instanceof String)
            && (args.getLast() == null || isException(args.getLast())))
            return new ExceptionValues(kind, (String) first, args.getLast());

        throw SelectionEvaluation.unsupported(code, "Unsupported exception constructor for " + type);
    }

    private static @Nullable ExceptionValues data(@Nullable Object value) {
        return switch (value) {
            case ExceptionValues exception -> exception;
            case Instance instance -> instance.exception();
            case null, default -> null;
        };
    }

    public static boolean isException(@Nullable Object value) {
        return value instanceof Throwable || data(value) != null;
    }

    public static boolean matches(@Nullable Object value, String type) {
        Class<? extends Throwable> target = TYPES.get(type);
        if (target == null)
            return false;

        ExceptionValues data = data(value);
        return data != null ? target.isAssignableFrom(data.type) : target.isInstance(value);
    }

    public static @Nullable Object call(
        SelectionEvaluation selection,
        Code code,
        Object receiver,
        String name,
        List<Object> args
    ) {
        if (!args.isEmpty() || !isException(receiver))
            throw SelectionEvaluation.unsupported(code, "Unsupported exception call " + name);

        ExceptionValues data = data(receiver);
        return switch (name) {
            case "getMessage", "getLocalizedMessage" ->
                data == null ? ((Throwable) receiver).getMessage() : data.message;
            case "getCause" -> data == null ? ((Throwable) receiver).getCause() : data.cause;
            case "getSuppressed" -> {
                selection.allocate(code, 1 + (data == null ? 0 : data.suppressed.size()));
                Object[] array = data == null ? ((Throwable) receiver).getSuppressed() : data.suppressed.toArray();
                selection.recordArray(array, "java.lang.Throwable");
                yield array;
            }

            case "toString" -> describe(selection, receiver);
            default -> throw SelectionEvaluation.unsupported(code, "Unsupported exception call " + name);
        };
    }

    /**
     * Describes a failure without invoking user-supplied toString implementations.
     */
    public static String describe(Object value) {
        return describe(null, value);
    }

    public static String describe(@Nullable SelectionEvaluation selection, Object value) {
        ExceptionValues data = data(value);
        String name = switch (value) {
            case Instance instance -> instance.type().name();
            case ExceptionValues exception -> exception.type();
            default -> value.getClass().getName();
        };

        String message = data != null ? data.message : value instanceof Throwable thrown ? thrown.getMessage() : null;
        if (message == null)
            return name;

        if (selection != null) {
            selection.beforeCombine("+", name + ": ", message);
        }

        return name + ": " + message;
    }

    public static EvaluationException suppress(EvaluationException primary, EvaluationException secondary) {
        Object value = primary.thrown();
        if (value == secondary.thrown())
            return new EvaluationException("Self-suppression not permitted", secondary.location(),
                new IllegalArgumentException("Self-suppression not permitted"));

        ExceptionValues data = data(value);
        if (data == null && value instanceof Throwable throwable) {
            data = new ExceptionValues(throwable.getClass(), throwable.getMessage(), throwable.getCause());
            primary = new EvaluationException(primary.getMessage(), primary.location(), data);
        }

        if (data != null) {
            data.suppressed.add(secondary.thrown());
        }

        return primary;
    }

    @Override
    public String toString() {
        return describe(this);
    }
}
