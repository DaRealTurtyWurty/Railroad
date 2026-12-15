package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Field;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Method;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Parameter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Signature;
import dev.railroadide.railroad.ide.sst.semantic.api.Symbol;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The classes that run from source, with Java's rules for finding their fields and methods.
 */
public final class SourceClasses {
    private static final Set<String> DECLARATIONS = Set.of("CLASS_DECLARATION", "INTERFACE_DECLARATION",
        "ENUM_DECLARATION", "RECORD_DECLARATION");

    private final Sources sources;
    private @Nullable SelectionEvaluation selection;
    private final Set<SourceClass> resolving = new HashSet<>();

    private final Map<String, SourceClass> classes = new HashMap<>();
    private final Set<String> missing = new HashSet<>();
    private final Map<Signature, Method> declared = new IdentityHashMap<>();
    private final Map<Method, Map<SourceClass, Method>> overrides = new IdentityHashMap<>();

    /**
     * Creates an empty set of classes.
     *
     * @param sources finds the source of classes when they are first needed
     */
    public SourceClasses(Sources sources) {
        this.sources = sources;
    }

    public void beginSelection(SelectionEvaluation selection) {
        clear();
        this.selection = selection;
    }

    public void resetFields() {
        classes.values().forEach(type -> type.fields().values().forEach(Field::reset));
    }

    public void clear() {
        selection = null;
        resolving.clear();
        classes.clear();
        clearLookups();
    }

    private void clearLookups() {
        declared.clear();
        overrides.clear();
        missing.clear();
    }

    /**
     * Forgets the user's classes, whose source may have changed, and looks for missing classes again.
     */
    public void forgetProject() {
        clearLookups();
        classes.values().removeIf(type -> type.code().unit().project());
    }

    /**
     * Adds the classes of a file.
     *
     * @param unit analyzed file
     * @return its top-level classes
     */
    public List<SourceClass> load(SourceUnit unit) {
        List<SourceClass> loaded = new ArrayList<>();
        for (Code part : new Code(unit, unit.model().syntaxTree().root()).nodes()) {
            if (isDeclaration(part)) {
                loaded.add(load(part, null));
            }
        }

        return loaded;
    }

    /**
     * Adds a class.
     *
     * @param declaration declaration of the class
     * @param outer class around it, or null for a top-level class
     * @return the class
     */
    public SourceClass load(Code declaration, @Nullable SourceClass outer) {
        String name = declaration.unit().model().declaredSymbol(declaration.node()).flatMap(Symbol::qualifiedName)
            .orElse(declaration.name());
        var type = new SourceClass(name, declaration, outer, null);
        register(type);
        return type;
    }

    private void register(SourceClass type) {
        classes.put(type.name(), type);
        type.nested().forEach(this::register);
    }

    /**
     * Returns whether code declares a class, interface, enum or record.
     *
     * @param code code to check
     * @return whether it declares a type
     */
    public static boolean isDeclaration(Code code) {
        return DECLARATIONS.contains(code.kind());
    }

    /**
     * Finds a class that runs from source.
     *
     * @param name qualified name, with dots or dollar signs between nested types
     * @return class, or null when its source isn't available
     */
    public @Nullable SourceClass find(String name) {
        return find(name, false);
    }

    /**
     * Resolves captured source only, without probing the host class loader.
     */
    public @Nullable SourceClass findSource(String name) {
        return find(name, true);
    }

    private @Nullable SourceClass find(String name, boolean sourceOnly) {
        String canonical = name.replace('$', '.');
        SourceClass known = classes.get(canonical);
        if (known != null || missing.contains(canonical))
            return known;

        if (selection != null) {
            if (canonical.startsWith("java."))
                return null;

            selection.check();
        }

        SourceUnit unit = selection != null || sourceOnly || HostClasses.find(canonical) == null
            ? sources.find(canonical)
            : null;
        if (selection != null) {
            selection.check();
            if (unit != null && !unit.project())
                return null;
        }

        if (unit != null) {
            load(unit);
        }

        SourceClass found = classes.get(canonical);
        if (found == null) {
            missing.add(canonical);
        }

        return found;
    }

    /**
     * Returns a class and everything it inherits from, as far as the source is available.
     *
     * @param type class
     * @return the class, its superclasses, then their interfaces
     */
    public List<SourceClass> ancestors(SourceClass type) {
        if (type.ancestors() != null)
            return type.ancestors();

        if (selection != null) {
            selection.charge(type.code());
            selection.beforeCall(type.code(), resolving.size());
        }

        if (!resolving.add(type))
            throw SelectionEvaluation.unknown(type.code(), "Cyclic inheritance involving " + type.name());

        try {
            return resolveAncestors(type);
        } finally {
            resolving.remove(type);
        }
    }

    private List<SourceClass> resolveAncestors(SourceClass type) {
        List<SourceClass> found = new ArrayList<>(List.of(type));
        List<String> parents = new ArrayList<>(type.interfaces());
        if (type.superclass() != null) {
            parents.addFirst(type.superclass());
        }

        for (String name : parents) {
            SourceClass parent = find(name);
            if (parent != null) {
                ancestors(parent).stream().filter(ancestor -> !found.contains(ancestor)).forEach(found::add);
            }
        }

        // Methods of superclasses take precedence over those of interfaces.

        List<SourceClass> ordered = new ArrayList<>();
        ordered.add(type);
        found.stream().skip(1).filter(ancestor -> !ancestor.isInterface()).forEach(ordered::add);
        found.stream().skip(1).filter(SourceClass::isInterface).forEach(ordered::add);
        return type.setAncestors(ordered);
    }

    /**
     * Finds the class that another one extends.
     *
     * @param type class
     * @return superclass, or null when there is none or its source isn't available
     */
    public @Nullable SourceClass superclass(SourceClass type) {
        SourceClass superclass = type.superclass() == null ? null : find(type.superclass());
        return superclass == null || superclass.isInterface() ? null : superclass;
    }

    /**
     * Returns whether a class is another one or inherits from it.
     *
     * @param type class to check
     * @param ancestor qualified name of the possible ancestor, which may be a class without source
     * @return whether objects of the class are objects of the ancestor
     */
    public boolean inherits(SourceClass type, String ancestor) {
        String canonical = ancestor.replace('$', '.');
        return ancestors(type).stream().anyMatch(candidate -> candidate.name().equals(canonical)
            || canonical.equals(candidate.superclass()) || candidate.interfaces().contains(canonical));
    }

    /**
     * SST can retain a simple java.lang name in a workspace without a JDK index.
     */
    public @Nullable String exceptionType(@Nullable String name) {
        if (name == null || name.contains("."))
            return name;

        String implicit = "java.lang." + name;
        return ExceptionValues.supports(implicit) && findSource(name) == null ? implicit : name;
    }

    /**
     * Returns whether a value has a type.
     *
     * @param value value to check
     * @param type qualified type name
     * @return whether the value is an instance of the type
     */
    public boolean isInstance(@Nullable Object value, String type) {
        if (value == null || value instanceof Placeholder)
            return false;

        if (selection != null) {
            if ("java.lang.Object".equals(type)
                || ExceptionValues.isException(value) && ExceptionValues.matches(value, exceptionType(type)))
                return true;

            if (value instanceof Instance instance)
                return inherits(instance.type(), type) || instance.type().isRecord() && type.equals("java.lang.Record")
                    || instance.constant() != null && type.equals("java.lang.Enum");

            if (value instanceof Lambda lambda)
                return lambda.targetType() != null && subtype(lambda.targetType(), type);

            String array = selection.arrayType(value);
            return subtype(array == null ? value.getClass().getName() : array, type);
        }

        Class<?> host = HostClasses.find(type);
        if (host == Object.class)
            return true;

        if (value instanceof Instance instance)
            return inherits(instance.type(), type);

        if (value instanceof Lambda)
            return host != null && host.isInterface();

        if (type.endsWith("[]"))
            return value.getClass().isArray();

        return host != null && host.isInstance(value);
    }

    /**
     * Checks widening conversions using source declarations and the modeled library types.
     */
    public boolean subtype(String from, String to) {
        if (from.equals(to) || Values.isString(from) && Values.isString(to))
            return true;

        if (Values.isPrimitive(from) || Values.isPrimitive(to))
            return Values.isPrimitive(from) && Values.canAssign(Values.defaultValue(from), to, false);

        if (to.equals("java.lang.Object"))
            return true;

        if (from.endsWith("[]")) {
            if (!to.endsWith("[]"))
                return to.equals("java.lang.Cloneable") || to.equals("java.io.Serializable");

            String component = from.substring(0, from.length() - 2);
            return !Values.isPrimitive(component) && subtype(component, to.substring(0, to.length() - 2));
        }

        if (Values.isString(from))
            return to.equals("java.lang.CharSequence") || to.equals("java.lang.Comparable")
                || to.equals("java.io.Serializable");

        if (from.equals("java.lang.Number"))
            return to.equals("java.io.Serializable");

        if (ExceptionValues.subtype(from, to))
            return true;

        String primitive = Values.unboxed(from);
        if (primitive != null)
            return to.equals("java.lang.Number") && !primitive.equals("boolean") && !primitive.equals("char")
                || to.equals("java.lang.Comparable") || to.equals("java.io.Serializable");

        SourceClass source = findSource(from);
        return source != null && inherits(source, to);
    }

    /**
     * Finds a field.
     *
     * @param type class that has or inherits the field
     * @param name field name
     * @return field, or null when there is none
     */
    public @Nullable Field findField(SourceClass type, String name) {
        for (SourceClass ancestor : ancestors(type)) {
            Field field = ancestor.fields().get(name);
            if (field != null)
                return field;
        }

        return null;
    }

    /**
     * Picks the method or constructor that a call means.
     *
     * @param candidates methods with the right name
     * @param types parameter types the analyzer found, or null when they aren't known
     * @param arguments argument values, which decide when the types don't
     * @return method, or null when none takes that many arguments
     */
    public @Nullable Method choose(
        List<Method> candidates,
        @Nullable List<@Nullable String> types,
        List<Object> arguments
    ) {
        Method best = null;
        int lowest = Integer.MAX_VALUE;
        for (Method method : candidates) {
            if (!accepts(method, arguments.size()))
                continue;

            int cost = types != null && matches(method, types) ? -1 : cost(method, arguments);
            if (cost < lowest) {
                best = method;
                lowest = cost;
            }
        }

        return best;
    }

    private static boolean accepts(Method method, int count) {
        int size = method.parameters().size();
        return size == count || method.isVarargs() && count >= size - 1;
    }

    private static boolean matches(Method method, List<@Nullable String> types) {
        if (method.parameters().size() != types.size())
            return false;

        for (int index = 0; index < types.size(); index++) {
            String expected = types.get(index);
            String actual = method.parameters().get(index).type();
            if (expected != null && actual != null
                && HostClasses.simpleName(actual).equals(HostClasses.simpleName(expected)))
                continue;

            // Class files give type variables by their name, such as T.
            boolean variable = actual == null || expected == null || !expected.contains(".");
            if (!variable || actual != null && Values.isPrimitive(actual)
                || expected != null && Values.isPrimitive(expected))
                return false;
        }

        return true;
    }

    private int cost(Method method, List<Object> arguments) {
        int fixed = method.parameters().size() - (method.isVarargs() ? 1 : 0);
        int cost = method.isVarargs() ? 50 : 0;
        for (int index = 0; index < Math.min(arguments.size(), fixed); index++) {
            String type = method.parameters().get(index).type();
            Object argument = arguments.get(index);
            if (type == null) {
                cost += 2;
            } else if (Values.isPrimitive(type)) {
                boolean fits = argument instanceof Boolean
                    ? type.equals("boolean")
                    : !type.equals("boolean") && Values.isNumber(argument);
                boolean exact = fits && argument.getClass() == Values.convert(argument, type).getClass();
                cost += exact ? 0 : fits || argument instanceof Placeholder ? 1 : 1000;
            } else if (argument != null && !isInstance(argument, type)) {
                cost += argument instanceof Lambda || argument instanceof Placeholder ? 1 : 1000;
            }
        }

        return cost;
    }

    /**
     * Finds the method that a call names, in a class or what it inherits from.
     *
     * @param type class to start at
     * @param signature what the analyzer knows about the method
     * @param arguments argument values
     * @return method, possibly one without code, or null when there is none
     */
    public @Nullable Method findMethod(SourceClass type, Signature signature, List<Object> arguments) {
        Method known = declared.get(signature);
        if (known != null && ancestors(type).contains(known.owner()))
            return known;

        Method loose = null;
        for (SourceClass ancestor : ancestors(type)) {
            List<Method> candidates = ancestor.methods().stream()
                .filter(method -> method.name().equals(signature.name())).toList();
            Method method = choose(candidates, signature.parameters(), arguments);
            if (method == null)
                continue;

            if (signature.parameters() == null || matches(method, signature.parameters())) {
                // Calls in code keep their signature, others make a new one each time.
                if (signature.owner() != null) {
                    declared.put(signature, method);
                }

                return method;
            }

            if (loose == null) {
                loose = method;
            }
        }

        return loose;
    }

    /**
     * Finds the method that runs for an object.
     *
     * @param method method that a call names
     * @param type class of the object
     * @return the method itself or the one that overrides it
     */
    public Method override(Method method, SourceClass type) {
        if (method.isStatic() || method.owner() == type || method.code().has("TOKEN_PRIVATE_KEYWORD"))
            return method;

        Map<SourceClass, Method> known = overrides.computeIfAbsent(method, _ -> new HashMap<>());
        Method override = known.get(type);
        if (override == null) {
            override = ancestors(type).stream().flatMap(ancestor -> ancestor.methods().stream())
                .filter(candidate -> candidate == method || overrides(candidate, method)).findFirst().orElse(method);
            known.put(type, override);
        }

        return override;
    }

    private boolean overrides(Method candidate, Method method) {
        if (candidate.body() == null || candidate.isStatic() || !candidate.name().equals(method.name()))
            return false;

        List<@Nullable String> types = new ArrayList<>();
        method.parameters().stream().map(Parameter::type).forEach(types::add);
        if (selection == null)
            return matches(candidate, types);

        if (candidate.parameters().size() != types.size() || candidate.code().has("TOKEN_PRIVATE_KEYWORD"))
            return false;

        for (int index = 0; index < types.size(); index++) {
            String expected = types.get(index);
            String actual = candidate.parameters().get(index).type();
            if (expected == null ? Values.isPrimitive(actual) : !expected.equals(actual))
                return false;
        }

        return true;
    }

    /**
     * Finds a method with code that a class declares or inherits.
     *
     * @param type class
     * @param name method name
     * @param count number of parameters
     * @return method, or null when there is none
     */
    public @Nullable Method findMethod(SourceClass type, String name, int count) {
        for (SourceClass ancestor : ancestors(type)) {
            for (Method method : ancestor.methods()) {
                if (method.parameters().size() == count && !method.isStatic() && method.body() != null
                    && method.name().equals(name))
                    return method;
            }
        }

        return null;
    }

    /**
     * Finds the source of classes.
     */
    @FunctionalInterface
    public interface Sources {
        /**
         * Finds the file that declares a class.
         *
         * @param name qualified name with dots, possibly of a nested class
         * @return analyzed file, or null when its source isn't available
         */
        @Nullable
        SourceUnit find(String name);
    }
}
