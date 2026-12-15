package dev.railroadide.railroad.ide.sst.impl.java.eval;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An object of a class that is declared in source.
 */
public final class Instance implements Comparable<Object> {
    private final JavaInterpreter interpreter;
    private final SourceClass type;
    private final @Nullable Object outer;
    private final @Nullable Scope captured;
    private final Map<SourceClass.Field, @Nullable Object> values = new HashMap<>();
    private SourceClass.@Nullable Field constant;
    private @Nullable ExceptionValues exception;
    private @Nullable Runnable construction;

    /**
     * Creates an object whose constructor has not run.
     *
     * @param interpreter interpreter that runs the object's methods
     * @param type class of the object
     * @param outer object of the surrounding class, or null
     * @param captured variables an anonymous class can see, or null
     */
    public Instance(
        JavaInterpreter interpreter,
        SourceClass type,
        @Nullable Object outer,
        @Nullable Scope captured
    ) {
        this.interpreter = interpreter;
        this.type = type;
        this.outer = outer;
        this.captured = captured;
    }

    /**
     * Returns the object's class.
     *
     * @return class
     */
    public SourceClass type() {
        return type;
    }

    public @Nullable ExceptionValues exception() {
        return exception;
    }

    public void setException(ExceptionValues exception) {
        this.exception = exception;
    }

    /**
     * Returns the object of the surrounding class.
     *
     * @return surrounding object, or null
     */
    public @Nullable Object outer() {
        return outer;
    }

    /**
     * Returns the variables an anonymous class can see.
     *
     * @return scope of its creation, or null
     */
    public @Nullable Scope captured() {
        return captured;
    }

    /**
     * Returns the enum constant this object is.
     *
     * @return constant, or null when it is an ordinary object
     */
    public SourceClass.@Nullable Field constant() {
        return constant;
    }

    /**
     * Makes this object an enum constant. Its constructor runs when something other than its name or position is
     * needed, so constants that depend on the running game can still be compared and switched on.
     *
     * @param constant constant that holds the object
     * @param construction runs the constructor
     */
    public void setConstant(SourceClass.Field constant, Runnable construction) {
        this.constant = constant;
        this.construction = construction;
    }

    /**
     * Returns the position of this enum constant.
     *
     * @return index, or -1 when it is an ordinary object
     */
    public int ordinal() {
        return constant == null ? -1 : constant.owner().constants().indexOf(constant);
    }

    public void complete() {
        Runnable pending = construction;
        if (pending == null)
            return;

        construction = null;
        try {
            pending.run();
        } catch (RuntimeException exception) {
            construction = pending;
            throw exception;
        }
    }

    /**
     * Reads a field.
     *
     * @param field field of the object's class or one it inherits from
     * @return value
     */
    public @Nullable Object get(SourceClass.Field field) {
        complete();
        Object value = values.get(field);
        if (value instanceof Deferred deferred) {
            value = deferred.value();
            values.put(field, value);
        }

        return value;
    }

    /**
     * Writes a field.
     *
     * @param field field of the object's class or one it inherits from
     * @param value new value
     */
    public void set(SourceClass.Field field, @Nullable Object value) {
        complete();
        values.put(field, value);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other)
            return true;

        if (!(other instanceof Instance instance) || constant != null)
            return false;

        SourceClass.Method method = interpreter.classes().findMethod(type, "equals", 1);
        if (method != null)
            return Boolean.TRUE.equals(interpreter.invoke(method, this, List.of(other)));

        return type.isRecord() && type == instance.type
            && type.components().stream().allMatch(field -> Objects.equals(get(field), instance.get(field)));
    }

    @Override
    public int hashCode() {
        if (constant != null)
            return System.identityHashCode(this);

        SourceClass.Method method = interpreter.classes().findMethod(type, "hashCode", 0);
        if (method != null)
            return interpreter.invoke(method, this, List.of()) instanceof Integer hash ? hash : 0;

        return type.isRecord()
            ? Objects.hash(type.components().stream().map(this::get).toArray())
            : System.identityHashCode(this);
    }

    @Override
    public int compareTo(Object other) {
        if (constant != null && other instanceof Instance instance)
            return Integer.compare(ordinal(), instance.ordinal());

        SourceClass.Method method = interpreter.classes().findMethod(type, "compareTo", 1);
        if (method == null)
            throw new ClassCastException(type + " can't be compared");

        return interpreter.invoke(method, this, List.of(other)) instanceof Integer order ? order : 0;
    }

    @Override
    public String toString() {
        SourceClass.Method method = interpreter.classes().findMethod(type, "toString", 0);
        if (method != null)
            return String.valueOf(interpreter.invoke(method, this, List.of()));

        if (constant != null)
            return constant.name();

        return type.name();
    }

    /**
     * The starting value of a field that is worked out when it is first read.
     */
    public interface Deferred {
        /**
         * Works the value out.
         *
         * @return field value
         */
        @Nullable
        Object value();
    }
}
