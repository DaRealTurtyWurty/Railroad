package dev.railroadide.railroad.ide.sst.impl.java;

import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.document.api.BackingKind;
import dev.railroadide.railroad.ide.sst.document.api.Location;
import dev.railroadide.railroad.ide.sst.document.api.ProvenanceKind;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.TextRange;
import dev.railroadide.railroad.ide.sst.impl.java.eval.EvaluationException;
import dev.railroadide.railroad.ide.sst.impl.java.eval.JavaInterpreter;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceUnit;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationProvider;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Failure;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import dev.railroadide.railroad.ide.sst.request.api.Deadline;
import dev.railroadide.railroad.ide.sst.request.api.DeadlineExceededException;
import dev.railroadide.railroad.ide.sst.request.api.FeatureRequestContext;
import dev.railroadide.railroad.ide.sst.request.api.FeatureResult;
import dev.railroadide.railroad.ide.sst.request.api.RequestContext;
import dev.railroadide.railroad.ide.sst.request.internal.ActivityCheckpoint;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxKind;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxNode;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxToken;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxTree;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Function;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.graph.api.SemanticIndexShard;
import dev.railroadide.railroad.ide.sst.impl.java.eval.CodeLocation;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticIndex;
import java.util.Deque;
import java.util.List;

/**
 * Evaluates one existing Java expression against a captured workspace. Source methods, constructors,
 * arrays, lambdas and static state run inside a fresh interpreter. Composite results are displayed
 * as detached previews. Library calls are limited to explicitly modeled operations.
 * <p>
 * Workspace capture uses the request deadline. Execution, including nested source lookup, has an
 * one-second deadline, 100,000 steps, 100,000 allocation units, 32 nested calls and 64 KiB of
 * cumulative UTF-16 text.
 * The result is specific to this invocation and makes no claim about compile-time constant eligibility.
 */
public final class JavaEvaluationProvider implements EvaluationProvider {
    private final Function<RequestContext, JavaWorkspaceAnalysis> captures;

    /**
     * @param captures supplies the Java session's analysis of a request's workspace
     */
    public JavaEvaluationProvider(Function<RequestContext, JavaWorkspaceAnalysis> captures) {
        this.captures = captures;
    }

    @Override
    public FeatureResult<EvaluationResult> evaluate(FeatureRequestContext context, TextRange selection) {
        context.checkActive();
        EvaluationResult result = evaluateSelection(context, selection);
        context.checkActive();
        return new FeatureResult<>(context, result);
    }

    private EvaluationResult evaluateSelection(FeatureRequestContext context, TextRange selection) {
        if (!(context.documentSnapshot() instanceof TextDocumentSnapshot document) || !isJavaSource(document))
            return new Failure(Kind.UNSUPPORTED, "Evaluation requires Java project source.", null);

        if (selection.end > document.text().length() || selection.start == selection.end)
            return new Failure(Kind.UNSUPPORTED, "Select one complete Java expression.", null);

        var check = new ActivityCheckpoint(context::checkActive);
        SyntaxTree tree = JavaSyntaxParser.parse(document, check);
        SyntaxNode expression = selectedExpression(tree.root(), document.text(), selection, check);
        if (expression == null)
            return new Failure(Kind.UNSUPPORTED, "Select one complete Java expression.",
                Location.TextLocation.from(document, selection.start, selection.end));

        check.run();
        JavaWorkspaceAnalysis analysis = captures.apply(context);
        check.run();
        Path path = document.uri().filePath().orElse(null);
        if (path != null && revision(path, analysis, context) != document)
            return new Failure(Kind.UNKNOWN, "No matching source revision for the selected file.", null);

        SourceUnit selected = unit(tree, analysis, check);
        var deadline = Deadline.after(Duration.ofSeconds(1));
        var execution = new ActivityCheckpoint(() -> {
            context.checkActive();
            if (deadline.isExpired())
                throw new DeadlineExceededException();
        });

        var interpreter = new JavaInterpreter(name -> source(name, analysis, context, execution));
        try {
            return interpreter.evaluateSelection(selected, expression, execution);
        } catch (EvaluationException failure) {
            execution.run();
            CodeLocation location = failure.location();
            Location.TextLocation problem = location == null
                ? Location.TextLocation.from(document, selection.start, selection.end)
                : Location.TextLocation.from(location.unit().model().syntaxTree().documentSnapshot(),
                    location.start(), location.end());
            String message = failure.getMessage();
            if (failure.kind() == Kind.THROWN && failure.thrown() instanceof Throwable thrown) {
                String type = thrown.getClass().getSimpleName();
                message = thrown.getMessage() == null ? type : type + ": " + message;
            }

            return new Failure(failure.kind(), message, problem);
        }
    }

    private static boolean isJavaSource(TextDocumentSnapshot document) {
        ProvenanceKind provenance = document.origin().provenance();
        return "java".equals(document.languageId()) && document.origin().backing() != BackingKind.ARCHIVE_ENTRY
            && provenance != ProvenanceKind.ATTACHED_SOURCE && provenance != ProvenanceKind.DECOMPILED;
    }

    private static @Nullable SourceUnit source(
        String name,
        JavaWorkspaceAnalysis analysis,
        FeatureRequestContext context,
        Runnable check
    ) {
        check.run();
        JavaProjectSemanticIndex index = analysis.sourceIndex();
        if (!index.declaredQualifiedNames().contains(name))
            return null;

        List<JavaProjectSemanticIndex.SymbolDescriptor> declarations = index.lookupQualifiedName(name);
        if (declarations.size() != 1)
            throw new EvaluationException(Kind.UNKNOWN, "Cannot identify a unique declaration for " + name, null);

        TextDocumentSnapshot text = revision(declarations.getFirst().sourceFile(), analysis, context);
        if (text == null)
            throw new EvaluationException(Kind.UNKNOWN, "No matching source revision for " + name, null);

        SourceUnit unit = unit(JavaSyntaxParser.parse(text, check), analysis, check);
        check.run();
        return unit;
    }

    private static @Nullable TextDocumentSnapshot revision(
        Path path,
        JavaWorkspaceAnalysis analysis,
        FeatureRequestContext context
    ) {
        JavaProjectSemanticIndex.SourceFileIndex file = analysis.sourceIndex().getFileIndex(path);
        SemanticIndexShard shard = file == null ? null : file.semanticShard();
        if (shard == null)
            return null;

        DocumentSnapshot snapshot = context.workspaceSnapshot().document(shard.documentId()).orElse(null);
        if (!(snapshot instanceof TextDocumentSnapshot text) || !isJavaSource(text)
            || !shard.documentVersion().equals(text.version()) || !shard.uri().equals(text.uri())
            || !text.text().equals(analysis.sourceTexts().get(file.path())))
            return null;

        return text;
    }

    private static SourceUnit unit(SyntaxTree tree, JavaWorkspaceAnalysis analysis, Runnable check) {
        TextDocumentSnapshot text = tree.documentSnapshot();
        var model = JavaSemanticAnalyzer.analyzeFacts(tree, analysis, check);
        return new SourceUnit(text.uri().filePath().orElse(null), text.text(), model, true);
    }

    private static @Nullable SyntaxNode selectedExpression(
        SyntaxNode root,
        String text,
        TextRange selection,
        Runnable check
    ) {
        int start = selection.start;
        int end = selection.end;
        while (start < end && Character.isWhitespace(text.charAt(start))) {
            ActivityCheckpoint.poll(check);
            start++;
        }

        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            ActivityCheckpoint.poll(check);
            end--;
        }

        if (start == end)
            return null;

        SyntaxNode expression = null;
        SyntaxNode current = root;
        while (current != null) {
            if (JavaSemanticAnalyzer.isExpressionNode(current)) {
                expression = current;
            }

            List<SyntaxNode> children = current.children();
            current = null;
            for (SyntaxNode child : children) {
                ActivityCheckpoint.poll(check);
                if (child.start() <= start && child.end() >= end) {
                    current = child;
                    break;
                }
            }
        }

        if (expression == null)
            return null;

        // The tree includes trivia and parser recovery. Compare the span of real tokens only.
        Deque<SyntaxNode> remaining = new ArrayDeque<>();
        remaining.add(expression);
        int first = Integer.MAX_VALUE;
        int last = -1;
        while (!remaining.isEmpty()) {
            ActivityCheckpoint.poll(check);
            SyntaxNode node = remaining.removeLast();
            SyntaxKind kind = node.kind();
            if (kind.equals(JavaSyntaxKinds.ERROR) || kind.equals(JavaSyntaxKinds.LEXICAL_ERROR)
                || kind.equals(SyntaxKind.MISSING_TOKEN) || JavaSemanticAnalyzer.isMissingTokenKind(kind.id()))
                return null;

            if (node instanceof SyntaxToken token && !JavaSemanticAnalyzer.isTriviaToken(token)) {
                first = Math.min(first, token.start());
                last = Math.max(last, token.end());
            }

            remaining.addAll(node.children());
        }

        return first == start && last == end ? expression : null;
    }
}
