package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.eval.Scope.Frame;
import dev.railroadide.railroad.ide.sst.impl.java.eval.Scope.Place;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Field;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Method;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Parameter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClass.Signature;
import dev.railroadide.railroad.ide.sst.java.api.JavaSymbolKind;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import dev.railroadide.railroad.ide.sst.semantic.api.Symbol;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxNode;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Runs Java code straight from its syntax tree, without compiling it.
 *
 * <p>
 * Editor requests must use {@link #evaluateSelection}. This entry point runs bounded source code,
 * with captured project declarations and a small list of direct library operations.
 *
 * <p>
 * The lower-level API also handles objects, deferred values and reflective dispatch through {@link HostClasses}.
 * It is intended for internal use. An interpreter must not be used by two threads at once.
 */
public final class JavaInterpreter {
    private static final long MAXIMUM_STEPS = 50_000_000;
    private static final int MAXIMUM_DEPTH = 200;
    private static final int CHECK_INTERVAL = 1 << 10;
    private static final int MAXIMUM_TEXT = 1 << 20;
    private static final Set<JavaSymbolKind> TYPES = Set.of(JavaSymbolKind.CLASS, JavaSymbolKind.INTERFACE,
        JavaSymbolKind.ENUM, JavaSymbolKind.RECORD, JavaSymbolKind.ANNOTATION);
    private static final Object UNKNOWN = new Object();

    private final SourceClasses classes;
    private final Map<String, NativeConstructor> nativeConstructors = new HashMap<>();
    private final Set<Code> finishedBlocks = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Deque<Code> calls = new ArrayDeque<>();
    private final Deque<Object> selves = new ArrayDeque<>();
    private final Set<String> tracked = new HashSet<>();
    private final Map<Object, CodeLocation> origins = new IdentityHashMap<>();
    private final Map<String, String> stringConstants = new HashMap<>();
    private final Map<SyntaxNode, Boolean> constantExpressions = new IdentityHashMap<>();
    private Runnable activityCheck = () -> {
    };

    private long steps;
    private @Nullable SelectionEvaluation selection;

    /**
     * Creates an interpreter.
     *
     * @param sources finds the source of classes
     */
    public JavaInterpreter(SourceClasses.Sources sources) {
        classes = new SourceClasses(sources);
    }

    /**
     * Returns the classes that run from source.
     *
     * @return loaded classes
     */
    public SourceClasses classes() {
        return classes;
    }

    /**
     * Replaces the constructors of a class.
     *
     * @param className qualified name
     * @param constructor makes the value that stands for a new object
     */
    public void replaceConstructor(String className, NativeConstructor constructor) {
        nativeConstructors.put(className, constructor);
    }

    /**
     * Remembers where in the user's code objects of a class are created. Objects that such an object makes later, in
     * its own methods, are then traced back to that place as well.
     *
     * @param className qualified name
     */
    public void trackOrigins(String className) {
        tracked.add(className);
    }

    /**
     * Starts a fresh run, resetting the execution limits, static fields and initialization state.
     *
     * @param check called regularly, and throws when the run is no longer wanted
     */
    public void begin(Runnable check) {
        check.run();
        activityCheck = check;
        steps = 0;
        calls.clear();
        selves.clear();
        origins.clear();
        finishedBlocks.clear();
        stringConstants.clear();
        constantExpressions.clear();
        classes.resetFields();
    }

    /**
     * Evaluates a single expression from the captured semantic model. Each request owns its source
     * bindings and execution state. The caller supplies the SST request's cancellation and deadline check.
     */
    public EvaluationResult.Value evaluateSelection(SourceUnit unit, SyntaxNode expression, Runnable check) {
        begin(check);
        selection = new SelectionEvaluation(check, classes);
        classes.beginSelection(selection);
        var code = new Code(unit, expression);
        try {
            if (!unit.project())
                throw problem(code, "Evaluation requires captured project source");

            classes.load(unit);
            check.run();
            SyntaxNode parent = expression;
            while (parent != null && !SourceClasses.isDeclaration(new Code(unit, parent))) {
                parent = parent.parent().orElse(null);
            }

            String name = parent == null
                ? null
                : unit.model().declaredSymbol(parent)
                    .flatMap(Symbol::qualifiedName).orElse(null);
            SourceClass owner = name == null ? null : classes.findSource(name);
            if (owner == null || owner.code().node() != parent)
                throw SelectionEvaluation.unknown(code, "Cannot identify the enclosing type");

            Object value = evaluate(code, scope(owner, null));
            check.run();
            return selection.result(code, value);
        } catch (StackOverflowError _) {
            throw SelectionEvaluation.limit(code, "Expression is nested too deeply");
        } finally {
            selection = null;
            classes.clear();
            stringConstants.clear();
            constantExpressions.clear();
            activityCheck = () -> {
            };
        }
    }

    private Object type(@Nullable String name, Code at) {
        Class<?> host = name == null ? null : HostClasses.find(name);
        SourceClass source = name == null || host != null ? null : classes.find(name);
        if (host == null && source == null)
            throw problem(at, "The source of %s isn't available".formatted(name == null ? at.text() : name));

        return host == null ? source : host;
    }

    /**
     * Returns the place in the user's code that is running, for library code the place that called it.
     *
     * @param code code that runs now, or null when that is the last call
     * @return location, or null when no code of the user is involved
     */
    private @Nullable CodeLocation locate(@Nullable Code code) {
        if (code != null && code.unit().project())
            return code.location();

        Code call = calls.stream().filter(candidate -> candidate.unit().project()).findFirst().orElse(null);
        if (call != null)
            return callLocation(call);

        return selves.stream().map(origins::get).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * Returns where a call is, from its method name on, so a chain of calls gives each its own place.
     */
    private static CodeLocation callLocation(Code call) {
        CodeLocation whole = call.location();
        Code list = call.first("ARGUMENT_LIST");
        int index = list == null ? -1 : call.nodes().indexOf(list) - 1;
        if (!call.kind().equals("METHOD_INVOCATION_EXPRESSION") || index <= 0)
            return whole;

        int start = call.nodes().get(index).location().start();
        return new CodeLocation(whole.unit(), start, whole.end());
    }

    private EvaluationException problem(Code at, String message) {
        return new EvaluationException(message, locate(at), null);
    }

    private EvaluationException thrown(Code at, Object value) {
        String message = value instanceof Throwable throwable
            ? Objects.requireNonNullElse(throwable.getMessage(), throwable.getClass().getSimpleName())
            : selection == null ? String.valueOf(value) : ExceptionValues.describe(selection, value);
        return new EvaluationException(message, locate(at), value);
    }

    private void step(Code at) {
        if (selection != null) {
            selection.step(at);
            return;
        }

        if (++steps % CHECK_INTERVAL == 0) {
            activityCheck.run();
        }

        if (steps > MAXIMUM_STEPS)
            throw problem(at, "This code runs for too long");
    }

    // Objects

    /**
     * Creates an object.
     *
     * @param type class to create
     * @param arguments constructor arguments
     * @return new object, or what a replaced constructor gives
     */
    public Object create(SourceClass type, List<Object> arguments) {
        return create(type, null, arguments, null, null);
    }

    /**
     * Creates an object whose fields get their starting values when they are first read. Fields that can't be worked
     * out outside the game get default values.
     *
     * @param type class to create
     * @return new object
     */
    public Instance createDeferred(SourceClass type) {
        var instance = new Instance(this, type, null, null);
        setDefaults(instance);
        List<Object> arguments = new ArrayList<>();
        if (type.isRecord()) {
            type.components().forEach(component -> arguments.add(Values.defaultValue(component.type())));
        }

        construct(instance, type, null, arguments, true);
        return instance;
    }

    private Object create(
        SourceClass type,
        @Nullable Signature signature,
        List<Object> arguments,
        @Nullable Object outer,
        @Nullable Scope captured
    ) {
        if (selection != null) {
            initializeStatics(type);
            selection.allocate(type.code(), 1);
        }

        NativeConstructor replacement = selection == null ? nativeConstructors.get(type.name()) : null;
        if (replacement != null)
            return replacement.create(arguments, locate(null));

        var instance = new Instance(this, type, outer, captured);
        if (tracked.contains(type.name())) {
            CodeLocation origin = locate(null);
            if (origin != null) {
                origins.put(instance, origin);
            }
        }

        setDefaults(instance);
        construct(instance, type, signature, arguments, false);
        return instance;
    }

    private void setDefaults(Instance instance) {
        for (SourceClass ancestor : classes.ancestors(instance.type())) {
            for (Field field : ancestor.fields().values()) {
                if (!field.isStatic()) {
                    if (selection != null) {
                        selection.allocate(field.declaration(), 1);
                    }

                    instance.set(field, Values.defaultValue(field.type()));
                }
            }
        }
    }

    private static Scope scope(SourceClass type, @Nullable Object self) {
        return new Scope(type, self,
            self instanceof Instance instance && instance.type() == type ? instance.captured() : null);
    }

    private void construct(
        Instance instance,
        SourceClass type,
        @Nullable Signature signature,
        List<Object> arguments,
        boolean deferred
    ) {
        Method constructor = selection == null
            ? classes.choose(type.constructors(), signature == null ? null : signature.parameters(), arguments)
            : selection.method(calls.peek(), type, signature, arguments, true);
        if (selection != null && constructor == null && !type.constructors().isEmpty() && !type.isRecord())
            throw SelectionEvaluation.unknown(type.code(), "No applicable constructor for " + type.name());

        Scope scope = scope(type, instance);
        if (type.isRecord() && (constructor == null || constructor.isCompact())) {
            constructRecord(instance, type, constructor, arguments, scope);
            return;
        }

        if (constructor == null) {
            if (!arguments.isEmpty() && !type.isAnonymous())
                throw problem(type.code(), "%s has no such constructor".formatted(type.name()));

            constructSuperclass(instance, type, signature, arguments, deferred);
            initialize(instance, type, deferred);
            return;
        }

        bind(constructor, arguments, scope);
        List<Code> statements = constructor.body() == null ? List.of() : constructor.body().nodes();
        if (statements.stream().noneMatch(statement -> constructorCall(statement) != null)) {
            constructSuperclass(instance, type, null, List.of(), deferred);
            initialize(instance, type, deferred);
        }

        for (Code statement : statements) {
            Code call = constructorCall(statement);
            if (call == null) {
                if (execute(statement, scope) != null)
                    return;

                continue;
            }

            List<Object> values = arguments(call.first("ARGUMENT_LIST"), scope);
            Signature target = Signature.of(call.unit(), call.symbol(), "<init>");
            during(call, () -> {
                if (call.has("THIS_EXPRESSION")) {
                    construct(instance, type, target, values, deferred);
                } else {
                    constructSuperclass(instance, type, target, values, deferred);
                    initialize(instance, type, deferred);
                }

                return null;
            });
        }
    }

    private void constructRecord(
        Instance instance,
        SourceClass type,
        @Nullable Method constructor,
        List<Object> arguments,
        Scope scope
    ) {
        List<Field> components = type.components();
        int last = components.size() - 1;
        if (type.hasVarargsComponent()) {
            arguments = packVarargs(type.code(), arguments, last, components.get(last).type());
        }

        if (components.size() != arguments.size())
            throw problem(type.code(), "%s has no such constructor".formatted(type.name()));

        for (int index = 0; index < components.size(); index++) {
            Field field = components.get(index);
            Object argument = arguments.get(index);
            scope.declare(field.name(), field.type(), selection == null
                ? Values.convert(argument, field.type())
                : assign(argument, field.type(), null));
        }

        if (constructor != null && constructor.body() != null) {
            execute(constructor.body(), scope);
        }

        components.forEach(field -> instance.set(field, scope.find(field.name()).get()));
    }

    private static @Nullable Code constructorCall(Code statement) {
        Code call = statement.kind().equals("EXPRESSION_STATEMENT")
            ? statement.first("METHOD_INVOCATION_EXPRESSION")
            : null;
        return call != null && call.nodes().size() == 2 && (call.has("SUPER_EXPRESSION") || call.has("THIS_EXPRESSION"))
            ? call
            : null;
    }

    private void constructSuperclass(
        Instance instance,
        SourceClass type,
        @Nullable Signature signature,
        List<Object> arguments,
        boolean deferred
    ) {
        SourceClass superclass = classes.superclass(type);
        if (selection != null) {
            if (superclass != null) {
                during(signature == null ? type.code() : calls.peek(), () -> {
                    construct(instance, superclass, signature, arguments, false);
                    return null;
                });
            } else if (ExceptionValues.supports(classes.exceptionType(type.superclass()))) {
                instance.setException(ExceptionValues.create(selection, type.code(),
                    classes.exceptionType(type.superclass()), arguments));
            } else if (type.superclass() != null && !"java.lang.Object".equals(type.superclass())
                && !(type.isAnonymous() && classes.findSource(type.superclass()) != null))
                throw problem(type.code(), "Unavailable superclass " + type.superclass());

            return;
        }

        if (superclass != null) {
            construct(instance, superclass, signature, arguments, deferred);
        } else if (type.superclass() != null) {
            type(type.superclass(), type.code());
        }
    }

    private void initialize(Instance instance, SourceClass type, boolean deferred) {
        for (Code initializer : type.initializers()) {
            if (initializer.kind().equals("INSTANCE_INITIALIZER")) {
                execute(initializer.first("BLOCK"), scope(type, instance));
                continue;
            }

            Field field = type.fields().get(initializer.name());
            if (field.initializer() == null)
                continue;

            if (deferred) {
                Instance.Deferred value = () -> {
                    try {
                        return assignable(field.initializer(), scope(type, instance), field.type());
                    } catch (EvaluationException _) {
                        return placeholder(field.type());
                    }
                };

                instance.set(field, value);
            } else {
                instance.set(field, assignable(field.initializer(), scope(type, instance), field.type()));
            }
        }
    }

    /**
     * Returns the constants of an enum.
     *
     * @param type enum, or one of its constants
     * @return constants in order
     * @throws IllegalArgumentException if it is something else
     */
    public List<Object> constants(Object type) {
        SourceClass owner = type instanceof Instance instance && instance.constant() != null
            ? instance.constant().owner()
            : type instanceof SourceClass source ? source : null;
        if (owner == null || !owner.isEnum())
            throw new IllegalArgumentException("An enum is needed here");

        return owner.constants().stream().map(this::value).toList();
    }

    private Object constant(Field field) {
        Code code = Objects.requireNonNull(field.initializer());
        SourceClass owner = field.owner();
        Code body = code.first("ANONYMOUS_CLASS_BODY");
        SourceClass type = body == null
            ? owner
            : new SourceClass(owner.name() + "." + field.name(), body, owner, owner.name());
        var instance = new Instance(this, type, null, null);
        Code list = code.first("ARGUMENT_LIST");
        instance.setConstant(field, () -> {
            setDefaults(instance);
            construct(instance, type, null, arguments(list, scope(owner, null)), false);
        });

        if (selection != null) {
            selection.allocate(code, 1);
            during(code, () -> {
                instance.complete();
                return null;
            });
        }

        return instance;
    }

    // Fields

    private void initializeStatics(SourceClass type) {
        if (!selection.needsInitialization(type))
            return;

        try {
            during(type.code(), () -> {
                for (Field field : type.fields().values()) {
                    if (field.isStatic() && !field.isReady()) {
                        selection.allocate(field.declaration(), 1);
                        if (constantField(field)) {
                            readConstant(field.declaration(), field);
                        } else {
                            field.set(Values.defaultValue(field.type()));
                        }
                    }
                }

                if (!type.isInterface()) {
                    SourceClass parent = classes.superclass(type);
                    if (parent != null) {
                        initializeStatics(parent);
                    }

                    initializeDefaultInterfaces(type, new HashSet<>());
                }

                for (Code initializer : type.staticInitializers()) {
                    selection.charge(initializer);
                    selection.validateSyntax(initializer);
                    Scope scope = scope(type, null);
                    if (initializer.kind().equals("STATIC_INITIALIZER")) {
                        execute(initializer.first("BLOCK"), scope);
                        continue;
                    }

                    Field field = type.fields().get(initializer.name());
                    if (type.constants().contains(field)) {
                        field.set(constant(field));
                    } else if (field.initializer() != null && !constantField(field)) {
                        field.set(assignable(field.initializer(), scope, field.type()));
                    }
                }

                return null;
            });
        } catch (EvaluationException failure) {
            selection.initializationFailed(type);
            if (failure.thrown() != null && !ExceptionValues.matches(failure.thrown(), "java.lang.Error"))
                throw thrown(type.code(), ExceptionValues.initializerFailure(failure.thrown()));

            throw failure;
        }
    }

    private void initializeDefaultInterfaces(SourceClass type, Set<SourceClass> visited) {
        for (String name : type.interfaces()) {
            selection.charge(type.code());
            SourceClass parent = classes.findSource(name);
            if (parent == null || !visited.add(parent))
                continue;

            initializeDefaultInterfaces(parent, visited);
            if (parent.methods().stream().anyMatch(method -> method.code().has("TOKEN_DEFAULT_KEYWORD"))) {
                initializeStatics(parent);
            }
        }
    }

    private boolean constantField(Field field) {
        return field.isStatic() && field.isFinal() && field.initializer() != null
            && (Values.isPrimitive(field.type()) || Values.isString(field.type()))
            && constantExpression(field.initializer());
    }

    private @Nullable Object value(Field field) {
        if (field.isReady())
            return field.value();

        SourceClass owner = field.owner();
        if (owner.constants().contains(field)) {
            field.set(constant(field));
            return field.value();
        }

        field.set(Values.defaultValue(field.type()));
        try {
            if (field.initializer() != null) {
                field.set(assignable(field.initializer(), scope(owner, null), field.type()));
            }

            // Only the blocks that mention the field, as others may need the running game.

            for (Code block : owner.staticBlocks()) {
                if (block.text().contains(field.name()) && finishedBlocks.add(block)) {
                    execute(block.first("BLOCK"), scope(owner, null));
                }
            }
        } catch (RuntimeException exception) {
            field.reset();
            owner.staticBlocks().forEach(finishedBlocks::remove);
            throw exception;
        }

        return field.value();
    }

    /**
     * Reads a field.
     *
     * @param target object that has the field
     * @param name field name
     * @return value
     * @throws IllegalArgumentException if there is no such field
     */
    public @Nullable Object get(Instance target, String name) {
        Field field = classes.findField(target.type(), name);
        if (field == null)
            throw new IllegalArgumentException("%s has no field %s".formatted(target.type(), name));

        return field.isStatic() ? value(field) : target.get(field);
    }

    /**
     * Reads a static field.
     *
     * @param type class that has the field
     * @param name field name
     * @return value
     * @throws IllegalArgumentException if there is no such static field
     */
    public @Nullable Object get(SourceClass type, String name) {
        Field field = classes.findField(type, name);
        if (field == null || !field.isStatic())
            throw new IllegalArgumentException("%s has no static field %s".formatted(type, name));

        return value(field);
    }

    /**
     * Writes a field.
     *
     * @param target object that has the field
     * @param name field name
     * @param value new value, converted to the field's type
     * @throws IllegalArgumentException if there is no such field
     */
    public void set(Instance target, String name, @Nullable Object value) {
        Field field = classes.findField(target.type(), name);
        if (field == null)
            throw new IllegalArgumentException("%s has no field %s".formatted(target.type(), name));

        new FieldPlace(field, field.isStatic() ? null : target).set(Values.convert(value, field.type()));
    }

    private @Nullable Place place(String name, Scope scope) {
        Scope.Variable variable = scope.find(name);
        if (variable != null)
            return variable;

        for (Frame frame = scope.frame(); frame != null; frame = outer(frame)) {
            Field field = classes.findField(frame.type(), name);
            if (field != null && (field.isStatic() || frame.self() instanceof Instance))
                return new FieldPlace(field, field.isStatic() ? null : (Instance) frame.self());

            if (frame.captured() != null)
                return place(name, frame.captured());
        }

        return null;
    }

    private static @Nullable Frame outer(Frame frame) {
        SourceClass type = frame.type().outer();
        if (type == null)
            return null;

        Object self = frame.self() instanceof Instance instance && !frame.type().isStatic() ? instance.outer() : null;
        return scope(type, self).frame();
    }

    private static @Nullable Frame enclosing(Frame frame) {
        return frame.captured() == null ? outer(frame) : frame.captured().frame();
    }

    private Place selectionPlace(Code code, Scope scope) {
        if (code.kind().equals("PARENTHESIZED_EXPRESSION"))
            return selectionPlace(code.nodes().getFirst(), scope);

        if (code.kind().equals("ARRAY_ACCESS_EXPRESSION"))
            return selectionArrayPlace(code, scope);

        boolean qualified = code.kind().equals("FIELD_ACCESS_EXPRESSION");
        if (!qualified && !code.kind().equals("NAME_EXPRESSION"))
            throw problem(code, "This expression is not assignable");

        Symbol symbol = code.symbol();
        String name = qualified ? code.nodes().getLast().name() : code.name();
        Frame frame = scope.frame();
        Object self = frame.self();
        SourceClass owner = frame.type();
        if (qualified) {
            Code receiver = code.nodes().getFirst();
            String type = selectionType(receiver);
            if (receiver.kind().equals("SUPER_EXPRESSION")) {
                owner = classes.superclass(owner);
            } else if (type != null) {
                owner = selectionOwner(code, type);
                self = null;
            } else {
                self = evaluate(receiver, scope);
                if (name.equals("length") && self != null && selection.arrayType(self) != null)
                    return new ReadOnlyValue("int", Array.getLength(self));

                if (self == null && name.equals("length"))
                    throw thrown(code, new NullPointerException("Null array"));

                owner = self instanceof Instance instance ? instance.type() : null;
            }
        } else {
            Scope.Variable variable = scope.find(name);
            if (variable != null)
                return variable;

            if (frame.captured() != null && frame.captured().find(name) != null)
                return frame.captured().find(name);

            if (symbol != null && symbol.kind() == JavaSymbolKind.LOCAL_VARIABLE && constantExpression(code)) {
                Code initializer = symbol.declaration().map(node -> new Code(code.unit(), node))
                    .map(SourceClass::initializer).orElse(null);
                if (initializer != null)
                    return new ReadOnlyValue(code.type(), assignable(initializer, scope, code.type()));
            }
        }

        Field field = symbol != null && symbol.kind() == JavaSymbolKind.FIELD
            ? selectionField(code, symbol)
            : owner == null ? null : classes.findField(owner, name);
        // Record components are also parameter symbols, but share their declaration with the field.
        boolean local = symbol != null && (symbol.kind() == JavaSymbolKind.LOCAL_VARIABLE
            || symbol.kind() == JavaSymbolKind.PARAMETER);
        if (field == null || local && symbol.declaration().orElse(null) != field.declaration().node())
            throw SelectionEvaluation.unknown(code, "No runtime value is available for " + name);

        if (field.isStatic()) {
            if (constantField(field))
                return readConstant(code, field);

            initializeStatics(field.owner());
            return new FieldPlace(field, null);
        }

        if (!qualified) {
            self = receiver(frame, field.owner().name());
        }

        if (self instanceof Instance instance && classes.ancestors(instance.type()).contains(field.owner()))
            return new FieldPlace(field, instance);

        if (self == null && qualified)
            throw thrown(code, new NullPointerException("Cannot read " + name + " on null"));

        throw SelectionEvaluation.unknown(code, "An instance is needed to read " + name);
    }

    private @Nullable Object receiver(Frame start, @Nullable String owner) {
        for (Frame frame = start; frame != null; frame = enclosing(frame)) {
            if (frame.self() instanceof Lambda lambda && (owner == null || classes.isInstance(lambda, owner)))
                return lambda;

            if (frame.self() instanceof Instance instance
                && (owner == null || classes.inherits(instance.type(), owner)))
                return instance;
        }

        return null;
    }

    private ReadOnlyValue readConstant(Code code, Field field) {
        if (!field.isReady()) {
            selection.enterField(code, field, calls.size());
            try {
                field.set(assignable(field.initializer(), scope(field.owner(), null), field.type()));
            } finally {
                selection.leaveField(field);
            }
        }

        return new ReadOnlyValue(field.type(), field.value());
    }

    private Field selectionField(Code code, Symbol symbol) {
        String qualified = symbol.qualifiedName().orElse("");
        int separator = qualified.indexOf('#');
        if (separator < 0)
            throw SelectionEvaluation.unknown(code, "Cannot identify the declaring type of " + symbol.simpleName());

        SourceClass owner = selectionOwner(code, qualified.substring(0, separator));
        Field field = owner.fields().get(symbol.simpleName());
        // Record access binds to a synthetic field while the header declares the component.
        if (field == null || !owner.components().contains(field)
            && !SelectionEvaluation.matches(symbol, field.declaration()))
            throw SelectionEvaluation.unknown(code, "Cannot find the exact declaration of " + symbol.simpleName());

        return field;
    }

    private SourceClass selectionOwner(Code code, String name) {
        if (name.startsWith("java."))
            throw problem(code, "This library member is unavailable");

        activityCheck.run();
        SourceClass owner = classes.findSource(name);
        activityCheck.run();
        if (owner == null || !owner.code().unit().project())
            throw SelectionEvaluation.unknown(code, "No captured project source for " + name);

        return owner;
    }

    private Place place(Code code, Scope scope) {
        if (selection != null)
            return selectionPlace(code, scope);

        return switch (code.kind()) {
            case "PARENTHESIZED_EXPRESSION" -> place(code.nodes().getFirst(), scope);
            case "NAME_EXPRESSION" -> {
                Place place = place(code.name(), scope);
                yield place == null ? importedPlace(code) : place;
            }

            case "ARRAY_ACCESS_EXPRESSION" -> {
                Code target = code.nodes().getFirst();
                Object array = evaluate(target, scope);
                if (array == null)
                    throw new NullPointerException(target.text() + " is null");

                if (!array.getClass().isArray())
                    throw problem(code, target.text() + " isn't an array");

                int index = (int) Values.convert(evaluate(code.nodes().getLast(), scope), "int");
                if (index < 0 || index >= Array.getLength(array))
                    throw new ArrayIndexOutOfBoundsException(index);

                yield new ArrayPlace(array, index);
            }

            case "FIELD_ACCESS_EXPRESSION" -> {
                Code receiver = code.nodes().getFirst();
                String name = code.nodes().getLast().name();
                yield switch (typeOf(receiver, scope)) {
                    case SourceClass source -> {
                        Field field = classes.findField(source, name);
                        if (field == null || !field.isStatic())
                            throw problem(code, "%s has no static field %s".formatted(source.name(), name));

                        yield new FieldPlace(field, null);
                    }

                    case Class<?> host -> hostPlace(code, host, null, name);
                    case null, default -> place(code, evaluate(receiver, scope), name);
                };
            }

            default -> throw problem(code, "This can't be assigned");
        };
    }

    private Place place(Code code, @Nullable Object target, String name) {
        return switch (target) {
            case null -> throw new NullPointerException(code.nodes().getFirst().text() + " is null");

            case Instance instance -> {
                // A subclass may have a field with the same name, so the owner the analyzer found comes first.
                Signature signature = code.memo();
                if (signature == null) {
                    signature = code.remember(Signature.of(code.unit(), code.symbol(), name));
                }

                SourceClass owner = signature.owner() == null ? null : classes.find(signature.owner());
                Field field = classes.findField(owner == null ? instance.type() : owner, name);
                if (field == null)
                    throw problem(code, "%s has no field %s".formatted(instance.type(), name));

                yield new FieldPlace(field, field.isStatic() ? null : instance);
            }

            case Placeholder _ -> new ArrayPlace(new Object[]{placeholder(code.type())}, 0);
            case Object array when array.getClass().isArray() && name.equals("length") ->
                new ArrayPlace(new int[]{Array.getLength(array)}, 0);
            default -> hostPlace(code, target.getClass(), target, name);
        };
    }

    private Place hostPlace(Code code, Class<?> type, @Nullable Object target, String name) {
        java.lang.reflect.Field field = HostClasses.find(type.getName()) == null ? null : HostClasses.field(type, name);
        if (field == null)
            throw problem(code, "%s can't be used here".formatted(code.text()));

        return new HostPlace(field, target);
    }

    private Place importedPlace(Code code) {
        Signature signature = Signature.of(code.unit(), code.symbol(), code.name());
        if (signature.owner() == null)
            throw problem(code, "%s isn't known here".formatted(code.text()));

        Object type = type(signature.owner(), code);
        if (type instanceof Class<?> host)
            return hostPlace(code, host, null, code.name());

        Field field = classes.findField((SourceClass) type, code.name());
        if (field == null || !field.isStatic())
            throw problem(code, "%s isn't known here".formatted(code.text()));

        return new FieldPlace(field, null);
    }

    // Methods

    private void bind(Method method, List<Object> arguments, Scope scope) {
        List<Parameter> parameters = method.parameters();
        int last = parameters.size() - 1;
        if (method.isVarargs()) {
            arguments = packVarargs(method.code(), arguments, last, parameters.get(last).type());
        }

        for (int index = 0; index <= last; index++) {
            Parameter parameter = parameters.get(index);
            Object argument = arguments.get(index);
            scope.declare(parameter.name(), parameter.type(), selection == null
                ? Values.convert(argument, parameter.type())
                : assign(argument, parameter.type(), null));
        }
    }

    private List<Object> packVarargs(Code declaration, List<Object> arguments, int last, String arrayType) {
        Code call = calls.isEmpty() ? declaration : calls.peek();
        if (arguments.size() < last)
            throw problem(call, "Missing arguments before the variable-arity parameter");

        boolean expanded = selection == null
            ? arguments.size() != last + 1 || arguments.get(last) != null && !arguments.get(last).getClass().isArray()
            : selection.expandVarargs(call, arguments, last, arrayType);
        if (!expanded)
            return arguments;

        String component = arrayType.substring(0, arrayType.length() - 2);
        int length = arguments.size() - last;
        Object packed = selection == null
            ? HostClasses.array(component, length, 1)
            : strictArray(call, component, length);
        for (int index = last; index < arguments.size(); index++) {
            Object argument = arguments.get(index);
            Array.set(packed, index - last, selection == null
                ? Values.convert(argument, component)
                : assign(argument, component, null));
        }

        List<Object> fixed = new ArrayList<>(arguments.subList(0, last));
        fixed.add(packed);
        return fixed;
    }

    /**
     * Runs a method.
     *
     * @param method method to run
     * @param self object to run it on, or null for a static method
     * @param arguments argument values
     * @return result, or null when there is none
     */
    public @Nullable Object invoke(Method method, @Nullable Object self, List<Object> arguments) {
        Code body = method.body();
        if (body == null)
            throw problem(method.code(), "%s.%s has no code".formatted(method.owner(), method.name()));

        if (calls.size() > MAXIMUM_DEPTH)
            throw problem(method.code(), "The calls are nested too deeply");

        Scope scope = scope(method.owner(), self);
        bind(method, arguments, scope);
        selves.push(Objects.requireNonNullElse(self, UNKNOWN));
        try {
            Completion completion = execute(body, scope);
            if (selection != null) {
                if ("void".equals(method.returnType()))
                    return null;

                if (completion == null || completion.kind != Exit.RETURN)
                    throw SelectionEvaluation.unknown(body, "The method did not return a value");

                return assign(completion.value, method.returnType(), completion.expression);
            }

            return completion == null ? null : Values.convert(completion.value, method.returnType());
        } finally {
            selves.pop();
        }
    }

    private @Nullable Object during(Code code, Supplier<@Nullable Object> call) {
        if (selection != null) {
            selection.beforeCall(code, calls.size());
        }

        calls.push(code);
        try {
            return call.get();
        } finally {
            calls.pop();
        }
    }

    private @Nullable Object invocation(Code code, Scope scope) {
        Invocation known = code.memo();
        Invocation call = known == null ? code.remember(readInvocation(code)) : known;
        if (selection != null)
            return selectionCall(code, call, scope);

        Code receiver = call.receiver;
        boolean inherited = receiver != null && receiver.kind().equals("SUPER_EXPRESSION");
        Object type = receiver == null || inherited ? null : typeOf(receiver, scope);
        Object target = receiver == null || inherited || type != null ? null : evaluate(receiver, scope);
        List<Object> arguments = arguments(call.arguments, scope);
        return during(code, () -> {
            if (inherited)
                return callInherited(code, receiver, call.signature, scope.frame(), arguments);

            if (receiver == null)
                return callOwn(code, call.signature, scope.frame(), arguments);

            if (type != null)
                return callStatic(code, type, call.signature, arguments);

            if (target == null)
                throw new NullPointerException(receiver.text() + " is null");

            if (target instanceof Placeholder)
                return call.signature.name().equals("isEmpty") ? (Object) true : placeholder(code.type());

            return callValue(target, call.signature, arguments);
        });
    }

    private static @Nullable String selectionType(Code receiver) {
        return switch (receiver.kind()) {
            case "NAME_EXPRESSION", "FIELD_ACCESS_EXPRESSION", "TYPE_REFERENCE" -> typeName(receiver);
            default -> null;
        };
    }

    private @Nullable Object selectionCall(Code code, Invocation call, Scope scope) {
        Signature signature = call.signature;
        String owner = signature.owner();
        Object target;
        boolean inherited = call.receiver != null && call.receiver.kind().equals("SUPER_EXPRESSION");
        if (inherited) {
            target = scope.frame().self();
            if (owner == null) {
                owner = scope.frame().type().superclass();
            }
        } else if (call.receiver == null) {
            target = receiver(scope.frame(), owner);
            if (owner == null) {
                owner = scope.frame().type().name();
            }
        } else {
            String type = selectionType(call.receiver);
            target = type == null ? evaluate(call.receiver, scope) : null;
            if (owner == null) {
                owner = type == null ? call.receiver.type() : type;
            }
        }

        List<Object> arguments = arguments(call.arguments, scope);
        var resolved = new Signature(owner, signature.name(), signature.parameters());
        return during(code, () -> selectionInvoke(code, target, resolved, arguments, inherited));
    }

    private @Nullable Object selectionInvoke(
        Code code,
        @Nullable Object receiver,
        Signature signature,
        List<Object> arguments,
        boolean superCall
    ) {
        String name = signature.name();
        if (receiver instanceof Lambda lambda)
            return selectionLambda(code, lambda, name, arguments);

        if (receiver != null && receiver.getClass() == Object.class && name.equals("equals") && arguments.size() == 1)
            return receiver == arguments.getFirst();

        if (receiver != null && selection.arrayType(receiver) != null && name.equals("clone") && arguments.isEmpty()) {
            String type = selection.arrayType(receiver);
            int length = Array.getLength(receiver);
            Object copy = strictArray(code, type.substring(0, type.length() - 2), length);
            System.arraycopy(receiver, 0, copy, 0, length);
            return copy;
        }

        String owner = signature.owner();
        SourceClass type = owner == null ? null : classes.findSource(owner);
        if (type == null && receiver instanceof Instance instance) {
            type = instance.type();
        }

        if (type != null) {
            Method method = selection.method(code, type, signature, arguments, false);
            if (method != null) {
                if (method.isStatic()) {
                    initializeStatics(method.owner());
                    return invoke(method, null, arguments);
                }

                if (receiver == null) {
                    if (code.kind().equals("METHOD_INVOCATION_EXPRESSION") && code.nodes().size() == 2)
                        throw SelectionEvaluation.unknown(code, "An instance is required to call " + name);

                    throw thrown(code, new NullPointerException("No receiver for " + name));
                }

                if (!(receiver instanceof Instance instance) || !classes.ancestors(instance.type()).contains(type))
                    throw SelectionEvaluation.unknown(code, "Cannot resolve the receiver of " + name);

                if (!superCall) {
                    method = classes.override(method, instance.type());
                }

                selection.validate(method);
                if (method.body() != null)
                    return invoke(method, instance, arguments);
            }

            if (type.isEnum() && receiver == null && (name.equals("values") || name.equals("valueOf"))) {
                initializeStatics(type);
                if (name.equals("values") && arguments.isEmpty()) {
                    Object array = strictArray(code, type.name(), type.constants().size());
                    for (int index = 0; index < type.constants().size(); index++) {
                        selection.charge(code);
                        Array.set(array, index, type.constants().get(index).value());
                    }

                    return array;
                }

                if (name.equals("valueOf") && arguments.size() == 1) {
                    Object key = arguments.getFirst();
                    if (key == null)
                        throw thrown(code, new NullPointerException("Name is null"));

                    Field field = key instanceof String text ? type.fields().get(text) : null;
                    if (field == null || !type.constants().contains(field))
                        throw thrown(code, new IllegalArgumentException("No such constant in " + type.name()));

                    return field.value();
                }
            }
        }

        if (ExceptionValues.isException(receiver))
            return ExceptionValues.call(selection, code, receiver, name, arguments);

        if (receiver instanceof Instance instance)
            return selectionBuiltIn(code, instance, name, arguments);

        if (owner != null && owner.startsWith("java.") || receiver instanceof String || receiver instanceof Number)
            return SelectionEvaluation.libraryCall(code, signature, receiver, arguments);

        throw SelectionEvaluation.unknown(code, "Cannot identify the declaration of " + name);
    }

    private @Nullable Object selectionBuiltIn(Code code, Instance instance, String name, List<Object> arguments) {
        SourceClass type = instance.type();
        if (arguments.isEmpty()) {
            Field field = type.fields().get(name);
            if (field != null && type.components().contains(field))
                return instance.get(field);

            if (instance.constant() != null) {
                if (name.equals("ordinal"))
                    return instance.ordinal();

                if (name.equals("name") || name.equals("toString"))
                    return instance.constant().name();
            }

            if (type.isRecord() && name.equals("toString")) {
                String text = HostClasses.simpleName(type.name()) + "[";
                for (Field component : type.components()) {
                    String prefix = (component == type.components().getFirst() ? "" : ", ") + component.name() + "=";
                    text = (String) combine(code, "+", combine(code, "+", text, prefix), instance.get(component));
                }

                return combine(code, "+", text, "]");
            }

            if (type.isRecord() && name.equals("hashCode")) {
                int hash = 0;
                for (Field component : type.components()) {
                    Object value = instance.get(component);
                    hash = 31 * hash + (value instanceof Instance nested
                        ? (int) selectionObjectCall(code, nested, name, List.of())
                        : Objects.hashCode(value));
                }

                return hash;
            }
        }

        if (arguments.size() == 1) {
            Object other = arguments.getFirst();
            if (name.equals("equals")) {
                if (instance == other)
                    return true;

                if (!type.isRecord() || !(other instanceof Instance record) || record.type() != type)
                    return false;

                for (Field field : type.components()) {
                    selection.charge(code);
                    Object left = instance.get(field);
                    Object right = record.get(field);
                    if (left instanceof Instance nested
                        ? !Boolean.TRUE
                            .equals(selectionObjectCall(code, nested, name, Collections.singletonList(right)))
                        : !Objects.equals(left, right))
                        return false;
                }

                return true;
            }

            if (name.equals("compareTo") && instance.constant() != null && other instanceof Instance constant
                && constant.constant() != null && instance.constant().owner() == constant.constant().owner())
                return instance.ordinal() - constant.ordinal();
        }

        throw problem(code, "Unavailable method " + type.name() + "." + name);
    }

    private @Nullable Object selectionObjectCall(Code code, Instance receiver, String name, List<Object> arguments) {
        var signature = new Signature(receiver.type().name(), name, null);
        return during(code, () -> selectionInvoke(code, receiver, signature, arguments, false));
    }

    private Invocation readInvocation(Code code) {
        Code list = code.first("ARGUMENT_LIST");
        List<Code> nodes = code.nodes();
        int index = list == null ? -1 : nodes.indexOf(list) - 1;
        if (index < 0)
            throw problem(code, "This call isn't finished");

        Symbol symbol = code.symbol() == null ? nodes.get(index).symbol() : code.symbol();
        return new Invocation(index == 0 ? null : nodes.getFirst(), list,
            Signature.of(code.unit(), symbol, nodes.get(index).name()));
    }

    /**
     * Stands in for a value that can't be worked out: a default for primitive types, an empty text for strings.
     */
    private static Object placeholder(@Nullable String type) {
        Object value = Values.defaultValue(type);
        if (value != null)
            return value;

        return "java.lang.String".equals(type) ? "" : new Placeholder(type);
    }

    private List<Object> arguments(@Nullable Code list, Scope scope) {
        if (list == null || list.nodes().isEmpty())
            return List.of();

        Object[] values = new Object[list.nodes().size()];
        for (int index = 0; index < values.length; index++) {
            values[index] = evaluate(list.nodes().get(index), scope);
        }

        return Arrays.asList(values);
    }

    private @Nullable Object callInherited(
        Code code,
        Code receiver,
        Signature signature,
        Frame frame,
        List<Object> arguments
    ) {
        Code qualifier = receiver.nodes().isEmpty() ? null : receiver.nodes().getFirst();
        List<SourceClass> ancestors = classes.ancestors(frame.type());
        ancestors = ancestors.subList(1, ancestors.size());
        if (qualifier != null && typeName(qualifier) != null) {
            SourceClass type = classes.find(typeName(qualifier));
            ancestors = type == null ? List.of() : List.of(type);
        }

        for (SourceClass ancestor : ancestors) {
            List<Method> candidates = ancestor.methods().stream()
                .filter(method -> method.body() != null && method.name().equals(signature.name())).toList();
            Method method = classes.choose(candidates, signature.parameters(), arguments);
            if (method != null)
                return invoke(method, frame.self(), arguments);
        }

        return switch (signature.name()) {
            case "hashCode" -> System.identityHashCode(frame.self());
            case "equals" -> frame.self() == arguments.getFirst();
            case "toString" -> frame.type().name();
            default -> throw problem(code, "The source of %s isn't available".formatted(signature.name()));
        };
    }

    private @Nullable Object callOwn(Code code, Signature signature, Frame start, List<Object> arguments) {
        for (Frame frame = start; frame != null; frame = enclosing(frame)) {
            Method method = classes.findMethod(frame.type(), signature, arguments);
            if (method != null && method.isStatic())
                return invoke(method, null, arguments);

            if (method != null && frame.self() instanceof Instance instance)
                return invoke(classes.override(method, instance.type()), instance, arguments);

            if (method != null && frame.self() != null)
                return callValue(frame.self(), signature, arguments);

            Object result = frame.self() instanceof Instance instance
                ? callBuiltIn(instance, signature, arguments)
                : UNKNOWN;
            if (result == UNKNOWN && frame.type().isEnum()) {
                result = callEnum(frame.type(), signature, arguments);
            }

            if (result != UNKNOWN)
                return result;
        }

        if (signature.owner() == null)
            throw problem(code, "%s isn't known here".formatted(signature.name()));

        return callStatic(code, type(signature.owner(), code), signature, arguments);
    }

    private @Nullable Object callStatic(Code code, Object type, Signature signature, List<Object> arguments) {
        if (type instanceof Class<?> host)
            return callHost(host, null, signature, arguments);

        SourceClass source = (SourceClass) type;
        Method method = classes.findMethod(source, signature, arguments);
        if (method != null && method.isStatic())
            return invoke(method, null, arguments);

        Object result = source.isEnum() ? callEnum(source, signature, arguments) : UNKNOWN;
        if (result == UNKNOWN)
            throw problem(code, "%s has no static method %s".formatted(source.name(), signature.name()));

        return result;
    }

    private Object callEnum(SourceClass type, Signature signature, List<Object> arguments) {
        if (signature.name().equals("values") && arguments.isEmpty())
            return constants(type).toArray();

        if (!signature.name().equals("valueOf") || arguments.size() != 1)
            return UNKNOWN;

        Field field = type.fields().get(String.valueOf(arguments.getFirst()));
        if (field == null)
            throw thrown(type.code(), new IllegalArgumentException("No enum constant " + arguments.getFirst()));

        return value(field);
    }

    private @Nullable Object callHost(
        @Nullable Class<?> owner,
        @Nullable Object target,
        Signature signature,
        List<Object> arguments
    ) {
        try {
            return HostClasses.call(this, owner, target, signature, arguments);
        } catch (InvocationTargetException exception) {
            throw thrown(calls.element(), exception.getCause());
        }
    }

    /**
     * Calls a method of a value.
     *
     * @param target object, lambda or library object
     * @param signature what is known about the method
     * @param arguments argument values
     * @return result, or null when there is none
     */
    public @Nullable Object callValue(Object target, Signature signature, List<Object> arguments) {
        Class<?> host = signature.owner() == null ? null : HostClasses.find(signature.owner());
        return switch (target) {
            case Instance instance -> callInstance(instance, host, signature, arguments);
            case Lambda lambda -> callLambda(lambda, host, signature, arguments);
            case SourceClass type -> switch (signature.name()) {
                case "getSimpleName" -> HostClasses.simpleName(type.name());
                case "getName" -> type.name();
                case "getEnumConstants" -> constants(type).toArray();
                case "isInstance" -> classes.isInstance(arguments.getFirst(), type.name());
                default -> throw new UnsupportedOperationException(signature.name() + " can't be used here");
            };

            case Object array when array.getClass().isArray() && signature.name().equals("clone") -> {
                int length = Array.getLength(array);
                Object copy = Array.newInstance(array.getClass().getComponentType(), length);
                System.arraycopy(array, 0, copy, 0, length);
                yield copy;
            }

            default -> callHost(host, target, signature, arguments);
        };
    }

    private @Nullable Object callInstance(
        Instance instance,
        @Nullable Class<?> host,
        Signature signature,
        List<Object> arguments
    ) {
        SourceClass owner = signature.owner() == null || host != null ? null : classes.find(signature.owner());
        Method method = owner == null ? null : classes.findMethod(owner, signature, arguments);
        method = method == null
            ? classes.findMethod(instance.type(), new Signature(null, signature.name(), signature.parameters()),
                arguments)
            : classes.override(method, instance.type());
        if (method != null && method.body() != null)
            return invoke(method, instance, arguments);

        Object result = callBuiltIn(instance, signature, arguments);
        if (result != UNKNOWN)
            return result;

        if (host != null && host.isInterface())
            return callHost(host, HostClasses.implement(this, host, instance), signature, arguments);

        throw new UnsupportedOperationException("%s has no method %s".formatted(instance.type(), signature.name()));
    }

    private Object callBuiltIn(Instance instance, Signature signature, List<Object> arguments) {
        SourceClass type = instance.type();
        Field constant = instance.constant();
        if (arguments.size() == 1)
            return switch (signature.name()) {
                case "equals" -> instance.equals(arguments.getFirst());
                case "compareTo" -> constant == null ? UNKNOWN : (Object) instance.compareTo(arguments.getFirst());
                default -> UNKNOWN;
            };

        if (!arguments.isEmpty())
            return UNKNOWN;

        Field component = type.isRecord() ? type.fields().get(signature.name()) : null;
        if (component != null && !component.isStatic())
            return instance.get(component);

        return switch (signature.name()) {
            case "name" -> constant == null ? UNKNOWN : constant.name();
            case "ordinal" -> constant == null ? UNKNOWN : (Object) instance.ordinal();
            case "getDeclaringClass" -> constant == null ? UNKNOWN : constant.owner();
            case "getClass" -> type;
            case "hashCode" -> instance.hashCode();
            case "toString" -> instance.toString();
            default -> UNKNOWN;
        };
    }

    private @Nullable Object callLambda(
        Lambda lambda,
        @Nullable Class<?> host,
        Signature signature,
        List<Object> arguments
    ) {
        if (host != null && !hasMethod(host, signature.name(), arguments.size(), Modifier.ABSTRACT))
            return callHost(host, HostClasses.implement(this, host, lambda), signature, arguments);

        SourceClass owner = signature.owner() == null || host != null ? null : classes.find(signature.owner());
        Method method = owner == null ? null : classes.findMethod(owner, signature, arguments);
        if (method == null)
            return lambda.body().run(arguments, null);

        if (method.body() != null)
            return invoke(method, lambda, arguments);

        List<Object> converted = new ArrayList<>(arguments);
        for (int index = 0; index < Math.min(converted.size(), method.parameters().size()); index++) {
            converted.set(index, Values.convert(converted.get(index), method.parameters().get(index).type()));
        }

        return Values.convert(lambda.body().run(converted, null), method.returnType());
    }

    private @Nullable Object selectionLambda(Code code, Lambda lambda, String name, List<Object> arguments) {
        FunctionalMethod method = FunctionalMethod.resolve(code, lambda, classes, selection);
        if (!method.name().equals(name) || method.parameters().size() != arguments.size()) {
            SourceClass type = lambda.targetType() == null ? null : classes.findSource(lambda.targetType());
            if (type != null) {
                var signature = new Signature(type.name(), name, null);
                Method helper = selection.method(code, type, signature, arguments, false);
                if (helper != null && !helper.isStatic() && helper.body() != null)
                    return invoke(helper, lambda, arguments);
            }

            throw problem(code, "Only a source method or the functional method can invoke this lambda");
        }

        List<Object> converted = new ArrayList<>(arguments.size());
        for (int index = 0; index < arguments.size(); index++) {
            selection.charge(code);
            converted.add(assign(arguments.get(index), method.parameters().get(index), code));
        }

        Object value = lambda.body().run(converted, method);
        if (method.result().equals("void"))
            return null;

        return lambda.code().kind().equals("METHOD_REFERENCE_EXPRESSION")
            ? assign(value, method.result(), lambda.code())
            : value;
    }

    private static boolean hasMethod(Class<?> type, String name, int count, int modifier) {
        return Arrays.stream(type.getMethods()).anyMatch(method -> method.getName().equals(name)
            && method.getParameterCount() == count && (method.getModifiers() & modifier) != 0);
    }

    // Types in expressions

    /**
     * Finds the type that code names.
     *
     * @return source class or library class, or null when the code is a value
     */
    private @Nullable Object typeOf(Code code, Scope scope) {
        boolean name = code.kind().equals("NAME_EXPRESSION");
        if (!name && !code.kind().equals("FIELD_ACCESS_EXPRESSION"))
            return code.kind().equals("TYPE_REFERENCE") ? type(typeName(code), code) : null;

        if (code.memo() instanceof NamedType named)
            return type(named.name, code);

        if (name && place(code.name(), scope) != null)
            return null;

        String type = typeName(code);
        if (type == null)
            return null;

        code.remember(new NamedType(type));
        return type(type, code);
    }

    private static @Nullable String typeName(Code code) {
        if (code.kind().equals("TYPE_REFERENCE")) {
            String type = code.type();
            return type == null || !type.contains(".") && !type.contains("[") ? imported(code, type) : type;
        }

        Symbol symbol = code.symbol();
        String qualified = symbol == null ? null : symbol.qualifiedName().orElse(null);
        if (qualified != null && symbol.kind() == JavaSymbolKind.CONSTRUCTOR)
            return qualified.substring(0, qualified.indexOf('#'));

        if (qualified != null && symbol.kind() instanceof JavaSymbolKind kind && TYPES.contains(kind))
            return qualified;

        return symbol == null && code.kind().equals("NAME_EXPRESSION") ? imported(code, null) : null;
    }

    /**
     * Looks a simple name up in the imports, for types the analyzer couldn't find.
     */
    private static @Nullable String imported(Code code, @Nullable String fallback) {
        String text = code.text();
        int arguments = text.indexOf('<');
        String name = arguments < 0 ? text : text.substring(0, arguments);
        for (Code part : new Code(code.unit(), code.unit().model().syntaxTree().root()).nodes()) {
            if (part.kind().equals("IMPORT_DECLARATION") && part.text().endsWith("." + name + ";"))
                return part.text().substring("import".length(), part.text().length() - 1).strip();
        }

        return fallback;
    }

    // Expressions

    private @Nullable Object assignable(Code code, Scope scope, @Nullable String type) {
        if (code.kind().equals("ARRAY_INITIALIZER_EXPRESSION"))
            return array(code, scope, type);

        Object value = evaluate(code, scope);
        if (selection == null)
            return Values.convert(value, type);

        return assign(value, type, code);
    }

    private @Nullable Object assign(@Nullable Object value, @Nullable String type, @Nullable Code code) {
        if (selection != null && Values.isPrimitive(type) && value == null && (code == null
            || Values.unboxed(code.type()) != null && !Values.isPrimitive(code.type())))
            throw thrown(code == null ? calls.peek() : code, new NullPointerException("Cannot unbox null"));

        if (selection != null && !Values.isPrimitive(type)) {
            if (value instanceof Lambda lambda)
                return lambda.withTargetType(type);

            if (type == null || value == null || classes.isInstance(value, type))
                return value;

            throw problem(code == null ? calls.peek() : code, "Cannot assign this value to " + type);
        }

        if (code == null || Values.canAssign(value, type, false))
            return Values.assign(value, type);

        try {
            return Values.assign(value, type, Values.canAssign(value, type, true) && permitsNarrowing(code, type));
        } catch (IllegalArgumentException exception) {
            throw problem(code, exception.getMessage());
        }
    }

    private Object array(Code code, Scope scope, @Nullable String type) {
        if (selection != null && (type == null || !type.endsWith("[]")))
            throw SelectionEvaluation.unknown(code, "Cannot identify the array initializer's element type");

        String component = type != null && type.endsWith("[]")
            ? type.substring(0, type.length() - 2)
            : "java.lang.Object";
        List<Code> elements = code.nodes();
        Object array = selection == null
            ? HostClasses.array(component, elements.size(), 1)
            : strictArray(code, component, elements.size());
        for (int index = 0; index < elements.size(); index++) {
            Array.set(array, index, assignable(elements.get(index), scope, component));
        }

        return array;
    }

    private Object strictArray(Code code, String component, int length) {
        if (length < 0)
            throw thrown(code, new NegativeArraySizeException(Integer.toString(length)));

        int bracket = component.indexOf('[');
        String element = bracket < 0 ? component : component.substring(0, bracket);
        if (component.length() - element.length() >= 255 * 2)
            throw problem(code, "Too many array dimensions");

        if (Values.unboxed(element) == null && !Values.isString(element) && !element.equals("java.lang.Object")
            && !element.equals("java.lang.Number") && !element.startsWith("java.util.function.")
            && !ExceptionValues.supports(classes.exceptionType(element)) && classes.findSource(element) == null)
            throw SelectionEvaluation.unknown(code, "Unknown array component type " + element);

        selection.allocate(code, 1);
        selection.allocate(code, length);
        Object array = switch (component) {
            case "boolean" -> new boolean[length];
            case "byte" -> new byte[length];
            case "char" -> new char[length];
            case "short" -> new short[length];
            case "int" -> new int[length];
            case "long" -> new long[length];
            case "float" -> new float[length];
            case "double" -> new double[length];
            case "java.lang.String" -> new String[length];
            default -> new Object[length];
        };

        selection.recordArray(array, component);
        return array;
    }

    private int arrayIndex(Code code, Scope scope) {
        Object value = evaluate(code, scope);
        String type = code.type();
        String unboxed = Values.unboxed(type);
        boolean intCompatible = unboxed != null && classes.subtype(unboxed, "int");
        if (value == null && intCompatible)
            throw thrown(code, new NullPointerException("The array index or length is null"));

        if (type != null && !intCompatible || !Values.canAssign(value, "int", false))
            throw problem(code, "An array index or length must be convertible to int");

        return (int) Values.convert(value, "int");
    }

    private Place selectionArrayPlace(Code code, Scope scope) {
        if (code.nodes().size() != 2)
            throw SelectionEvaluation.unknown(code, "Expected an array and an index");

        Code source = code.nodes().getFirst();
        String type = source.type();
        if (type != null && !type.endsWith("[]"))
            throw problem(code, "Array access requires an array");

        Object array = evaluate(source, scope);
        int index = arrayIndex(code.nodes().getLast(), scope);
        if (array != null && selection.arrayType(array) == null)
            throw problem(code, "Array access requires an array");

        return new ArrayPlace(array, index, code);
    }

    private @Nullable Object evaluate(Code code, Scope scope) {
        step(code);
        try {
            return expression(code, scope);
        } catch (NullPointerException | ArithmeticException | ClassCastException | IndexOutOfBoundsException
            | NegativeArraySizeException | ArrayStoreException exception) {
            throw thrown(code, exception);
        } catch (IllegalArgumentException | UnsupportedOperationException exception) {
            throw problem(code, Objects.requireNonNullElse(exception.getMessage(), "This can't be evaluated"));
        } catch (StackOverflowError _) {
            if (selection != null)
                throw SelectionEvaluation.limit(code, "Expression is nested too deeply");

            throw problem(code, "The calls are nested too deeply");
        }
    }

    private @Nullable Object expression(Code code, Scope scope) {
        return switch (code.kind()) {
            case "LITERAL_EXPRESSION" -> literal(code, false);
            case "NAME_EXPRESSION", "FIELD_ACCESS_EXPRESSION", "ARRAY_ACCESS_EXPRESSION" -> {
                Object value = place(code, scope).get();
                if (selection != null && value == UNKNOWN)
                    throw SelectionEvaluation.unknown(code, "This variable has not been initialized");

                yield value;
            }

            case "PARENTHESIZED_EXPRESSION" -> evaluate(code.nodes().getFirst(), scope);
            case "THIS_EXPRESSION" -> self(code, scope);
            case "METHOD_INVOCATION_EXPRESSION" -> invocation(code, scope);
            case "CLASS_INSTANCE_CREATION_EXPRESSION" -> creation(code, scope);
            case "ARRAY_CREATION_EXPRESSION" -> arrayCreation(code, scope);
            case "LAMBDA_EXPRESSION" -> lambda(code, scope);
            case "METHOD_REFERENCE_EXPRESSION" -> methodReference(code, scope);
            case "ASSIGNMENT_EXPRESSION" -> assignment(code, scope);
            case "BINARY_EXPRESSION" -> binary(code, scope);
            case "UNARY_EXPRESSION" -> unary(code, scope);
            case "POSTFIX_EXPRESSION" -> change(code.parts().getLast(), code.nodes().getFirst(), scope, false);
            case "CONDITIONAL_EXPRESSION" -> {
                List<Code> nodes = code.nodes();
                Code chosen = nodes.get(test(nodes.getFirst(), scope) ? 1 : 2);
                Object value = evaluate(chosen, scope);
                yield Values.convert(value, operandType(code, scope));
            }

            case "CAST_EXPRESSION" -> {
                Code operand = code.nodes().getLast();
                Object value = evaluate(operand, scope);
                String target = code.nodes().getFirst().type();
                if (selection != null && target != null && !Values.isPrimitive(target)) {
                    if (value instanceof Lambda lambda)
                        yield lambda.withTargetType(target);

                    if (value == null || classes.isInstance(value, target))
                        yield value;

                    throw thrown(code, new ClassCastException("Cannot cast to " + target));
                }

                if (selection != null && !Values.canCast(value, target))
                    throw problem(code, "Invalid cast to " + target);

                yield Values.cast(value, operand.type(), target);
            }

            case "INSTANCEOF_EXPRESSION" ->
                matchesPattern(evaluate(code.nodes().getFirst(), scope), code.nodes().getLast(), scope);
            case "CLASS_LITERAL_EXPRESSION" -> type(typeName(code.nodes().getFirst()), code);
            case "SWITCH_EXPRESSION" -> {
                Completion completion = select(code, scope);
                if (completion == null || completion.kind != Exit.YIELD)
                    throw problem(code, "No case matches");

                if (Values.isNumber(completion.value)) {
                    String type = code.memo();
                    if (type == null) {
                        type = code.remember(switchNumberType(code, scope));
                    }

                    yield Values.convert(completion.value, type);
                }

                yield completion.value;
            }

            default -> throw problem(code, code.kind().contains("ERROR")
                ? "This code isn't finished"
                : "This kind of code isn't supported");
        };
    }

    private @Nullable Object literal(Code code, boolean negated) {
        Constant known = code.memo();
        Constant constant = known == null
            ? code.remember(new Constant(Values.literal(code.parts().getFirst().text(), negated)))
            : known;
        return constant.value instanceof String text
            ? stringConstants.computeIfAbsent(text, key -> key)
            : constant.value;
    }

    private boolean test(Code code, Scope scope) {
        Object value = evaluate(code, scope);
        if (selection != null && value == null && !"java.lang.Boolean".equals(code.type()))
            throw problem(code, "A condition cannot be null");

        if (value == null)
            throw thrown(code, new NullPointerException("Cannot unbox a null Boolean"));

        if (value instanceof Boolean flag)
            return flag;

        throw problem(code, "The condition must be a boolean");
    }

    private @Nullable String operandType(Code code, Scope scope) {
        return switch (code.kind()) {
            case "LITERAL_EXPRESSION" -> code.has("TOKEN_NULL_LITERAL") ? "null" : code.type();
            case "PARENTHESIZED_EXPRESSION" -> operandType(code.nodes().getFirst(), scope);
            case "UNARY_EXPRESSION" -> switch (operator(code)) {
                case "!" -> "boolean";
                case "+", "-", "~" -> switch (Values.unboxed(code.type())) {
                    case "byte", "short", "char" -> "int";
                    case null -> null;
                    case String type -> type;
                };

                default -> code.type();
            };

            case "CONDITIONAL_EXPRESSION" -> {
                String known = code.memo();
                yield known != null
                    ? known
                    : code.remember(commonType(code.nodes().get(1), code.nodes().get(2), scope));
            }

            default -> code.type();
        };
    }

    /**
     * Finds the type that both results of a conditional expression are converted to.
     */
    private @Nullable String commonType(Code first, Code second, Scope scope) {
        String firstType = operandType(first, scope);
        String secondType = operandType(second, scope);
        if (selection != null && (firstType == null || secondType == null))
            throw SelectionEvaluation.unknown(firstType == null ? first : second, "Cannot determine the branch type");

        if (Objects.equals(firstType, secondType))
            return firstType;

        if (Values.isString(firstType) && ("null".equals(secondType) || Values.isString(secondType))
            || Values.isString(secondType) && "null".equals(firstType))
            return "java.lang.String";

        String left = Values.unboxed(firstType);
        String right = Values.unboxed(secondType);
        if (left == null || right == null || left.equals("boolean") != right.equals("boolean")) {
            if (selection != null && !Values.isPrimitive(firstType) && !Values.isPrimitive(secondType))
                return "null".equals(firstType)
                    ? secondType
                    : "null".equals(secondType) ? firstType : "java.lang.Object";

            if (selection != null)
                throw problem(first, "These conditional branches need a reference type");

            return null;
        }

        if (left.equals(right))
            return left;

        if (left.equals("byte") && right.equals("short") || left.equals("short") && right.equals("byte"))
            return "short";

        for (String type : List.of("double", "float", "long")) {
            if (left.equals(type) || right.equals(type))
                return type;
        }

        if ("int".equals(firstType) && fitsConditional(first, right, scope))
            return right;

        if ("int".equals(secondType) && fitsConditional(second, left, scope))
            return left;

        return "int";
    }

    private boolean fitsConditional(Code code, String type, Scope scope) {
        if (!constantExpression(code))
            return false;

        try {
            return Values.fits(evaluate(code, scope), type);
        } catch (EvaluationException exception) {
            if (exception.thrown() instanceof ArithmeticException)
                return false;

            throw exception;
        }
    }

    private boolean constantExpression(Code code) {
        Boolean known = constantExpressions.putIfAbsent(code.node(), false);
        if (known != null)
            return known;

        if (selection != null) {
            selection.charge(code);
        }

        boolean constant = switch (code.kind()) {
            case "LITERAL_EXPRESSION" -> !code.has("TOKEN_NULL_LITERAL");
            case "PARENTHESIZED_EXPRESSION", "BINARY_EXPRESSION", "CONDITIONAL_EXPRESSION" ->
                code.nodes().stream().allMatch(this::constantExpression);
            case "UNARY_EXPRESSION" -> switch (operator(code)) {
                case "+", "-", "!", "~" -> constantExpression(code.nodes().getFirst());
                default -> false;
            };

            case "CAST_EXPRESSION" -> (Values.isPrimitive(code.nodes().getFirst().type())
                || Values.isString(code.nodes().getFirst().type())) && constantExpression(code.nodes().getLast());
            case "NAME_EXPRESSION", "FIELD_ACCESS_EXPRESSION" -> constantVariable(code);
            default -> false;
        };

        constantExpressions.put(code.node(), constant);
        return constant;
    }

    private boolean constantVariable(Code code) {
        Symbol symbol = code.symbol();
        if (symbol == null)
            return false;

        if (selection != null && symbol.kind() == JavaSymbolKind.FIELD) {
            Field field = selectionField(code, symbol);
            return constantField(field);
        }

        if (!Values.isPrimitive(code.type()) && !Values.isString(code.type()))
            return false;

        SyntaxNode declaration = symbol.declaration().orElse(null);
        if (declaration == null || declaration.parent().isEmpty())
            return false;

        var parent = new Code(code.unit(), declaration.parent().get());
        if (!parent.has("TOKEN_FINAL_KEYWORD"))
            return false;

        Code initializer = SourceClass.initializer(new Code(code.unit(), declaration));
        return initializer != null && constantExpression(initializer);
    }

    private Object self(Code code, Scope scope) {
        Frame frame = scope.frame();
        if (!code.nodes().isEmpty()) {
            String name = HostClasses.simpleName(code.nodes().getFirst().text());
            while (frame != null && !HostClasses.simpleName(frame.type().name()).equals(name)) {
                frame = enclosing(frame);
            }
        }

        if (frame == null || frame.self() == null)
            throw problem(code, "There is no object here");

        return frame.self();
    }

    private Object selectionConstruct(Code code, String type, Signature signature, List<Object> arguments) {
        if (type.endsWith("[]") && arguments.size() == 1)
            return strictArray(code, type.substring(0, type.length() - 2),
                (int) Values.assign(arguments.getFirst(), "int"));

        if ("java.lang.Object".equals(type) && arguments.isEmpty()) {
            selection.allocate(code, 1);
            return new Object();
        }

        if (Values.isString(type)) {
            selection.allocate(code, 1);
            if (arguments.isEmpty())
                return new String();

            if (arguments.size() == 1 && arguments.getFirst() instanceof String text)
                return new String(text);

            if (arguments.size() == 1 && arguments.getFirst() == null)
                throw thrown(code, new NullPointerException("Null string"));
        }

        String exception = classes.exceptionType(type);
        if (ExceptionValues.supports(exception)) {
            selection.allocate(code, 1);
            return ExceptionValues.create(selection, code, exception, arguments);
        }

        SourceClass source = selectionOwner(code, type);
        if (source.isInterface() || source.isEnum() || source.code().has("TOKEN_ABSTRACT_KEYWORD"))
            throw problem(code, "Cannot construct " + type);

        return create(source, signature, arguments, null, null);
    }

    private Object creation(Code code, Scope scope) {
        if (selection != null) {
            Code reference = code.first("TYPE_REFERENCE");
            String name = reference == null ? null : typeName(reference);
            if (name == null)
                throw SelectionEvaluation.unknown(code, "Cannot resolve the constructed class");

            Code first = code.nodes().getFirst();
            Object explicit = first == reference ? null : evaluate(first, scope);
            Signature signature = Signature.of(code.unit(), code.symbol(), "<init>");
            Code body = code.first("ANONYMOUS_CLASS_BODY");
            SourceClass source = classes.findSource(name);
            if (source != null) {
                initializeStatics(source);
            }

            List<Object> arguments = arguments(code.first("ARGUMENT_LIST"), scope);
            return during(code, () -> {
                if (body != null && source != null) {
                    var anonymous = new SourceClass(name + ".anonymous", body, scope.frame().type(), name);
                    return create(anonymous, signature, arguments, scope.frame().self(), scope);
                }

                if (source != null && !source.isStatic()) {
                    Object enclosing = first == reference ? surrounding(source, scope.frame()) : explicit;
                    if (enclosing == null)
                        throw SelectionEvaluation.unknown(code, "Missing enclosing instance of " + name);

                    return create(source, signature, arguments, enclosing, null);
                }

                return selectionConstruct(code, name, signature, arguments);
            });
        }

        Creation known = code.memo();
        Creation creation = known == null ? code.remember(readCreation(code, scope)) : known;
        List<Object> arguments = arguments(creation.arguments, scope);
        return during(code, () -> {
            if (creation.type instanceof Class<?> host)
                return createHost(code, host, creation.signature, arguments);

            SourceClass type = (SourceClass) creation.type;
            Code first = code.nodes().getFirst();
            Object outer = first.kind().equals("TYPE_REFERENCE")
                ? surrounding(type, scope.frame())
                : evaluate(first, scope);
            return create(type, creation.signature, arguments, outer, type.isAnonymous() ? scope : null);
        });
    }

    private Creation readCreation(Code code, Scope scope) {
        Code reference = code.first("TYPE_REFERENCE");
        Code body = code.first("ANONYMOUS_CLASS_BODY");
        Object type = type(reference == null ? null : typeName(reference), code);
        if (body != null) {
            String name = type instanceof SourceClass source ? source.name() : ((Class<?>) type).getCanonicalName();
            type = new SourceClass(name + ".anonymous", body, scope.frame().type(), name);
        }

        return new Creation(type, Signature.of(code.unit(), code.symbol(), "<init>"), code.first("ARGUMENT_LIST"));
    }

    private Object createHost(Code code, Class<?> type, Signature signature, List<Object> arguments) {
        try {
            return HostClasses.create(this, type, signature, arguments);
        } catch (InvocationTargetException exception) {
            throw thrown(code, exception.getCause());
        }
    }

    private @Nullable Object surrounding(SourceClass type, Frame start) {
        if (type.isStatic())
            return null;

        Frame frame = start;
        while (!type.isAnonymous() && frame != null && !classes.ancestors(frame.type()).contains(type.outer())) {
            frame = enclosing(frame);
        }

        return frame == null ? null : frame.self();
    }

    private Object arrayCreation(Code code, Scope scope) {
        Code initializer = code.first("ARRAY_INITIALIZER_EXPRESSION");
        if (initializer != null) {
            if (selection != null && code.has("TOKEN_OPEN_BRACKET"))
                throw problem(code, "An array initializer cannot specify a length");

            return array(initializer, scope, code.type());
        }

        if (selection != null) {
            String type = code.type();
            if (type == null || !type.endsWith("[]"))
                throw SelectionEvaluation.unknown(code, "Cannot identify the array type");

            List<Integer> sizes = new ArrayList<>();
            boolean omitted = code.nodes().getFirst().has("ARRAY_DIMENSION");
            List<Code> parts = code.parts();
            for (int i = 0; i + 1 < parts.size(); i++) {
                if (!parts.get(i).kind().equals("TOKEN_OPEN_BRACKET"))
                    continue;

                Code size = parts.get(i + 1);
                if (size.kind().equals("TOKEN_CLOSE_BRACKET")) {
                    omitted = true;
                    continue;
                }

                if (omitted)
                    throw problem(code, "A dimension with a length cannot follow an empty dimension");

                sizes.add(arrayIndex(size, scope));
            }

            if (sizes.isEmpty() || sizes.size() > 255 || !type.endsWith("[]".repeat(sizes.size())))
                throw problem(code, "Invalid array dimensions");

            // All dimensions are evaluated before testing any length, even for an empty outer array.
            for (int size : sizes) {
                if (size < 0)
                    throw thrown(code, new NegativeArraySizeException(Integer.toString(size)));
            }

            return strictDimensions(code, type, sizes, 0);
        }

        String type = Objects.requireNonNullElse(code.nodes().getFirst().type(), "java.lang.Object");
        List<Integer> sizes = code.nodes().stream().skip(1).filter(node -> !node.kind().equals("ARRAY_DIMENSION"))
            .map(node -> (Integer) Values.convert(evaluate(node, scope), "int")).toList();
        int brackets = (int) code.parts().stream().filter(part -> part.kind().equals("ARRAY_DIMENSION")
            || part.kind().equals("TOKEN_OPEN_BRACKET")).count();
        return array(type + "[]".repeat(brackets - 1), sizes, 1);
    }

    private Object strictDimensions(Code code, String type, List<Integer> sizes, int dimension) {
        String component = type.substring(0, type.length() - 2);
        int size = sizes.get(dimension);
        Object array = strictArray(code, component, size);
        if (dimension + 1 < sizes.size()) {
            for (int index = 0; index < size; index++) {
                Array.set(array, index, strictDimensions(code, component, sizes, dimension + 1));
            }
        }

        return array;
    }

    private static Object array(String component, List<Integer> sizes, long count) {
        Object array = HostClasses.array(component, sizes.getFirst(), count);
        if (sizes.size() > 1) {
            for (int index = 0; index < sizes.getFirst(); index++) {
                Array.set(array, index, array(component.substring(0, component.length() - 2),
                    sizes.subList(1, sizes.size()), count * sizes.getFirst()));
            }
        }

        return array;
    }

    private Lambda lambda(Code code, Scope scope) {
        LambdaParts known = code.memo();
        LambdaParts parts = known == null ? code.remember(readLambda(code)) : known;
        Scope captured = selection == null ? scope : captureLocals(code, scope, parts.captures);
        return new Lambda(code, (arguments, method) -> {
            if (arguments.size() != parts.parameters.size())
                throw problem(code, "This lambda gets %d arguments".formatted(arguments.size()));

            Scope inner = captured.inner();
            for (int index = 0; index < arguments.size(); index++) {
                Parameter parameter = parts.parameters.get(index);
                String type = parameter.type();
                if (method != null) {
                    String expected = method.parameters().get(index);
                    if (type == null || type.equals("var")) {
                        type = expected;
                    } else if (!type.equals(expected) && (Values.isPrimitive(type) || Values.isPrimitive(expected)))
                        throw problem(code, "Lambda parameter " + parameter.name() + " must be " + expected);

                }

                Object argument = arguments.get(index);
                inner.declare(parameter.name(), type,
                    method == null ? Values.convert(argument, type) : assign(argument, type, code));
            }

            if (!parts.body.kind().equals("BLOCK")) {
                Object value = evaluate(parts.body, inner);
                return method == null || method.result().equals("void")
                    ? value
                    : assign(value, method.result(), parts.body);
            }

            Completion completion = execute(parts.body, inner);
            if (method != null && !method.result().equals("void")) {
                if (completion == null || completion.kind != Exit.RETURN || completion.expression == null)
                    throw SelectionEvaluation.unknown(parts.body, "The lambda did not return a value");

                return assign(completion.value, method.result(), completion.expression);
            }

            return completion == null ? null : completion.value;
        }, selection == null ? null : Lambda.enclosingType(code));
    }

    private LambdaParts readLambda(Code code) {
        Code list = code.first("LAMBDA_PARAMETERS");
        Code body = code.first("LAMBDA_BODY");
        if (list == null || body == null || body.nodes().isEmpty())
            throw problem(code, "This lambda isn't finished");

        if (selection != null) {
            selection.allocate(code, list.nodes().size());
        }

        List<Parameter> parameters = list.nodes().stream()
            .map(parameter -> new Parameter(parameter.name(), SourceClass.typeOf(parameter))).toList();
        return new LambdaParts(parameters, body.nodes().getFirst(),
            selection == null ? Set.of() : capturedNames(code, body));
    }

    private Scope captureLocals(Code code, Scope scope, Set<String> names) {
        selection.allocate(code, names.size() + 1);
        Frame frame = scope.frame();
        var captured = new Scope(frame.type(), frame.self(), frame.captured());
        for (String name : names) {
            selection.charge(code);
            Scope.Variable local = scope.find(name);
            if (local != null) {
                captured.declare(name, local.type(), local.get());
            }
        }

        return captured;
    }

    private Set<String> capturedNames(Code lambda, Code body) {
        Set<String> names = new HashSet<>();
        Deque<Code> pending = new ArrayDeque<>();
        pending.push(body);
        while (!pending.isEmpty()) {
            Code part = pending.pop();
            selection.charge(part);
            pending.addAll(part.nodes());
            if (part.kind().equals("NAME_EXPRESSION")) {
                if (isCaptured(part, lambda)) {
                    names.add(part.name());
                }

                continue;
            }

            if (!part.kind().equals("ASSIGNMENT_EXPRESSION") && !part.kind().equals("POSTFIX_EXPRESSION")
                && !(part.kind().equals("UNARY_EXPRESSION") && Set.of("++", "--").contains(operator(part))))
                continue;

            Code target = part.nodes().getFirst();
            while (target.kind().equals("PARENTHESIZED_EXPRESSION")) {
                target = target.nodes().getFirst();
            }

            if (isCaptured(target, lambda))
                throw problem(target, "A lambda cannot assign to a captured variable");
        }

        return names;
    }

    private static boolean isCaptured(Code reference, Code lambda) {
        Symbol symbol = reference.symbol();
        return symbol != null
            && (symbol.kind() == JavaSymbolKind.LOCAL_VARIABLE || symbol.kind() == JavaSymbolKind.PARAMETER)
            && symbol.declaration().map(node -> node.start() < lambda.node().start()).orElse(true);
    }

    private Lambda methodReference(Code code, Scope scope) {
        Code receiver = code.nodes().getFirst();
        Signature signature = Signature.of(code.unit(), code.symbol(), code.parts().getLast().text());
        if (selection != null)
            return selectionReference(code, scope, receiver, signature);

        if (receiver.kind().equals("SUPER_EXPRESSION"))
            return new Lambda(code, (arguments, _) -> during(code,
                () -> callInherited(code, receiver, signature, scope.frame(), arguments)));

        boolean isValue = !receiver.kind().equals("TYPE_REFERENCE") && (receiver.kind().equals("NAME_EXPRESSION")
            ? place(receiver.name(), scope) != null
            : typeName(receiver) == null);
        if (isValue) {
            Object target = evaluate(receiver, scope);
            if (target == null)
                throw new NullPointerException(receiver.text() + " is null");

            return new Lambda(code, (arguments, _) -> during(code, () -> callValue(target, signature, arguments)));
        }

        // The type is looked up when the reference runs, as many only name code of the running game.

        return new Lambda(code, (arguments, _) -> {
            step(code);
            return during(code, () -> callReference(code, receiver, signature, arguments));
        });
    }

    private Lambda selectionReference(Code code, Scope scope, Code receiver, Signature signature) {
        selection.allocate(code, 1);
        boolean inherited = receiver.kind().equals("SUPER_EXPRESSION");
        String type = switch (receiver.kind()) {
            case "TYPE_REFERENCE", "NAME_EXPRESSION", "FIELD_ACCESS_EXPRESSION" -> typeName(receiver);
            default -> null;
        };

        String owner = signature.owner();
        if (owner == null) {
            owner = inherited ? scope.frame().type().superclass() : type == null ? receiver.type() : type;
        }

        if (signature.name().equals("new")) {
            if (type == null)
                throw SelectionEvaluation.unknown(code, "Cannot resolve the referenced constructor");

            return new Lambda(code, (arguments, method) -> during(code, () -> selectionConstruct(code, type,
                new Signature(type, "new", method.parameters()), arguments)), Lambda.enclosingType(code));
        }

        // Java evaluates the bound receiver once, even if the reference is never invoked.

        Object target = type != null ? null : inherited ? scope.frame().self() : evaluate(receiver, scope);
        if (type == null && target == null)
            throw thrown(code, new NullPointerException("The method reference receiver is null"));

        var reference = new Signature(owner, signature.name(), signature.parameters());
        return new Lambda(code, (arguments, method) -> {
            if (type != null && unboundReference(code, reference, arguments.size())) {
                if (arguments.isEmpty() || arguments.getFirst() == null)
                    throw thrown(code, new NullPointerException("The method reference receiver is null"));

                var invocation = new Signature(reference.owner(), reference.name(),
                    method.parameters().subList(1, arguments.size()));
                return during(code, () -> selectionInvoke(code, arguments.getFirst(), invocation,
                    arguments.subList(1, arguments.size()), false));
            }

            var invocation = new Signature(reference.owner(), reference.name(), method.parameters());
            return during(code, () -> selectionInvoke(code, target, invocation, arguments, inherited));
        }, Lambda.enclosingType(code));
    }

    private boolean unboundReference(Code code, Signature signature, int arity) {
        String owner = signature.owner();
        if (owner == null)
            throw SelectionEvaluation.unknown(code, "Cannot resolve the method reference");

        if (owner.startsWith("java.")) {
            if (signature.parameters() == null)
                throw SelectionEvaluation.unknown(code, "Cannot resolve the library method reference");

            return signature.parameters().size() + 1 == arity;
        }

        SourceClass type = classes.findSource(owner);
        if (type == null)
            throw SelectionEvaluation.unknown(code, "Cannot resolve the referenced type " + owner);

        if (type.isRecord() && arity == 1 && type.components().contains(type.fields().get(signature.name())))
            return true;

        Boolean unbound = null;
        for (SourceClass source : classes.ancestors(type)) {
            for (Method method : source.methods()) {
                selection.charge(code);
                int count = arity - (method.isStatic() ? 0 : 1);
                if (!method.name().equals(signature.name()) || (method.isVarargs()
                    ? count < method.parameters().size() - 1
                    : count != method.parameters().size()))
                    continue;

                boolean needsReceiver = !method.isStatic();
                if (unbound != null && unbound != needsReceiver)
                    throw SelectionEvaluation.unknown(code, "The method reference is ambiguous");

                unbound = needsReceiver;
            }
        }

        if (unbound == null)
            throw SelectionEvaluation.unknown(code, "Cannot resolve the referenced method " + signature.name());

        return unbound;
    }

    private @Nullable Object callReference(
        Code code,
        Code receiver,
        Signature signature,
        List<Object> arguments
    ) {
        String name = typeName(receiver);
        if (signature.name().equals("new")) {
            if (name != null && name.endsWith("[]"))
                return HostClasses.array(name.substring(0, name.length() - 2),
                    (int) Values.convert(arguments.getFirst(), "int"), 1);

            return type(name, code) instanceof SourceClass source
                ? create(source, signature, arguments, null, null)
                : createHost(code, (Class<?>) type(name, code), signature, arguments);
        }

        Object type = type(name, code);
        String owner;
        if (type instanceof SourceClass source) {
            Method method = classes.findMethod(source, signature, arguments);
            if (method != null && method.isStatic())
                return invoke(method, null, arguments);

            owner = source.name();
        } else {
            Class<?> host = (Class<?>) type;
            if (hasMethod(host, signature.name(), arguments.size(), Modifier.STATIC))
                return callHost(host, null, signature, arguments);

            owner = host.getName();
        }

        if (arguments.isEmpty() || arguments.getFirst() == null)
            throw problem(code, "There is no object to call %s on".formatted(signature.name()));

        return callValue(arguments.getFirst(), new Signature(owner, signature.name(), signature.parameters()),
            arguments.subList(1, arguments.size()));
    }

    private static String operator(Code code) {
        var operator = new StringBuilder();
        code.parts().stream().filter(Code::isToken).map(Code::text).forEach(operator::append);
        return operator.toString();
    }

    private Place writable(Code operand, Scope scope) {
        if (selection == null)
            return place(operand, scope);

        while (operand.kind().equals("PARENTHESIZED_EXPRESSION")) {
            operand = operand.nodes().getFirst();
        }

        Place target = selectionPlace(operand, scope);
        if (target instanceof ArrayPlace)
            return target;

        if (target instanceof FieldPlace member) {
            if (member.field.isFinal() && !blankFinal(member, operand, scope))
                throw problem(operand, "Cannot assign a final field");

            return target;
        }

        if (!(target instanceof Scope.Variable))
            throw problem(operand, "This value is read-only");

        SyntaxNode declaration = SelectionEvaluation.binding(operand).declaration().orElse(null);
        if (declaration == null)
            throw SelectionEvaluation.unknown(operand, "Cannot identify the assignment target");

        if (declaration.kind().id().equals("JAVA_VARIABLE_DECLARATOR")) {
            declaration = declaration.parent().orElseThrow();
        }

        if (target.get() != UNKNOWN && new Code(operand.unit(), declaration).has("TOKEN_FINAL_KEYWORD"))
            throw problem(operand, "Cannot assign a final variable");

        return target;
    }

    private static boolean blankFinal(FieldPlace member, Code operand, Scope scope) {
        if (member.field.initializer() != null || scope.frame().type() != member.field.owner()
            || member.instance != null && scope.frame().self() != member.instance)
            return false;

        for (SyntaxNode node = operand.node(); node != null; node = node.parent().orElse(null)) {
            switch (new Code(operand.unit(), node).kind()) {
                case "CONSTRUCTOR_DECLARATION", "INSTANCE_INITIALIZER" -> {
                    return member.instance != null;
                }

                case "STATIC_INITIALIZER" -> {
                    return member.instance == null;
                }

                case "METHOD_DECLARATION", "LAMBDA_EXPRESSION" -> {
                    return false;
                }
            }
        }

        return false;
    }

    private @Nullable Object assignment(Code code, Scope scope) {
        String operator = operator(code);
        Place place = writable(code.nodes().getFirst(), scope);
        Code right = code.nodes().getLast();
        Object value;
        if (operator.equals("=")) {
            value = assignable(right, scope, place.type());
        } else {
            Object old = place.get();
            value = operation(code, operator.substring(0, operator.length() - 1), old, place.type(), scope);
            value = Values.convert(value, resultType(place, old));
        }

        place.set(value);
        return value;
    }

    private static @Nullable String resultType(Place place, @Nullable Object old) {
        if (place.type() != null && Values.isPrimitive(place.type()))
            return place.type();

        return switch (old) {
            case Byte _ -> "byte";
            case Short _ -> "short";
            case Character _ -> "char";
            case Float _ -> "float";
            case Integer _ -> "int";
            case Double _ -> "double";
            case Long _ -> "long";
            case null, default -> null;
        };
    }

    private @Nullable Object selectionText(Code code, @Nullable Object value) {
        if (value instanceof Instance instance)
            return selectionObjectCall(code, instance, "toString", List.of());

        if (value instanceof Lambda || selection.arrayType(value) != null
            || value != null && value.getClass() == Object.class)
            throw problem(code, "Object identity strings are unavailable");

        return value;
    }

    private Object combine(Code code, String operator, @Nullable Object left, @Nullable Object right) {
        if (selection != null && operator.equals("+") && (left instanceof String || right instanceof String)) {
            left = selectionText(code, left);
            right = selectionText(code, right);
            selection.beforeCombine(operator, left, right);
        }

        Object result = Values.apply(operator, left, right);
        if (result instanceof String text && text.length() > MAXIMUM_TEXT)
            throw new UnsupportedOperationException("This would use too much memory");

        return result;
    }

    private Object binary(Code code, Scope scope) {
        String known = code.memo();
        String operator = known == null ? code.remember(operator(code)) : known;
        Code left = code.nodes().getFirst();
        Code right = code.nodes().getLast();
        return switch (operator) {
            case "&&" -> test(left, scope) && test(right, scope);
            case "||" -> test(left, scope) || test(right, scope);
            default -> {
                Object result = operation(code, operator, evaluate(left, scope), operandType(left, scope), scope);
                if (result instanceof String text && constantExpression(code))
                    yield stringConstants.computeIfAbsent(text, key -> key);

                yield result;
            }
        };
    }

    private Object operation(
        Code code,
        String operator,
        @Nullable Object left,
        @Nullable String leftType,
        Scope scope
    ) {
        Code right = code.nodes().getLast();
        String rightType = operandType(right, scope);
        if ((operator.equals("==") || operator.equals("!=")) && leftType != null && rightType != null
            && !Values.isPrimitive(leftType) && !Values.isPrimitive(rightType)) {
            Object other = evaluate(right, scope);
            return operator.equals("==") ? left == other : left != other;
        }

        if (operator.equals("+")
            && (left instanceof String || Values.isString(leftType) || Values.isString(rightType))) {
            Object other = evaluate(right, scope);
            return combine(right, operator, left == null ? "null" : left, other == null ? "null" : other);
        }

        Object first = unbox(code.nodes().getFirst(), left, leftType);
        Object second = unbox(right, evaluate(right, scope), rightType);
        return combine(right, operator, first, second);
    }

    private Object unbox(Code operand, @Nullable Object value, @Nullable String type) {
        if (value != null)
            return value;

        if (selection != null && Values.unboxed(type) == null)
            throw problem(operand, "A primitive operator cannot be applied to null");

        throw thrown(operand, new NullPointerException("Cannot unbox a null value"));
    }

    private Object unary(Code code, Scope scope) {
        Code operator = code.parts().getFirst();
        Code operand = code.nodes().getFirst();
        if (operator.text().equals("++") || operator.text().equals("--"))
            return change(operator, operand, scope, true);

        Object value;
        if (operator.text().equals("-") && operand.kind().equals("LITERAL_EXPRESSION")) {
            step(operand);
            value = literal(operand, true);
        } else {
            value = evaluate(operand, scope);
        }

        return Values.apply(operator.text(), unbox(operand, value, operand.type()));
    }

    private Object change(Code operator, Code operand, Scope scope, boolean before) {
        Place place = writable(operand, scope);
        Object old = unbox(operand, place.get(), place.type());
        if (selection != null && !Values.isNumber(old))
            throw problem(operand, "Increment and decrement require a number");

        Object value = Values.convert(Values.apply(operator.text().substring(0, 1), old, 1), resultType(place, old));
        place.set(value);
        return before ? value : old;
    }

    private boolean matchesPattern(@Nullable Object value, Code pattern, Scope scope) {
        return matchesPattern(value, pattern, scope, null);
    }

    private boolean matchesPattern(@Nullable Object value, Code pattern, Scope scope, @Nullable String componentType) {
        if (selection != null) {
            selection.charge(pattern);
        }

        Code reference = pattern.kind().equals("TYPE_REFERENCE") ? pattern : pattern.first("TYPE_REFERENCE");
        if (reference == null && pattern.has("TOKEN_UNDERSCORE_KEYWORD"))
            return true;

        if (reference == null)
            throw problem(pattern, "This pattern isn't supported");

        String type = reference.has("TOKEN_VAR_KEYWORD") ? componentType : typeName(reference);
        if (type == null)
            throw SelectionEvaluation.unknown(reference, "Cannot determine the pattern type");

        boolean component = componentType != null && (type.equals(componentType) || type.equals("java.lang.Object"));
        if (!component && !ExceptionValues.matches(value, type) && !classes.isInstance(value, type))
            return false;

        if (pattern.has("TOKEN_OPEN_PAREN")) {
            if (!(value instanceof Instance instance) || !instance.type().isRecord())
                return false;

            List<Field> components = instance.type().components();
            List<Code> patterns = pattern.nodes().stream().filter(node -> node.kind().equals("PATTERN")).toList();
            if (patterns.size() != components.size())
                throw problem(pattern, "The record pattern does not match the number of components");

            for (int index = 0; index < components.size(); index++) {
                Field field = components.get(index);
                Object componentValue = patternComponent(patterns.get(index), instance, field);
                if (!matchesPattern(componentValue, patterns.get(index), scope, field.type()))
                    return false;
            }
        } else if (pattern != reference && !pattern.name().isEmpty() && !pattern.has("TOKEN_UNDERSCORE_KEYWORD")) {
            scope.declare(pattern.name(), type, value);
        }

        return true;
    }

    private @Nullable Object patternComponent(Code pattern, Instance instance, Field field) {
        try {
            if (selection != null) {
                var signature = new Signature(instance.type().name(), field.name(), List.of());
                return during(pattern, () -> selectionInvoke(pattern, instance, signature, List.of(), false));
            }

            Method accessor = classes.findMethod(instance.type(), field.name(), 0);
            return accessor == null
                ? instance.get(field)
                : during(pattern, () -> invoke(accessor, instance, List.of()));
        } catch (EvaluationException exception) {
            Object cause = exception.thrown();
            if (cause == null)
                throw exception;

            if (selection == null) {
                if (cause instanceof Throwable throwable)
                    throw thrown(pattern, new MatchException(throwable.toString(), throwable));

                throw exception;
            }

            String message = ExceptionValues.describe(selection, cause);
            throw thrown(pattern, ExceptionValues.create(selection, pattern, "java.lang.MatchException",
                List.of(message, cause)));
        }
    }

    // Statements

    private @Nullable Completion execute(Code code, Scope scope) {
        step(code);
        return switch (code.kind()) {
            case "BLOCK" -> {
                Scope inner = scope.inner();
                for (Code statement : code.nodes()) {
                    Completion completion = execute(statement, inner);
                    if (completion != null)
                        yield completion;
                }

                yield null;
            }

            case "EXPRESSION_STATEMENT" -> {
                evaluate(code.nodes().getFirst(), scope);
                yield null;
            }

            case "LOCAL_VARIABLE_DECLARATION_STATEMENT" -> {
                declare(code, scope);
                yield null;
            }

            case "RETURN_STATEMENT" -> {
                Code expression = code.nodes().isEmpty() ? null : code.nodes().getFirst();
                yield new Completion(Exit.RETURN, expression == null ? null : evaluate(expression, scope), "",
                    expression);
            }

            case "YIELD_STATEMENT" -> new Completion(Exit.YIELD, evaluate(code.nodes().getFirst(), scope), "");
            case "BREAK_STATEMENT" -> new Completion(Exit.BREAK, null, code.name());
            case "CONTINUE_STATEMENT" -> new Completion(Exit.CONTINUE, null, code.name());
            case "IF_STATEMENT" -> {
                List<Code> nodes = code.nodes();
                if (test(nodes.getFirst(), scope))
                    yield execute(nodes.get(1), scope);

                yield nodes.size() > 2 ? execute(nodes.get(2), scope) : null;
            }

            case "FOR_STATEMENT", "WHILE_STATEMENT", "DO_WHILE_STATEMENT" -> loop(code, scope, "");
            case "LABELED_STATEMENT" -> {
                Code body = code.nodes().getLast();
                Completion completion = body.kind().contains("FOR_") || body.kind().contains("WHILE_")
                    ? loop(body, scope, code.name())
                    : execute(body, scope);
                yield completion != null && completion.ends(code.name()) ? null : completion;
            }

            case "SWITCH_STATEMENT" -> {
                Completion completion = select(code, scope);
                yield completion != null && completion.ends("") ? null : completion;
            }

            case "THROW_STATEMENT" -> {
                Object value = evaluate(code.nodes().getFirst(), scope);
                if (selection != null && value != null && !ExceptionValues.isException(value))
                    throw problem(code, "Only an exception or error can be thrown");

                throw thrown(code, value == null ? new NullPointerException() : value);
            }

            case "TRY_STATEMENT" -> attempt(code, scope);
            case "SYNCHRONIZED_STATEMENT" -> execute(code.nodes().getLast(), scope);
            case "EMPTY_STATEMENT", "ASSERT_STATEMENT" -> null;
            case "CLASS_DECLARATION", "INTERFACE_DECLARATION", "ENUM_DECLARATION", "RECORD_DECLARATION" -> {
                classes.load(code, scope.frame().type());
                yield null;
            }

            default -> throw problem(code, code.kind().contains("ERROR")
                ? "This code isn't finished"
                : "This kind of code isn't supported");
        };
    }

    private void declare(Code code, Scope scope) {
        Code reference = code.first("TYPE_REFERENCE");
        String type = SourceClass.declaredType(reference);
        for (Code declarator : code.nodes()) {
            if (declarator.kind().equals("VARIABLE_DECLARATOR")) {
                String variable = SourceClass.dimensions(type, declarator);
                Code initializer = SourceClass.initializer(declarator);
                if (selection != null) {
                    step(declarator);
                    if (initializer == null) {
                        scope.declare(declarator.name(), variable, UNKNOWN);
                        continue;
                    }

                    if (code.has("TOKEN_VAR_KEYWORD") || reference != null && reference.text().equals("var")) {
                        variable = initializer.type();
                    }
                }

                scope.declare(declarator.name(), variable, initializer == null
                    ? Values.defaultValue(variable)
                    : assignable(initializer, scope, variable));
            }
        }
    }

    private @Nullable Completion loop(Code code, Scope outer, String label) {
        Scope scope = outer.inner();
        Code first = code.nodes().getFirst();
        Code last = code.nodes().getLast();
        return switch (first.kind()) {
            case "ENHANCED_FOR_STATEMENT" -> iterate(first, last, scope, label);
            case "BASIC_FOR_STATEMENT" -> {
                List<List<Code>> sections = sections(first);
                for (Code start : sections.getFirst()) {
                    if (start.kind().endsWith("STATEMENT")) {
                        execute(start, scope);
                    } else {
                        evaluate(start, scope);
                    }
                }

                Code condition = sections.get(1).isEmpty() ? null : sections.get(1).getFirst();
                yield repeat(condition, last, sections.get(2), scope, label);
            }

            default -> {
                if (!code.kind().equals("DO_WHILE_STATEMENT"))
                    yield repeat(first, last, List.of(), scope, label);

                Completion completion = execute(first, scope);
                if (completion != null && !completion.repeats(label))
                    yield completion.ends(label) ? null : completion;

                yield repeat(last, first, List.of(), scope, label);
            }
        };
    }

    private @Nullable Completion repeat(
        @Nullable Code condition,
        Code body,
        List<Code> updates,
        Scope scope,
        String label
    ) {
        while (condition == null || test(condition, scope)) {
            Completion completion = execute(body, scope);
            if (completion != null && !completion.repeats(label))
                return completion.ends(label) ? null : completion;

            for (Code update : updates) {
                evaluate(update, scope);
            }
        }

        return null;
    }

    /**
     * Splits the head of a loop at its semicolons. A declaration includes its own.
     */
    private static List<List<Code>> sections(Code head) {
        List<List<Code>> sections = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        int index = 0;
        for (Code part : head.parts()) {
            if (!part.isToken()) {
                sections.get(Math.min(index, 2)).add(part);
            }

            if (part.kind().equals("TOKEN_SEMICOLON") || part.kind().endsWith("STATEMENT")) {
                index++;
            }
        }

        return sections;
    }

    private @Nullable Completion iterate(Code head, Code body, Scope outer, String label) {
        Code variable = head.nodes().getFirst();
        String type = SourceClass.typeOf(variable);
        Code source = head.nodes().getLast();
        Object values = evaluate(source, outer);
        if (selection != null && "var".equals(type)) {
            String arrayType = source.type();
            if (arrayType == null || !arrayType.endsWith("[]"))
                throw SelectionEvaluation.unknown(source, "Cannot infer the loop variable's type");

            type = arrayType.substring(0, arrayType.length() - 2);
        }

        for (Object value : iterable(source, values)) {
            if (selection != null) {
                selection.charge(head);
            }

            Scope scope = outer.inner();
            scope.declare(variable.name(), type, selection == null
                ? Values.convert(value, type)
                : assign(value, type, null));
            Completion completion = execute(body, scope);
            if (completion != null && !completion.repeats(label))
                return completion.ends(label) ? null : completion;
        }

        return null;
    }

    private Iterable<?> iterable(Code code, @Nullable Object values) {
        if (selection != null && (code.type() != null && !code.type().endsWith("[]")
            || values != null && selection.arrayType(values) == null))
            throw problem(code, "Enhanced for loops require an array");

        return switch (values) {
            case null -> throw thrown(code, new NullPointerException(code.text() + " is null"));

            case Iterable<?> list -> list;
            case Placeholder _ -> List.of();
            case Instance instance -> (Iterable<?>) HostClasses.implement(this, Iterable.class, instance);
            case Object array when array.getClass().isArray() -> new AbstractList<>() {
                @Override
                public Object get(int index) {
                    return Array.get(array, index);
                }

                @Override
                public int size() {
                    return Array.getLength(array);
                }
            };

            default -> throw problem(code, "This can't be repeated over");
        };
    }

    private boolean permitsNarrowing(Code code, String target) {
        if (code.kind().equals("PARENTHESIZED_EXPRESSION"))
            return permitsNarrowing(code.nodes().getFirst(), target);

        if (code.kind().equals("SWITCH_EXPRESSION")) {
            for (Code arm : switchResults(code)) {
                if (!Values.canAssign(Values.defaultValue(arm.type()), target, false) && !permitsNarrowing(arm, target))
                    return false;
            }

            return true;
        }

        return constantExpression(code);
    }

    /**
     * Standalone numeric switches promote the chosen value using all arms, including block yields. A switch
     * in an assignment or invocation context instead gets its conversion from the receiving type.
     */
    private @Nullable String switchNumberType(Code code, Scope scope) {
        Code parent = code;
        do {
            if (parent.node().parent().isEmpty())
                return null;

            parent = new Code(code.unit(), parent.node().parent().get());
        } while (parent.kind().equals("PARENTHESIZED_EXPRESSION"));

        switch (parent.kind()) {
            case "ARGUMENT_LIST", "RETURN_STATEMENT", "ASSIGNMENT_EXPRESSION", "ARRAY_INITIALIZER_EXPRESSION",
                "YIELD_STATEMENT" -> {
                return null;
            }

            case "VARIABLE_DECLARATOR" -> {
                if (parent.node().parent().map(node -> !new Code(code.unit(), node).has("TOKEN_VAR_KEYWORD"))
                    .orElse(true))
                    return null;
            }
        }

        Set<String> types = new HashSet<>();
        List<Code> integers = new ArrayList<>();
        for (Code result : switchResults(code)) {
            String type = Values.unboxed(operandType(result, scope));
            if (type == null || type.equals("boolean"))
                return null;

            if (type.equals("int")) {
                integers.add(result);
            }

            types.add(type);
        }

        for (String type : List.of("double", "float", "long")) {
            if (types.contains(type))
                return type;
        }

        if (types.contains("char") && (types.contains("short") || types.contains("byte")))
            return "int";

        for (String type : List.of("char", "short", "byte")) {
            if (types.contains(type) && integers.stream().allMatch(integer -> fitsConditional(integer, type, scope)))
                return type;
        }

        return "int";
    }

    private List<Code> switchResults(Code code) {
        List<Code> results = new ArrayList<>();
        for (Code rule : code.nodes()) {
            if (!rule.kind().equals("SWITCH_RULE"))
                continue;

            Code body = rule.nodes().getLast();
            if (rule.has("TOKEN_ARROW") && body.kind().endsWith("EXPRESSION")) {
                if (selection != null) {
                    selection.charge(body);
                }

                results.add(body);
            } else {
                collectYields(rule, results);
            }
        }

        return results;
    }

    private void collectYields(Code code, List<Code> results) {
        if (selection != null) {
            selection.charge(code);
        }

        if (code.kind().equals("YIELD_STATEMENT")) {
            results.add(code.nodes().getFirst());
        } else if (!code.kind().endsWith("EXPRESSION") && !SourceClasses.isDeclaration(code)) {
            for (Code child : code.nodes()) {
                collectYields(child, results);
            }
        }
    }

    private @Nullable Completion select(Code code, Scope outer) {
        Code expression = code.nodes().getFirst();
        Object selector = evaluate(expression, outer);
        List<Code> rules = code.nodes().stream().filter(node -> node.kind().equals("SWITCH_RULE")).toList();
        Scope scope = outer.inner();
        int chosen = -1;
        int fallback = -1;
        for (int index = 0; index < rules.size() && chosen < 0; index++) {
            Code label = rules.get(index).nodes().getFirst();
            if (selection != null) {
                selection.charge(label);
            }

            if (label.has("TOKEN_DEFAULT_KEYWORD")) {
                fallback = index;
            }

            for (Code item : label.nodes()) {
                Scope candidate = outer.inner();
                if (!matchesCase(selector, item, candidate))
                    continue;

                Code guard = item.first("PATTERN_GUARD");
                if (guard == null || test(guard.nodes().getFirst(), candidate)) {
                    chosen = index;
                    scope = candidate;
                    break;
                }
            }
        }

        if (selector == null && chosen < 0)
            throw thrown(expression, new NullPointerException("The switch selector is null"));

        chosen = chosen < 0 ? fallback : chosen;
        if (chosen < 0)
            return null;

        if (rules.get(chosen).has("TOKEN_ARROW")) {
            Code body = rules.get(chosen).nodes().getLast();
            if (body.kind().equals("BLOCK") || body.kind().endsWith("STATEMENT"))
                return execute(body, scope);

            Object value = evaluate(body, scope);
            return code.kind().equals("SWITCH_STATEMENT") ? null : new Completion(Exit.YIELD, value, "", body);
        }

        for (Code rule : rules.subList(chosen, rules.size())) {
            if (selection != null) {
                selection.charge(rule);
            }

            for (Code statement : rule.nodes().subList(1, rule.nodes().size())) {
                Completion completion = execute(statement, scope);
                if (completion != null)
                    return completion;
            }
        }

        return null;
    }

    private boolean matchesCase(@Nullable Object selector, Code item, Scope scope) {
        if (selection != null) {
            selection.charge(item);
        }

        if (selector == null)
            return item.has("TOKEN_NULL_LITERAL");

        if (!item.kind().equals("SWITCH_CASE_ITEM") || item.nodes().isEmpty())
            return false;

        Code value = item.nodes().getFirst();
        if (value.kind().equals("PATTERN"))
            return matchesPattern(selector, value, scope);

        if (selector instanceof Instance instance && instance.constant() != null) {
            if (value.kind().equals("NAME_EXPRESSION"))
                return instance.constant().name().equals(value.name());

            return selector == evaluate(value, scope);
        }

        if (selection != null && !constantExpression(value))
            throw problem(value, "Expected a constant switch label");

        if (selector instanceof String text)
            return text.equals(evaluate(value, scope));

        return !(selector instanceof Placeholder) && (boolean) Values.apply("==", selector, evaluate(value, scope));
    }

    private @Nullable Completion attempt(Code code, Scope scope) {
        Completion result = null;
        EvaluationException pending = null;
        try {
            result = tryWithHandlers(code, scope);
        } catch (EvaluationException exception) {
            if (exception.thrown() == null)
                throw exception;

            pending = exception;
        }

        // Only a Java completion reaches finally. Cancellation, limits and interpreter failures pass straight out.

        Code last = code.first("FINALLY_CLAUSE");
        Completion completion = last == null ? null : execute(last.first("BLOCK"), scope);
        if (completion != null)
            return completion;

        if (pending != null)
            throw pending;

        return result;
    }

    private @Nullable Completion tryWithHandlers(Code code, Scope scope) {
        try {
            return code.has("TRY_RESOURCE") ? withResources(code, scope) : execute(code.first("BLOCK"), scope);
        } catch (EvaluationException exception) {
            Object thrown = exception.thrown();
            if (thrown == null)
                throw exception;

            for (Code handler : code.nodes()) {
                if (!handler.kind().equals("CATCH_CLAUSE"))
                    continue;

                Code parameter = handler.first("PARAMETER");
                if (!catches(parameter, thrown))
                    continue;

                Scope inner = scope.inner();
                inner.declare(parameter.name(), parameter.nodes().getFirst().type(), thrown);
                return execute(handler.first("BLOCK"), inner);
            }

            throw exception;
        }
    }

    private @Nullable Completion withResources(Code code, Scope scope) {
        Scope inner = scope.inner();
        List<Instance> resources = new ArrayList<>();
        Completion result = null;
        EvaluationException pending = null;
        try {
            for (Code resource : code.nodes()) {
                if (!resource.kind().equals("TRY_RESOURCE"))
                    continue;

                Code expression = resource.nodes().getFirst();
                Object value;
                if (expression.kind().equals("LOCAL_VARIABLE_DECLARATION_STATEMENT")) {
                    execute(expression, inner);
                    value = inner.find(expression.first("VARIABLE_DECLARATOR").name()).get();
                } else {
                    value = evaluate(expression, inner);
                }

                if (value == null)
                    continue;

                if (!(value instanceof Instance instance)
                    || !classes.inherits(instance.type(), "java.lang.AutoCloseable")
                        && !classes.inherits(instance.type(), "java.io.Closeable"))
                    throw problem(resource, "A resource must be an AutoCloseable object defined in captured source");

                resources.add(instance);
            }

            result = execute(code.first("BLOCK"), inner);
        } catch (EvaluationException exception) {
            if (exception.thrown() == null)
                throw exception;

            pending = exception;
        }

        for (Instance resource : resources.reversed()) {
            try {
                closeResource(code, resource);
            } catch (EvaluationException exception) {
                if (exception.thrown() == null)
                    throw exception;

                pending = pending == null ? exception : ExceptionValues.suppress(pending, exception);
            }
        }

        if (pending != null)
            throw pending;

        return result;
    }

    private void closeResource(Code code, Instance resource) {
        var signature = new Signature(resource.type().name(), "close", List.of());
        if (selection != null) {
            during(code, () -> selectionInvoke(code, resource, signature, List.of(), false));
            return;
        }

        Method close = classes.findMethod(resource.type(), signature, List.of());
        if (close == null || close.isStatic())
            throw problem(code, "Cannot find the source of close()");

        during(code, () -> invoke(close, resource, List.of()));
    }

    private boolean catches(@Nullable Code parameter, Object thrown) {
        Code reference = parameter == null || parameter.nodes().isEmpty() ? null : parameter.nodes().getFirst();
        if (reference == null)
            return false;

        List<Code> types = reference.kind().equals("UNION_TYPE_REFERENCE") ? reference.nodes() : List.of(reference);
        for (Code alternative : types) {
            if (selection != null) {
                selection.charge(alternative);
            }

            String type = typeName(alternative);
            if (type == null)
                throw SelectionEvaluation.unknown(alternative, "Cannot determine the catch type");

            if (ExceptionValues.matches(thrown, type) || classes.isInstance(thrown, type))
                return true;
        }

        return false;
    }

    /**
     * Stands in for the constructors of a class.
     */
    @FunctionalInterface
    public interface NativeConstructor {
        /**
         * Makes a value for a new object.
         *
         * @param arguments constructor arguments
         * @param location place in the user's code that led to the new object, or null when there is none
         * @return value that stands for the object
         */
        Object create(List<Object> arguments, @Nullable CodeLocation location);
    }

    private enum Exit {
        RETURN,
        YIELD,
        BREAK,
        CONTINUE
    }

    /**
     * Why a statement ended early.
     */
    private record Completion(Exit kind, @Nullable Object value, String label, @Nullable Code expression) {
        private Completion(Exit kind, @Nullable Object value, String label) {
            this(kind, value, label, null);
        }

        private boolean repeats(String own) {
            return kind == Exit.CONTINUE && (label.isEmpty() || own.equals(label));
        }

        private boolean ends(String own) {
            return kind == Exit.BREAK && (label.isEmpty() || own.equals(label));
        }
    }

    private record Constant(@Nullable Object value) {
    }

    private record ReadOnlyValue(@Nullable String type, @Nullable Object get) implements Place {
        @Override
        public void set(@Nullable Object value) {
            throw new UnsupportedOperationException("Cannot assign a constant");
        }
    }

    private record NamedType(String name) {
    }

    private record Invocation(@Nullable Code receiver, @Nullable Code arguments, Signature signature) {
    }

    private record Creation(Object type, Signature signature, @Nullable Code arguments) {
    }

    private record LambdaParts(List<Parameter> parameters, Code body, Set<String> captures) {
    }

    private final class FieldPlace implements Place {
        private final Field field;
        private final @Nullable Instance instance;

        private FieldPlace(Field field, @Nullable Instance instance) {
            this.field = field;
            this.instance = instance;
        }

        @Override
        public @Nullable String type() {
            return field.type();
        }

        @Override
        public @Nullable Object get() {
            return instance == null ? value(field) : instance.get(field);
        }

        @Override
        public void set(@Nullable Object value) {
            if (instance == null) {
                field.set(value);
            } else {
                instance.set(field, value);
            }
        }
    }

    private final class ArrayPlace implements Place {
        private final @Nullable Object array;
        private final int index;
        private final @Nullable Code access;

        private ArrayPlace(Object array, int index) {
            this(array, index, null);
        }

        private ArrayPlace(@Nullable Object array, int index, @Nullable Code access) {
            this.array = array;
            this.index = index;
            this.access = access;
        }

        @Override
        public @Nullable String type() {
            if (access != null)
                return access.type();

            Class<?> component = array.getClass().getComponentType();
            return component.isPrimitive() ? component.getName() : null;
        }

        // A simple assignment evaluates the right-hand side before null and bounds checks.

        private void checkAccess() {
            if (access == null)
                return;

            if (array == null)
                throw thrown(access, new NullPointerException("The array is null"));

            if (index < 0 || index >= Array.getLength(array))
                throw thrown(access, new ArrayIndexOutOfBoundsException(index));
        }

        @Override
        public @Nullable Object get() {
            checkAccess();
            return Array.get(array, index);
        }

        @Override
        public void set(@Nullable Object value) {
            checkAccess();
            if (access != null && array instanceof Object[] && value != null) {
                String runtime = selection.arrayType(array);
                String component = runtime.substring(0, runtime.length() - 2);
                if (!classes.isInstance(value, component))
                    throw thrown(access, new ArrayStoreException("Cannot store this value in " + runtime));
            }

            Array.set(array, index, value);
        }
    }

    private record HostPlace(java.lang.reflect.Field field, @Nullable Object target) implements Place {
        @Override
        public String type() {
            return field.getType().getName();
        }

        @Override
        public @Nullable Object get() {
            try {
                return field.get(target);
            } catch (IllegalAccessException exception) {
                throw new UnsupportedOperationException(field.getName() + " can't be read here", exception);
            }
        }

        @Override
        public void set(@Nullable Object value) {
            try {
                field.set(target, value);
            } catch (IllegalAccessException exception) {
                throw new UnsupportedOperationException(field.getName() + " can't be changed here", exception);
            }
        }
    }
}
