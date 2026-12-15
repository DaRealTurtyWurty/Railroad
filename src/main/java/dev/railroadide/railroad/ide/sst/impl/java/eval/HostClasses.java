package dev.railroadide.railroad.ide.sst.impl.java.eval;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.NavigableSet;

/**
 * The library classes that evaluated code may use directly: collections, strings, mathematics and vectors. Everything
 * else runs from its source, so evaluated code has no way to reach files, processes or Railroad itself.
 */
public final class HostClasses {
    private static final int MAXIMUM_SIZE = 1 << 24;
    private static final Pattern ALLOWED = Pattern.compile("""
        java\\.lang\\.(Object|String|CharSequence|StringBuilder|Math|StrictMath|Number|Integer|Long|Float|Double|Short\
        |Byte|Boolean|Character|Iterable|Comparable|Runnable|Record|Enum|\\w*Exception|AssertionError)\
        |java\\.util\\.(\\w*(List|Set|Map|Deque|Queue)|Map\\.Entry|\\w*(Collection|Iterator)|Collections|Arrays\
        |Objects|Optional\\w*|Random|BitSet|Comparator|StringJoiner|\\w*Exception)\
        |java\\.util\\.(function\\.\\w+|stream\\.(\\w*Stream(\\.Builder)?|Collectors?))\
        |java\\.util\\.concurrent\\.atomic\\.Atomic(Integer|Long|Boolean|Reference)\
        |org\\.joml\\.(Math|(Vector|Matrix|Quaternion|AxisAngle)\\w+)\
        |com\\.google\\.common\\.collect\\.(Immutable\\w+(\\.Builder)?|Lists|Maps|Sets|Iterables)""");
    private static final Set<String> BLOCKED = Set.of("getClass", "wait", "notify", "notifyAll", "parallel",
        "parallelStream", "parallelSetAll", "parallelSort", "parallelPrefix");
    private static final Set<String> SIZED = Set.of("repeat", "copyOf", "copyOfRange", "ensureCapacity",
        "setLength");
    private static final Map<String, String> SUBSTITUTES = Map.of(
        "it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap", "java.util.LinkedHashMap",
        "it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap", "java.util.LinkedHashMap",
        "it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap", "java.util.LinkedHashMap",
        "it.unimi.dsi.fastutil.objects.Object2ObjectMap", "java.util.Map",
        "it.unimi.dsi.fastutil.objects.ObjectArrayList", "java.util.ArrayList",
        "it.unimi.dsi.fastutil.objects.ObjectList", "java.util.List",
        "it.unimi.dsi.fastutil.objects.ObjectOpenHashSet", "java.util.LinkedHashSet",
        "it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet", "java.util.LinkedHashSet");
    private static final Object MISMATCH = new Object();
    private static final Map<String, Class<?>> CLASSES = new ConcurrentHashMap<>();

    private HostClasses() {
    }

    /**
     * Finds a library class that evaluated code may use.
     *
     * @param name qualified name, with dots or dollar signs between nested types
     * @return class, or null when it has to run from source
     */
    public static @Nullable Class<?> find(String name) {
        String canonical = name.replace('$', '.');
        Class<?> found = CLASSES.computeIfAbsent(canonical, HostClasses::load);
        return found == HostClasses.class ? null : found;
    }

    private static Class<?> load(String name) {
        String actual = SUBSTITUTES.getOrDefault(name, name);
        if (!ALLOWED.matcher(actual).matches())
            return HostClasses.class;

        String binary = actual;
        while (true) {
            try {
                return Class.forName(binary, false, HostClasses.class.getClassLoader());
            } catch (ClassNotFoundException _) {
                int separator = binary.lastIndexOf('.');
                if (separator < 0)
                    return HostClasses.class;

                binary = binary.substring(0, separator) + '$' + binary.substring(separator + 1);
            }
        }
    }

    /**
     * Calls a method of a library class.
     *
     * @param interpreter interpreter that runs lambdas and objects handed to the method
     * @param owner class the analyzer found the method in, or null when it isn't known
     * @param target object to call it on, or null for a static method
     * @param signature what the analyzer knows about the method
     * @param arguments argument values
     * @return result
     * @throws UnsupportedOperationException if there is no such method that evaluated code may use
     * @throws InvocationTargetException if the method throws an exception
     */
    public static @Nullable Object call(
        JavaInterpreter interpreter,
        @Nullable Class<?> owner,
        @Nullable Object target,
        SourceClass.Signature signature,
        List<Object> arguments
    ) throws InvocationTargetException {
        String name = signature.name();
        if (BLOCKED.contains(name) || name.contains("Address"))
            throw new UnsupportedOperationException(name + " can't be used here");

        if (SIZED.contains(name)) {
            checkSizes(arguments);
        }

        if (owner != null && target == null) {
            Object result = enumCollection(interpreter, owner, name, arguments);
            if (result != null)
                return result;
        }

        // The static type may be one that stands in for another, such as a TreeSet for an EnumSet.

        Collection<Class<?>> types = owner != null && (target == null || owner.isInstance(target))
            ? List.of(owner)
            : typesOf(target);
        for (Class<?> type : types) {
            List<Method> methods = Arrays.stream(type.getMethods()).filter(method -> method.getName().equals(name)
                && Modifier.isStatic(method.getModifiers()) == (target == null)).toList();
            Choice<Method> choice = choose(interpreter, methods, signature.parameters(), arguments);
            if (choice != null)
                return unwrap(() -> choice.method.invoke(target, choice.arguments));
        }

        throw new UnsupportedOperationException(name + " can't be used here");
    }

    private static Collection<Class<?>> typesOf(@Nullable Object target) {
        if (target == null)
            return List.of();

        Set<Class<?>> types = new LinkedHashSet<>();
        Deque<Class<?>> open = new ArrayDeque<>(List.of(target.getClass()));
        while (!open.isEmpty()) {
            Class<?> type = open.remove();
            if (find(type.getName()) == type) {
                types.add(type);
            }

            if (type.getSuperclass() != null) {
                open.add(type.getSuperclass());
            }

            open.addAll(List.of(type.getInterfaces()));
        }

        return types;
    }

    /**
     * Creates an object of a library class.
     *
     * @param interpreter interpreter that runs lambdas and objects handed to the constructor
     * @param type class to create
     * @param signature what the analyzer knows about the constructor
     * @param arguments argument values
     * @return new object
     * @throws UnsupportedOperationException if there is no such constructor
     * @throws InvocationTargetException if the constructor throws an exception
     */
    public static Object create(
        JavaInterpreter interpreter,
        Class<?> type,
        SourceClass.Signature signature,
        List<Object> arguments
    ) throws InvocationTargetException {
        if (type.getSimpleName().equals("EnumMap"))
            return arguments.getFirst() instanceof Map<?, ?> map ? new TreeMap<>(map) : new TreeMap<>();

        if (Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type) || type == BitSet.class) {
            checkSizes(arguments);
        }

        Choice<Constructor<?>> choice = choose(interpreter, List.of(type.getConstructors()), signature.parameters(),
            arguments);
        if (choice == null || Modifier.isAbstract(type.getModifiers()))
            throw new UnsupportedOperationException(type.getSimpleName() + " can't be created here");

        return unwrap(() -> choice.method.newInstance(choice.arguments));
    }

    /**
     * Finds a public field of a library class.
     *
     * @param type class or object type that has the field
     * @param name field name
     * @return field, or null when there is none
     */
    public static @Nullable Field field(Class<?> type, String name) {
        try {
            return type.getField(name);
        } catch (NoSuchFieldException _) {
            return null;
        }
    }

    private static void checkSizes(List<Object> arguments) {
        for (Object argument : arguments) {
            if (argument instanceof Integer size && size > MAXIMUM_SIZE)
                throw new UnsupportedOperationException("This would use too much memory");
        }
    }

    /**
     * Creates an array.
     *
     * @param component component type name
     * @param length number of elements
     * @param count number of arrays of this size that are made together
     * @return new array, of objects when the component type runs from source
     * @throws UnsupportedOperationException if the array would be too large
     */
    public static Object array(String component, int length, long count) {
        if (length < 0)
            throw new NegativeArraySizeException(String.valueOf(length));

        Class<?> type = componentClass(component);
        if (length * count > MAXIMUM_SIZE)
            throw new UnsupportedOperationException("This would use too much memory");

        return Array.newInstance(type, length);
    }

    private static Class<?> componentClass(String name) {
        if (name.endsWith("[]"))
            return componentClass(name.substring(0, name.length() - 2)).arrayType();

        Class<?> type = Values.primitive(name);
        if (type == null) {
            type = find(name);
        }

        // Lambdas and objects from source don't implement library interfaces themselves.

        return type == null || type.isInterface() ? Object.class : type;
    }

    private static @Nullable Object enumCollection(
        JavaInterpreter interpreter,
        Class<?> owner,
        String name,
        List<Object> arguments
    ) {
        if (name.equals("newEnumMap"))
            return arguments.getFirst() instanceof Map<?, ?> map ? new TreeMap<>(map) : new TreeMap<>();

        if (!owner.getSimpleName().equals("EnumSet"))
            return null;

        return switch (name) {
            case "noneOf" -> new TreeSet<>();
            case "allOf" -> new TreeSet<>(interpreter.constants(arguments.getFirst()));
            case "copyOf" -> new TreeSet<>((Collection<?>) arguments.getFirst());
            case "of" -> {
                NavigableSet<Object> set = new TreeSet<>();
                for (Object argument : arguments) {
                    if (argument instanceof Object[] rest) {
                        set.addAll(Arrays.asList(rest));
                    } else {
                        set.add(argument);
                    }
                }

                yield set;
            }

            case "range" -> new TreeSet<>(interpreter.constants(arguments.getFirst()))
                .subSet(arguments.getFirst(), true, arguments.getLast(), true);
            case "complementOf" -> {
                Collection<?> set = (Collection<?>) arguments.getFirst();
                if (set.isEmpty())
                    throw new UnsupportedOperationException("The complement of an empty set isn't known here");

                NavigableSet<Object> rest = new TreeSet<>(interpreter.constants(set.iterator().next()));
                rest.removeAll(set);
                yield rest;
            }

            default -> null;
        };
    }

    private static @Nullable Object unwrap(Call call) throws InvocationTargetException {
        try {
            return call.run();
        } catch (InvocationTargetException exception) {
            if (exception.getCause() instanceof EvaluationException problem)
                throw problem;

            if (exception.getCause() instanceof Error error)
                throw error;

            throw exception;
        } catch (ReflectiveOperationException exception) {
            throw new UnsupportedOperationException(exception.getMessage(), exception);
        }
    }

    private static <T extends Executable> @Nullable Choice<T> choose(
        JavaInterpreter interpreter,
        List<T> candidates,
        @Nullable List<@Nullable String> parameters,
        List<Object> arguments
    ) {
        Choice<T> best = null;
        for (T candidate : candidates) {
            Choice<T> choice = match(interpreter, candidate, arguments);
            if (choice == null)
                continue;

            if (parameters != null && matches(candidate, parameters)) {
                choice = new Choice<>(candidate, choice.arguments, -1);
            }

            // Bridges make inherited methods public or narrow a result type; the real method is preferred.

            if (candidate instanceof Method method && method.isBridge()) {
                choice = new Choice<>(candidate, choice.arguments, choice.cost + 1);
            }

            if (best == null || choice.cost < best.cost) {
                best = choice;
            }
        }

        return best;
    }

    private static boolean matches(Executable candidate, List<@Nullable String> parameters) {
        Class<?>[] types = candidate.getParameterTypes();
        if (types.length != parameters.size())
            return false;

        for (int index = 0; index < types.length; index++) {
            String name = parameters.get(index);
            boolean known = name != null && (name.contains(".") || Values.isPrimitive(name.replace("[]", "")));
            if (known && !types[index].getSimpleName().equals(simpleName(name)))
                return false;

            if (!known && types[index].isPrimitive())
                return false;
        }

        return true;
    }

    /**
     * Returns the last part of a type name.
     *
     * @param name qualified name
     * @return name without its package and surrounding types
     */
    public static String simpleName(String name) {
        return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
    }

    private static <T extends Executable> @Nullable Choice<T> match(
        JavaInterpreter interpreter,
        T candidate,
        List<Object> arguments
    ) {
        Class<?>[] types = candidate.getParameterTypes();
        if (types.length == arguments.size()) {
            Choice<T> choice = convert(interpreter, candidate, types, arguments);
            if (choice != null)
                return choice;
        }

        if (!candidate.isVarArgs() || arguments.size() < types.length - 1)
            return null;

        int fixed = types.length - 1;
        Class<?> component = types[fixed].getComponentType();
        Object rest = Array.newInstance(component, arguments.size() - fixed);
        for (int index = fixed; index < arguments.size(); index++) {
            Object value = convert(interpreter, arguments.get(index), component);
            if (value == MISMATCH)
                return null;

            Array.set(rest, index - fixed, value);
        }

        List<Object> packed = new ArrayList<>(arguments.subList(0, fixed));
        packed.add(rest);
        Choice<T> choice = convert(interpreter, candidate, types, packed);
        return choice == null ? null : new Choice<>(candidate, choice.arguments, choice.cost + 100);
    }

    private static <T extends Executable> @Nullable Choice<T> convert(
        JavaInterpreter interpreter,
        T candidate,
        Class<?>[] types,
        List<Object> arguments
    ) {
        Object[] values = new Object[types.length];
        int cost = 0;
        for (int index = 0; index < types.length; index++) {
            Object argument = arguments.get(index);
            values[index] = convert(interpreter, argument, types[index]);
            if (values[index] == MISMATCH)
                return null;

            cost += cost(argument, types[index]);
        }

        return new Choice<>(candidate, values, cost);
    }

    private static int cost(@Nullable Object argument, Class<?> type) {
        if (type == Object.class)
            return 10;

        if (argument == null || type.isInstance(argument))
            return 0;

        if (!type.isPrimitive())
            return 5;

        return switch (argument) {
            case Float _ -> type == float.class ? 0 : 1;
            case Integer _ -> type == int.class ? 0 : type == long.class ? 1 : type == float.class ? 2 : 3;
            case Long _ -> type == long.class ? 0 : type == float.class ? 1 : 2;
            case Character _ -> type == char.class ? 0 : type == int.class ? 1 : 2;
            default -> 0;
        };
    }

    private static @Nullable Object convert(JavaInterpreter interpreter, @Nullable Object value, Class<?> type) {
        if (type.isPrimitive()) {
            if (value instanceof Placeholder)
                return Values.defaultValue(type.getName());

            return widens(value, type) ? Values.convert(value, type.getName()) : MISMATCH;
        }

        if (value == null || type.isInstance(value))
            return value;

        if (value instanceof Placeholder)
            return null;

        if (type.isInterface() && (value instanceof Lambda || value instanceof Instance))
            return implement(interpreter, type, value);

        return MISMATCH;
    }

    private static boolean widens(@Nullable Object value, Class<?> type) {
        return switch (value) {
            case Boolean _ -> type == boolean.class;
            case Character _ -> type != boolean.class && type != short.class && type != byte.class;
            case Byte _ -> type != boolean.class && type != char.class;
            case Short _ -> type != boolean.class && type != char.class && type != byte.class;
            case Integer _ -> type == int.class || type == long.class || type == float.class || type == double.class;
            case Long _ -> type == long.class || type == float.class || type == double.class;
            case Float _ -> type == float.class || type == double.class;
            case Double _ -> type == double.class;
            case null, default -> false;
        };
    }

    /**
     * Makes a lambda or an object from source usable by library code.
     *
     * @param interpreter interpreter that runs its code
     * @param type library interface it is used as
     * @param value lambda or object
     * @return object that implements the interface
     */
    public static Object implement(JavaInterpreter interpreter, Class<?> type, Object value) {
        return Proxy.newProxyInstance(HostClasses.class.getClassLoader(), new Class<?>[]{type},
            (proxy, method, arguments) -> {
                List<Object> list = arguments == null ? List.of() : Arrays.asList(arguments);
                if (method.getDeclaringClass() == Object.class)
                    return switch (method.getName()) {
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> value.toString();
                    };

                if (method.isDefault() && !(value instanceof Instance instance
                    && interpreter.classes().findMethod(instance.type(), method.getName(), list.size()) != null))
                    return InvocationHandler.invokeDefault(proxy, method, arguments);

                Object result = interpreter.callValue(value,
                    new SourceClass.Signature(null, method.getName(), null), list);
                return Values.convert(result, method.getReturnType().getName());
            });
    }

    private record Choice<T>(T method, Object[] arguments, int cost) {
    }

    @FunctionalInterface
    private interface Call {
        @Nullable
        Object run() throws ReflectiveOperationException;
    }
}
