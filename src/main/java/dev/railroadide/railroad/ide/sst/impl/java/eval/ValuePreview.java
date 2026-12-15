package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Array;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Reads only interpreted data. Displaying an object must never invoke source methods.
 */
public final class ValuePreview {
    private static final int MAX_LENGTH = 2048;
    private static final int MAX_ITEMS = 32;
    private static final int MAX_DEPTH = 4;
    private final SelectionEvaluation selection;
    private final SourceClasses classes;
    private final Code expression;
    private final Set<Object> path = Collections.newSetFromMap(new IdentityHashMap<>());
    private final StringBuilder text = new StringBuilder();
    private int remaining = MAX_ITEMS;

    public ValuePreview(SelectionEvaluation selection, SourceClasses classes, Code expression) {
        this.selection = selection;
        this.classes = classes;
        this.expression = expression;
    }

    public EvaluationResult.Preview render(Object value) {
        append(value);
        if (text.length() > MAX_LENGTH) {
            text.setLength(MAX_LENGTH - 1);
            text.append('…');
        }

        return new EvaluationResult.Preview(text.toString());
    }

    private void append(@Nullable Object value) {
        selection.charge(expression);
        if (path.size() >= MAX_DEPTH || text.length() >= MAX_LENGTH) {
            text.append('…');
            return;
        }

        if (!path.add(value)) {
            text.append("<cycle>");
            return;
        }

        try {
            switch (value) {
                case Instance instance when instance.constant() != null -> text.append(instance.constant().name());
                case Instance instance -> fields(instance);
                case Lambda _ -> text.append("<lambda>");
                case String string -> quoted(string, '"');
                case Character ch -> quoted(ch.toString(), '\'');
                case null -> text.append("null");
                default -> {
                    if (selection.arrayType(value) != null) {
                        array(value);
                    } else if (value.getClass() == Object.class) {
                        text.append("{}");
                    } else if (ExceptionValues.isException(value)) {
                        text.append(ExceptionValues.describe(value));
                    } else {
                        text.append(value);
                    }
                }
            }
        } finally {
            path.remove(value);
        }
    }

    private boolean next(boolean first) {
        if (!first) {
            text.append(", ");
        }

        if (remaining-- > 0 && text.length() < MAX_LENGTH)
            return true;

        text.append('…');
        return false;
    }

    private void array(Object value) {
        text.append('[');
        for (int index = 0; index < Array.getLength(value) && next(index == 0); index++) {
            append(Array.get(value, index));
        }

        text.append(']');
    }

    private void fields(Instance instance) {
        text.append('{');
        boolean first = true;
        outer : for (SourceClass type : classes.ancestors(instance.type())) {
            for (SourceClass.Field field : type.fields().values()) {
                selection.charge(expression);
                if (field.isStatic())
                    continue;

                if (!next(first))
                    break outer;

                first = false;
                text.append(field.name()).append('=');
                append(instance.get(field));
            }
        }

        text.append('}');
    }

    private void quoted(String string, char quote) {
        text.append(quote);
        for (int index = 0; index < string.length() && text.length() < MAX_LENGTH; index++) {
            char ch = string.charAt(index);
            if (ch == quote || ch == '\\') {
                text.append('\\');
            }

            switch (ch) {
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                default -> text.append(ch);
            }
        }

        text.append(quote);
    }
}
