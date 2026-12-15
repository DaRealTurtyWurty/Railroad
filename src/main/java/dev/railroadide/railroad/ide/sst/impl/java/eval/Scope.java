package dev.railroadide.railroad.ide.sst.impl.java.eval;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * The local variables that a block of code can see.
 */
public final class Scope {
    private final @Nullable Scope parent;
    private final Frame frame;
    private @Nullable Map<String, Variable> variables;

    private Scope(@Nullable Scope parent, Frame frame) {
        this.parent = parent;
        this.frame = frame;
    }

    /**
     * Creates the outermost scope of a method or initializer.
     *
     * @param type class that holds the code
     * @param self object the code runs on, or null for static code
     * @param captured variables around an anonymous class, or null
     */
    public Scope(SourceClass type, @Nullable Object self, @Nullable Scope captured) {
        this(null, new Frame(type, self, captured));
    }

    /**
     * Creates a scope inside this one.
     *
     * @return empty scope that also sees this scope's variables
     */
    public Scope inner() {
        return new Scope(this, frame);
    }

    /**
     * Returns the method call this scope belongs to.
     *
     * @return class and object the code runs with
     */
    public Frame frame() {
        return frame;
    }

    /**
     * Adds a variable.
     *
     * @param name variable name
     * @param type type name, or null when it isn't known
     * @param value converted starting value
     */
    public void declare(String name, @Nullable String type, @Nullable Object value) {
        if (variables == null) {
            variables = new HashMap<>();
        }

        variables.put(name, new Variable(type, value));
    }

    /**
     * Finds a local variable.
     *
     * @param name variable name
     * @return variable, or null when there is none
     */
    public @Nullable Variable find(String name) {
        for (Scope scope = this; scope != null; scope = scope.parent) {
            Variable variable = scope.variables == null ? null : scope.variables.get(name);
            if (variable != null)
                return variable;
        }

        return null;
    }

    /**
     * The class and object that code runs with.
     *
     * @param type class that holds the code
     * @param self object the code runs on, or null for static code
     * @param captured variables around an anonymous class, or null
     */
    public record Frame(SourceClass type, @Nullable Object self, @Nullable Scope captured) {
    }

    /**
     * Something that can be read and assigned.
     */
    public interface Place {
        /**
         * Returns the declared type.
         *
         * @return type name, or null when it isn't known
         */
        @Nullable
        String type();

        /**
         * Reads the value.
         *
         * @return current value
         */
        @Nullable
        Object get();

        /**
         * Writes the value.
         *
         * @param value value that already has the declared type
         */
        void set(@Nullable Object value);
    }

    /**
     * A local variable or parameter.
     */
    public static final class Variable implements Place {
        private final @Nullable String type;
        private @Nullable Object value;

        private Variable(@Nullable String type, @Nullable Object value) {
            this.type = type;
            this.value = value;
        }

        @Override
        public @Nullable String type() {
            return type;
        }

        @Override
        public @Nullable Object get() {
            return value;
        }

        @Override
        public void set(@Nullable Object value) {
            this.value = value;
        }
    }
}
