package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.project.JavaJdkSymbolIndex;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;

/**
 * Runs a selection through the same restricted entry point as the Java editor.
 */
public final class SelectionTestSupport {
    private static final JavaJdkSymbolIndex JDK = JavaJdkSymbolIndex.fromCurrentRuntime();

    private SelectionTestSupport() {
    }

    public static @Nullable Object value(String members, String expression) {
        return evaluate(members, expression).value();
    }

    public static EvaluationResult.Value evaluate(String members, String expression) {
        return evaluate(members, expression, () -> {
        });
    }

    public static EvaluationResult.Value evaluate(String members, String expression, Runnable check) {
        String text = "class Sample { " + members + "\nstatic Object evaluate() { return " + expression + "; } }";
        var unit = new SourceUnit(Path.of("Sample.java"), text, JavaSemanticAnalyzer.analyzeFacts(text, JDK), true);
        var root = new Code(unit, unit.model().syntaxTree().root());
        Code type = root.first("CLASS_DECLARATION");
        Code method = type.first("CLASS_BODY").nodes().getLast();
        Code selection = method.first("BLOCK").first("RETURN_STATEMENT").nodes().getFirst();
        return new JavaInterpreter(_ -> null).evaluateSelection(unit, selection.node(), check);
    }
}
