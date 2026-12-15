package dev.railroadide.railroad.ide.sst.impl.java.eval;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A lambda expression or method reference.
 *
 * @param code expression that made it
 * @param body runs it with the arguments it is given
 * @param targetType functional interface supplied by the expression's context
 */
public record Lambda(Code code, Body body, @Nullable String targetType) {
    public Lambda(Code code, Body body) {
        this(code, body, null);
    }

    /**
     * Keeps the target of the first conversion, even if the lambda is later passed as an Object.
     */
    public Lambda withTargetType(@Nullable String type) {
        return targetType == null && type != null && !type.equals("java.lang.Object")
            ? new Lambda(code, body, type)
            : this;
    }

    public static @Nullable String enclosingType(Code code) {
        Code context = code.node().parent().map(node -> new Code(code.unit(), node)).orElse(null);
        while (context != null && context.kind().equals("PARENTHESIZED_EXPRESSION")) {
            context = context.node().parent().map(node -> new Code(code.unit(), node)).orElse(null);
        }

        if (context != null && context.kind().equals("VARIABLE_DECLARATOR")) {
            context = context.node().parent().map(node -> new Code(code.unit(), node)).orElse(null);
        }

        Code type = context == null ? null : context.first("TYPE_REFERENCE");
        return type == null ? null : type.type();
    }

    /**
     * The code behind a lambda.
     */
    @FunctionalInterface
    public interface Body {
        /**
         * Runs the code.
         *
         * @param arguments arguments in order
         * @param method validated functional method for a selected expression, otherwise null
         * @return result, or null when there is none
         */
        @Nullable
        Object run(List<Object> arguments, @Nullable FunctionalMethod method);
    }

    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
