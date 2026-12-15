package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.java.api.JavaSymbolIds;
import dev.railroadide.railroad.ide.sst.java.api.JavaTypes;
import dev.railroadide.railroad.ide.sst.semantic.api.Symbol;
import dev.railroadide.railroad.ide.sst.semantic.api.Type;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxNode;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxToken;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A syntax node prepared for evaluation: without whitespace and comments, and with room to keep what was worked out
 * about it, because the same code usually runs many times.
 */
public final class Code {
    private static final String PREFIX = "JAVA_";
    private static final Set<String> CONTEXTUAL_KEYWORDS = Set.of("exports", "module", "non-sealed", "open", "opens",
        "permits", "provides", "record", "requires", "sealed", "to", "transitive", "uses", "var", "when", "with",
        "yield");

    private final SourceUnit unit;
    private final SyntaxNode node;
    private final String kind;
    private @Nullable List<Code> parts;
    private @Nullable List<Code> nodes;
    private @Nullable Object memo;

    /**
     * Wraps a node.
     *
     * @param unit file that holds the node
     * @param node node of the tree inside the file's semantic model
     */
    public Code(SourceUnit unit, SyntaxNode node) {
        this.unit = unit;
        this.node = node;
        String id = node.kind().id();
        kind = id.startsWith(PREFIX) ? id.substring(PREFIX.length()) : id;
    }

    /**
     * Returns the file that holds this code.
     *
     * @return source file
     */
    public SourceUnit unit() {
        return unit;
    }

    /**
     * Returns the syntax kind without the language prefix, such as {@code NAME_EXPRESSION}.
     *
     * @return kind name
     */
    public String kind() {
        return kind;
    }

    /**
     * Returns the children, tokens included.
     *
     * @return children without whitespace and comments
     */
    public List<Code> parts() {
        if (parts == null) {
            parts = node.children().stream().filter(child -> !JavaSymbolIds.isTrivia(child))
                .map(child -> new Code(unit, child)).toList();
        }

        return parts;
    }

    /**
     * Returns the children that are not tokens.
     *
     * @return child nodes
     */
    public List<Code> nodes() {
        if (nodes == null) {
            nodes = parts().stream().filter(part -> !part.isToken()).toList();
        }

        return nodes;
    }

    /**
     * Finds the first child of a kind.
     *
     * @param wanted kind without the language prefix
     * @return child, or null when there is none
     */
    public @Nullable Code first(String wanted) {
        for (Code part : parts()) {
            if (part.kind.equals(wanted))
                return part;
        }

        return null;
    }

    /**
     * Checks for a child of a kind.
     *
     * @param wanted kind without the language prefix
     * @return whether there is such a child
     */
    public boolean has(String wanted) {
        return first(wanted) != null;
    }

    /**
     * Returns whether this is a single token.
     *
     * @return whether this is a token
     */
    public boolean isToken() {
        return node instanceof SyntaxToken;
    }

    /**
     * Returns the name that a declaration or a name expression holds.
     *
     * @return first identifier, or an empty string when the code isn't finished
     */
    public String name() {
        Code identifier = first("TOKEN_IDENTIFIER");
        if (identifier != null)
            return identifier.text();

        // Words such as "record" or "open" are names unless they start the construct they belong to.
        if (kind.equals("NAME_EXPRESSION"))
            return text();

        return parts().stream().filter(part -> part.isToken() && CONTEXTUAL_KEYWORDS.contains(part.text()))
            .map(Code::text).findFirst().orElse("");
    }

    /**
     * Returns the source text.
     *
     * @return text without surrounding whitespace
     */
    public String text() {
        return node instanceof SyntaxToken token
            ? token.text()
            : unit.text().substring(node.start(), Math.min(node.end(), unit.text().length())).strip();
    }

    /**
     * Returns where this code is.
     *
     * @return location without leading whitespace and comments
     */
    public CodeLocation location() {
        Code first = this;
        while (!first.parts().isEmpty()) {
            first = first.parts().getFirst();
        }

        return new CodeLocation(unit, first.node.start(), Math.max(first.node.start(), node.end()));
    }

    /**
     * Returns the syntax node.
     *
     * @return wrapped node
     */
    public SyntaxNode node() {
        return node;
    }

    /**
     * Returns the symbol this code refers to.
     *
     * @return symbol, or null when it is unknown
     */
    public @Nullable Symbol symbol() {
        return unit.model().resolvedSymbol(node).orElse(null);
    }

    /**
     * Returns the static type with type variables and unknown types left out.
     *
     * @return qualified type name without type arguments, or null when it isn't known
     */
    public @Nullable String type() {
        Type type = unit.model().inferredType(node).orElse(null);
        return type == null ? null : name(type);
    }

    private static @Nullable String name(Type type) {
        return switch (type) {
            case JavaTypes.ArrayType array -> Objects.requireNonNullElse(name(array.componentType()),
                "java.lang.Object") + "[]";
            case JavaTypes.DeclaredType declared -> declared.displayName();
            case JavaTypes.PrimitiveType primitive -> primitive.displayName();
            case JavaTypes.VoidType _ -> "void";
            default -> null;
        };
    }

    /**
     * Returns what was kept with this code.
     *
     * @param <T> type of the kept value
     * @return kept value, or null when there is none yet
     */
    @SuppressWarnings("unchecked")
    public <T> @Nullable T memo() {
        return (T) memo;
    }

    /**
     * Keeps a value with this code.
     *
     * @param <T> type of the value
     * @param value value to keep
     * @return the same value
     */
    public <T> T remember(T value) {
        memo = value;
        return value;
    }

    @Override
    public String toString() {
        return kind + " " + text();
    }
}
