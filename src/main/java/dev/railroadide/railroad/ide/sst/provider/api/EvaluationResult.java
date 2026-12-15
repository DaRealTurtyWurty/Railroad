package dev.railroadide.railroad.ide.sst.provider.api;

import dev.railroadide.railroad.ide.sst.document.api.Location.TextLocation;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * An exact scalar, a detached preview, or a reason why the selection could not be evaluated.
 * A value describes this invocation only. It does not establish compile-time constancy or purity.
 */
public sealed interface EvaluationResult {
    /**
     * A bounded display of a composite value. No mutable execution state escapes into the editor.
     */
    record Preview(String text) {
        public Preview {
            Objects.requireNonNull(text);
        }
    }

    /**
     * An evaluated value with its type in the source language.
     *
     * @param type display name of the expression's type
     * @param value immutable scalar, null or a {@link Preview}
     */
    record Value(String type, @Nullable Object value) implements EvaluationResult {
        public Value {
            Objects.requireNonNull(type);
            if (value != null && !(value instanceof String || value instanceof Boolean || value instanceof Character
                || value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float || value instanceof Double || value instanceof Preview))
                throw new IllegalArgumentException("Evaluation results must be immutable");
        }
    }

    /**
     * A missing input, unsupported operation, exception in the evaluated source, or resource limit.
     * Request cancellation and expiry follow the normal SST cancellation path.
     */
    enum Kind {
        UNKNOWN,
        UNSUPPORTED,
        THROWN,
        LIMIT_EXCEEDED
    }

    /**
     * A recoverable evaluation outcome with a location in the captured source when available.
     *
     * @param kind reason for stopping
     * @param message explanation for the user
     * @param location failing expression, possibly in a different document
     */
    record Failure(Kind kind, String message, @Nullable TextLocation location) implements EvaluationResult {
        public Failure {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(message);
        }
    }
}
