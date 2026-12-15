package dev.railroadide.railroad.ide.sst.impl.java;

import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysisProvider;
import dev.railroadide.railroad.ide.sst.document.api.*;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticIndex;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Failure;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import dev.railroadide.railroad.ide.sst.request.api.CancellationToken;
import dev.railroadide.railroad.ide.sst.request.api.CancellationTokenSource;
import dev.railroadide.railroad.ide.sst.request.api.Deadline;
import dev.railroadide.railroad.ide.sst.request.api.DeadlineExceededException;
import dev.railroadide.railroad.ide.sst.request.api.FeatureRequestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.request.api.FeatureResult;

import static org.junit.jupiter.api.Assertions.*;

public class JavaEvaluationProviderTest {
    @TempDir
    public Path root;

    private final JavaWorkspaceAnalysisProvider workspaces = new JavaWorkspaceAnalysisProvider(() -> true,
        (_, _) -> JavaProjectSemanticIndex.empty());
    private final JavaEvaluationProvider provider = new JavaEvaluationProvider(workspaces::capture);

    @AfterEach
    public void close() {
        workspaces.close();
    }

    @Test
    public void onlyAcceptsACompleteExpressionFromTheExistingTree() {
        TextDocumentSnapshot file = document("Example", "class Example { int a = 123 + 4 * 5 ; int b = 1; }");
        FeatureRequestContext context = request(file);
        assertEquals(new EvaluationResult.Value("int", 143), evaluate(context, " 123 + 4 * 5 "));
        assertEquals(new EvaluationResult.Value("int", 20), evaluate(context, "4 * 5"));
        for (String invalid : List.of("", " ", "23", "123 + 4", "int b = 1;", "123 + 4 * 5 ; int b = 1")) {
            Failure failure = assertInstanceOf(Failure.class, evaluate(context, invalid), invalid);
            assertEquals(Kind.UNSUPPORTED, failure.kind(), invalid);
        }

        var beyondEnd = new TextRange(0, file.text().length() + 1);
        assertEquals(Kind.UNSUPPORTED, assertInstanceOf(Failure.class,
            provider.evaluate(context, beyondEnd).value()).kind());
        TextDocumentSnapshot malformed = document("Broken", "class Broken { int x = (1 + 2; }");
        assertEquals(Kind.UNSUPPORTED, assertInstanceOf(Failure.class,
            evaluate(request(malformed), "(1 + 2")).kind());
    }

    @Test
    public void exceptionsPointIntoTheCapturedHelperRevision() {
        TextDocumentSnapshot helper = document("Costs",
            "class Costs { static int compute(int x) {\n return 20 / x; } }");
        TextDocumentSnapshot file = document("Machine", "class Machine { int value = Costs.compute(0); }");
        Failure failure = assertInstanceOf(Failure.class, evaluate(request(file, helper), "Costs.compute(0)"));
        assertEquals(Kind.THROWN, failure.kind(), failure::message);
        assertTrue(failure.message().contains("ArithmeticException"), failure::message);
        int start = helper.text().indexOf("20 / x");
        assertEquals(Location.TextLocation.from(helper, start, start + "20 / x".length()), failure.location());
    }

    @Test
    public void runtimeInputsAreUnknownAndAnExplicitZeroRemainsExact() {
        TextDocumentSnapshot helper = document("Costs", "class Costs { static int compute(int x) { return x; } }");
        TextDocumentSnapshot file = document("Machine",
            "class Machine { int f(int tier) { return Costs.compute(tier); } }");
        Failure failure = assertInstanceOf(Failure.class, evaluate(request(file, helper), "Costs.compute(tier)"));
        assertEquals(Kind.UNKNOWN, failure.kind(), failure::message);
        assertTrue(failure.message().contains("tier"), failure::message);
        var edited = new TextDocumentSnapshot(file.id(), file.uri(), file.version().next(), "java",
            file.text().replace("compute(tier)", "compute(0)"), StandardCharsets.UTF_8);
        assertEquals(new EvaluationResult.Value("int", 0), evaluate(request(edited, helper), "Costs.compute(0)"));
    }

    @Test
    public void unavailableParametersAndLocalsNeverReadShadowedFields() {
        TextDocumentSnapshot file = document("Machine", """
            class Machine {
                static int tier = 42;
                static int bonus = 50;
                int score(int tier) {
                    int bonus = tier;
                    return tier + 1 + (bonus * 2) + Machine.tier;
                }
            }
            """);
        FeatureRequestContext context = request(file);
        for (String expression : List.of("tier + 1", "bonus * 2")) {
            Failure failure = assertInstanceOf(Failure.class, evaluate(context, expression));
            assertEquals(Kind.UNKNOWN, failure.kind(), failure::message);
        }

        assertEquals(new EvaluationResult.Value("int", 42), evaluate(context, "Machine.tier"));
    }

    @Test
    public void qualifiedHelperDeclarationsWithTheSameSimpleNameStayDistinct() {
        TextDocumentSnapshot left = document("left/Costs",
            "package left; public class Costs { public static int base() { return 10; } }");
        TextDocumentSnapshot right = document("right/Costs",
            "package right; public class Costs { public static int base() { return 4; } }");
        TextDocumentSnapshot file = document("Machine",
            "class Machine { int value = left.Costs.base() - right.Costs.base(); }");
        FeatureRequestContext context = request(file, left, right);
        assertEquals(new EvaluationResult.Value("int", 6), evaluate(context, "left.Costs.base() - right.Costs.base()"));
    }

    @Test
    public void combinesSourceFeaturesInOneCapturedEvaluation() {
        TextDocumentSnapshot base = document("Score", """
            abstract class Score {
                abstract int score(int n);
            }
            """);
        TextDocumentSnapshot helper = document("Scores", """
            class Scores extends Score {
                enum Mode { NORMAL, DOUBLE }
                record Entry(int value) {}
                interface Reader<T> { int read(T item); }
                static int calls;
                int score(int n) { return n + 1; }
                static <T> int sum(Reader<T> reader, T... items) {
                    int result = 0;
                    for (T item : items) {
                        try { result += reader.read(item); }
                        catch (IllegalArgumentException ex) { result--; }
                        finally { calls++; }
                    }
                    return result;
                }
                static int compute() {
                    Score scores = new Scores();
                    Reader<Entry> read = Entry::value;
                    Reader<Entry> score = entry -> {
                        int n = read.read(entry);
                        if (n < 0) throw new IllegalArgumentException();
                        return scores.score(n);
                    };
                    int total = sum(score, new Entry(2), new Entry(-1), new Entry(4));
                    return switch (Mode.DOUBLE) {
                        case NORMAL -> total;
                        case DOUBLE -> total * 2 + calls;
                    };
                }
            }
            """);
        TextDocumentSnapshot file = document("Machine", "class Machine { int x = Scores.compute(); }");
        FeatureRequestContext context = request(file, base, helper);
        assertEquals(new EvaluationResult.Value("int", 17), evaluate(context, "Scores.compute()"));
        assertEquals(new EvaluationResult.Value("int", 17), evaluate(context, "Scores.compute()"));
    }

    @Test
    public void evaluatesInstancesAndResetsStaticsAcrossCapturedDocuments() {
        TextDocumentSnapshot base = document("Base", """
            class Base {
                int x;
                Base(int x) { this.x = x; }
                int score() { return x; }
            }
            """);
        TextDocumentSnapshot helper = document("Costs", """
            class Costs extends Base {
                static int calls;
                Costs(int x) { super(x); }
                int score() { return super.score() + ++calls; }
            }
            """);
        String expression = "new Costs(4).score() + new Costs(5).score()";
        TextDocumentSnapshot file = document("Machine", "class Machine { int total = " + expression + "; }");
        FeatureRequestContext context = request(file, base, helper);
        for (int run = 0; run < 2; run++) {
            assertEquals(new EvaluationResult.Value("int", 12), evaluate(context, expression));
        }

        assertEquals(new EvaluationResult.Value("Costs", new EvaluationResult.Preview("{x=4}")),
            evaluate(context, "new Costs(4)"));
    }

    @Test
    public void matchesOverloadsAcrossFilesAndRejectsIncompleteHelperBodies() {
        TextDocumentSnapshot helper = document("Costs", """
            class Costs {
                static final int BASE = 10;
                static int compute(long x) { return 1; }
                static int compute(int x) { return x + BASE; }
                static int incomplete() { return 3 }
            }
            """);
        String expression = "Costs.compute(2) + Costs.compute(2L) + Costs.BASE";
        TextDocumentSnapshot file = document("Machine", "class Machine { int a = " + expression
            + "; int b = Costs.incomplete(); }");
        FeatureRequestContext context = request(file, helper);
        assertEquals(new EvaluationResult.Value("int", 23), evaluate(context, expression));
        Failure failure = assertInstanceOf(Failure.class, evaluate(context, "Costs.incomplete()"));
        assertEquals(Kind.UNKNOWN, failure.kind(), failure::message);
        assertEquals(helper.id(), failure.location().documentId());
    }

    @Test
    public void mismatchedSourceRevisionsAreNeverMixed() {
        TextDocumentSnapshot helper = document("Costs", "class Costs { static int compute() { return 1; } }");
        TextDocumentSnapshot file = document("Machine", "class Machine { int value = Costs.compute(); }");
        JavaWorkspaceAnalysis stale = workspaces.capture(request(file, helper));
        var edited = new TextDocumentSnapshot(helper.id(), helper.uri(), helper.version().next(), "java",
            helper.text().replace("return 1", "return 2"), StandardCharsets.UTF_8);
        FeatureRequestContext context = request(file, edited);
        var staleProvider = new JavaEvaluationProvider(_ -> stale);
        TextRange selection = selection(file, "Costs.compute()");
        Failure failure = assertInstanceOf(Failure.class, staleProvider.evaluate(context, selection).value());
        assertEquals(Kind.UNKNOWN, failure.kind(), failure::message);
        assertEquals(new EvaluationResult.Value("int", 2), provider.evaluate(context, selection).value());

        var caller = new TextDocumentSnapshot(file.id(), file.uri(), file.version().next(), "java",
            file.text().replace("Costs.compute()", "40 + 2"), StandardCharsets.UTF_8);
        FeatureResult<EvaluationResult> mismatched = staleProvider.evaluate(request(caller, helper),
            selection(caller, "40 + 2"));
        assertEquals(Kind.UNKNOWN, assertInstanceOf(Failure.class, mismatched.value()).kind());
    }

    @Test
    public void neitherDiskNorAttachedSourcesCanSupplyMissingHelperBodies() throws Exception {
        TextDocumentSnapshot helper = document("Costs", "class Costs { static int compute() { return 1; } }");
        TextDocumentSnapshot file = document("Machine", "class Machine { int value = Costs.compute(); }");
        Files.writeString(root.resolve("Costs.java"), helper.text());
        Failure absent = assertInstanceOf(Failure.class, evaluate(request(file), "Costs.compute()"));
        assertEquals(Kind.UNKNOWN, absent.kind(), absent::message);

        for (ProvenanceKind provenance : List.of(ProvenanceKind.DECOMPILED, ProvenanceKind.ATTACHED_SOURCE)) {
            var dependency = new TextDocumentSnapshot(helper.id(), helper.uri(), helper.version(), "java",
                new DocumentOrigin(BackingKind.FILE, provenance), helper.text(), StandardCharsets.UTF_8);
            Failure failure = assertInstanceOf(Failure.class, evaluate(request(file, dependency), "Costs.compute()"));
            assertEquals(Kind.UNKNOWN, failure.kind(), failure::message);
            assertEquals(Kind.UNSUPPORTED, assertInstanceOf(Failure.class, evaluate(request(dependency), "1")).kind());
        }
    }

    @Test
    public void cancellationDuringWorkspaceCaptureDoesNotPublishOrPoisonTheNextRequest() {
        TextDocumentSnapshot file = document("Machine", "class Machine { int value = Costs.compute(); }");
        TextDocumentSnapshot helper = document("Costs", "class Costs { static int compute() { return 7; } }");
        FeatureRequestContext context = request(file, helper);
        var cancellation = new CancellationTokenSource();
        var interrupted = new FeatureRequestContext(context.workspaceSnapshot(), file, cancellation.token(),
            Deadline.none());
        var evaluator = new JavaEvaluationProvider(request -> {
            JavaWorkspaceAnalysis analysis = workspaces.capture(request);
            cancellation.cancel();
            return analysis;
        });

        TextRange selection = selection(file, "Costs.compute()");
        assertThrows(CancellationException.class, () -> evaluator.evaluate(interrupted, selection));
        assertEquals(new EvaluationResult.Value("int", 7), evaluator.evaluate(context, selection).value());
    }

    @Test
    public void cancellationAndExpiryRemainRequestSignals() {
        TextDocumentSnapshot file = document("Example", "class Example { int value = 42; }");
        FeatureRequestContext context = request(file);
        WorkspaceSnapshot workspace = context.workspaceSnapshot();
        var cancelled = new FeatureRequestContext(workspace, file, () -> true, Deadline.none());
        var expired = new FeatureRequestContext(workspace, file, CancellationToken.none(),
            Deadline.after(Duration.ZERO));
        assertThrows(CancellationException.class, () -> evaluate(cancelled, "42"));
        assertThrows(DeadlineExceededException.class, () -> evaluate(expired, "42"));
        assertEquals(new EvaluationResult.Value("int", 42), evaluate(context, "42"));
    }

    private EvaluationResult evaluate(FeatureRequestContext context, String expression) {
        TextDocumentSnapshot document = (TextDocumentSnapshot) context.documentSnapshot();
        return provider.evaluate(context, selection(document, expression)).value();
    }

    private static TextRange selection(TextDocumentSnapshot document, String expression) {
        int start = document.text().indexOf(expression);
        assertTrue(start >= 0, expression);
        return new TextRange(start, start + expression.length());
    }

    private TextDocumentSnapshot document(String name, String source) {
        return new TextDocumentSnapshot(DocumentId.create(), DocumentUri.fromPath(root.resolve(name + ".java")),
            new DocumentVersion(7), "java", source, StandardCharsets.UTF_8);
    }

    private FeatureRequestContext request(TextDocumentSnapshot file, TextDocumentSnapshot... helpers) {
        var store = new DefaultDocumentStore("test", new WorkspaceConfigurationSnapshot(0, Set.of("main"),
            Map.of("module.main.sources", root + ":generated=false")));
        store.publishOverlay(file);
        for (TextDocumentSnapshot helper : helpers) {
            store.publishOverlay(helper);
        }

        return new FeatureRequestContext(store.capture(), file, CancellationToken.none(), Deadline.none());
    }
}
