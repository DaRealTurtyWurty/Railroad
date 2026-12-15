package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import org.jspecify.annotations.Nullable;

/**
 * Reports code that could not be evaluated, or that threw an exception itself.
 */
public final class EvaluationException extends RuntimeException {
    private final Kind kind;
    private final transient @Nullable CodeLocation location;
    private final transient @Nullable Object thrown;

    /**
     * Creates a problem.
     *
     * @param message what went wrong
     * @param location place in the user's code that led to it, or null when only library code was involved
     * @param thrown value the evaluated code threw, or null when the code isn't supported
     */
    public EvaluationException(String message, @Nullable CodeLocation location, @Nullable Object thrown) {
        this(thrown == null ? Kind.UNSUPPORTED : Kind.THROWN, message, location, thrown);
    }

    public EvaluationException(Kind kind, String message, @Nullable CodeLocation location) {
        this(kind, message, location, null);
    }

    private EvaluationException(Kind kind, String message, @Nullable CodeLocation location, @Nullable Object thrown) {
        super(message, thrown instanceof Throwable cause ? cause : null);
        this.kind = kind;
        this.location = location;
        this.thrown = thrown;
    }

    public Kind kind() {
        return kind;
    }

    /**
     * Returns the place in the user's code that led to the problem.
     *
     * @return location, or null when only library code was involved
     */
    public @Nullable CodeLocation location() {
        return location;
    }

    /**
     * Returns the value that the evaluated code threw.
     *
     * @return thrown value, or null when the code could not be evaluated at all
     */
    public @Nullable Object thrown() {
        return thrown;
    }
}
