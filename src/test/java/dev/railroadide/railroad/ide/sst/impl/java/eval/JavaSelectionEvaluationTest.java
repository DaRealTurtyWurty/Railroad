package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.project.JavaJdkSymbolIndex;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticIndex;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticIndexer;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Value;
import dev.railroadide.railroad.ide.sst.request.api.DeadlineExceededException;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

public class JavaSelectionEvaluationTest {
    private static final JavaJdkSymbolIndex JDK = JavaJdkSymbolIndex.fromCurrentRuntime();

    @Test
    public void observesCancellationAtEntryEvenForALiteral() {
        var interpreter = new JavaInterpreter(_ -> null);
        SourceUnit unit = unit("", "42");
        Runnable cancelled = () -> {
            throw new CancellationException();
        };

        assertThrows(CancellationException.class, () -> interpreter.begin(cancelled));
        assertThrows(CancellationException.class, () -> evaluate(interpreter, unit, cancelled));
        assertEquals(new Value("int", 42), evaluate(interpreter, unit, () -> {
        }));
    }

    @Test
    public void startsEachRunWithFreshStatics() {
        var interpreter = new JavaInterpreter(_ -> null);
        SourceUnit source = unit("static int counter; static int next() { return ++counter; }", "next()");
        SourceClass type = interpreter.classes().load(source).getFirst();
        for (int run = 0; run < 2; run++) {
            interpreter.begin(() -> {
            });

            assertEquals(1, interpreter.invoke(type.methods().getFirst(), null, List.of()));
        }

        for (int run = 0; run < 2; run++) {
            assertEquals(new Value("int", 1), evaluate(interpreter, source, () -> {
            }));
        }
    }

    @Test
    public void preservesScalarTypesAndDistinguishesNullFromUnknownInputs() {
        assertEquals(new Value("null", null), evaluate("", "null"));
        assertEquals(new Value("java.lang.String", null),
            evaluate("static String missing() { return null; }", "missing()"));
        assertEquals(new Value("java.lang.String", ""), evaluate("", "\"\""));
        assertEquals(new Value("boolean", false), evaluate("", "false"));
        assertEquals(new Value("byte", (byte) -126), evaluate("", "(byte) 130"));
        assertEquals(new Value("long", 42L), evaluate("static long twice(long x) { return x * 2; }", "twice(21)"));
        assertEquals(new Value("int", 2), evaluate("", "Math.min(\"abc\".length(), 2)"));
        assertEquals(new Value("char", 'b'), evaluate("", "\"abc\".charAt(1)"));
        assertEquals(new Value("boolean", true), evaluate("", "true || input > 0"));
        assertEquals(new Value("int", 6), evaluate("", "local * 2"));
        assertEquals(new Value("int", 3), evaluate("", "1 + /* gap */ 2"));
        assertFailure(Kind.UNKNOWN, "", "input + 1");
        assertFailure(Kind.UNKNOWN, "", "unresolved");
        assertFailure(Kind.UNKNOWN, "static int f() { int x; return x; }", "f()");
        assertFailure(Kind.THROWN, "", "\"a\".charAt(2)");
        assertFailure(Kind.THROWN, "", "((String) null).length()");
    }

    @Test
    public void usesOnlyLegalScalarConversionsAndKnownBranchTypes() {
        assertEquals(new Value("byte", (byte) 42),
            evaluate("static byte f() { final int n = 40; byte x = n + 2; return x; }", "f()"));
        assertEquals(new Value("short", (short) 7), evaluate("static short f() { return 3 + 4; }", "f()"));
        assertEquals(new Value("byte", (byte) 9), evaluate("", "false ? (byte) 1 : 9"));
        assertEquals(new Value("double", 1.0), evaluate("", "true ? 1 : 2.5"));
        assertEquals(new Value("java.lang.String", "null3"), evaluate("", "((String) null) + 3"));
        assertEquals(new Value("boolean", true), evaluate("static final String S = \"a\";", "S + \"b\" == \"ab\""));
        assertFailure(Kind.UNKNOWN, "", "true ? 42 : missing");
        for (String expression : List.of("true ? 42 : null", "(boolean) 3", "(int) \"x\"", "true == 1", "-null",
            "!null",
            "1.5 << 2", "2147483648", "0x1_0000_0000", "9223372036854775808L", "1e400", "1e-400")) {
            assertFailure(Kind.UNSUPPORTED, "", expression);
        }
    }

    @Test
    public void resolvesMethodsAndConstantsByDeclaration() {
        String source = """
            static class A { static final int N = 2; static int f(int x) { return x + N; } }
            static class B { static final int N = 3; static int f(int x) { return x * N; } }
            static int select(int x) { return 1; }
            static int select(long x) { return 2; }
            """;
        assertEquals(new Value("int", 10), evaluate(source, "A.f(2) + B.f(2)"));
        assertEquals(new Value("int", 3), evaluate(source, "select(0) + select(0L)"));
        assertEquals(new Value("int", 5), evaluate(source, "A.N + B.N"));
        assertEquals(new Value("int", 6), evaluate("static int f() { var a = 3; return a * 2; }", "f()"));
        assertFailure(Kind.UNKNOWN, """
            static int choose(int a, long b) { return 1; }
            static int choose(long a, int b) { return 2; }
            """, "choose(1, 1)");
        assertEquals(new Value("int", 42), evaluate("static <T> int f(T x) { return 42; }", "f(2)"));
        assertFailure(Kind.UNKNOWN, "static int f() { return 2 }", "f()");
        assertEquals(new Value("int", 3),
            evaluate("static final int N = Math.abs(-3); static int f() { return N; }", "f()"));
        assertEquals(new Value("int", 0), evaluate("static final int A = Sample.B; static final int B = A;", "A"));
        assertEquals(new Value("int", 4), evaluate("static int x; static { x = 4; }", "x"));
        assertEquals(new Value("int", 4), evaluate("static int x = 4;", "x"));
        assertFailure(Kind.UNSUPPORTED, "static final int x = 4;", "x = 5");
        assertFailure(Kind.UNSUPPORTED, "static int f() { final int x = 1; return ++x; }", "f()");
        assertFailure(Kind.UNSUPPORTED, "static int f(final int x) { return x++; }", "f(1)");
        assertFailure(Kind.UNSUPPORTED, "static int f() { byte x = 128; return x; }", "f()");
        assertFailure(Kind.UNSUPPORTED, "static byte f(int x) { return x; }", "f(12)");
    }

    @Test
    public void refusesIndirectAndUnboundedLibraryOperations() {
        for (String expression : List.of("Math.random()", "System.nanoTime()", "Math.min(1L, 2L)",
            "\"x\".repeat(2000000)", "\"a\".getClass()", "new Thread()", "new StringBuilder()",
            "String.class", "Thread.currentThread()", "Integer.MAX_VALUE")) {
            assertFailure(Kind.UNSUPPORTED, "", expression);
        }

        assertFailure(Kind.UNSUPPORTED, "static double f() { return Math.random(); }", "f()");
        assertFailure(Kind.LIMIT_EXCEEDED, "", "new long[1000000]");
        assertEquals(new Value("java.lang.String", "text"), evaluate("", "new String(\"text\")"));
        assertEquals(new Value("int", 1),
            evaluate("static int f() { try { return 1; } catch (Exception e) { return 2; } }", "f()"));
        assertEquals(new Value("int", 1), evaluate("static int f() { int[] arr = { 1 }; return arr[0]; }", "f()"));
    }

    @Test
    public void boundsCallsLoopsAndCumulativeTextEvenIfTheFinalResultIsSmall() {
        assertFailure(Kind.LIMIT_EXCEEDED, "static int f() { return f(); }", "f()");
        assertFailure(Kind.LIMIT_EXCEEDED, "static int f() { for (;;) {} }", "f()");
        assertFailure(Kind.LIMIT_EXCEEDED, """
            static int f() {
                String text = "";
                for (int i = 0; i < 300; i++) text += "x";
                return text.length();
            }
            """, "f()");
        assertFailure(Kind.LIMIT_EXCEEDED, "", "\"" + "a".repeat(33_000) + "\"");
    }

    @Test
    public void cancellationAndDeadlineEscapeTheLoopAndDoNotAffectTheNextRequest() {
        var interpreter = new JavaInterpreter(_ -> null);
        SourceUnit loop = unit("static int spin() { while (true) {} }", "spin()");
        for (CancellationException signal : List.of(new CancellationException(), new DeadlineExceededException())) {
            var checks = new AtomicInteger();
            CancellationException failure = assertThrows(CancellationException.class,
                () -> evaluate(interpreter, loop, () -> {
                    if (checks.incrementAndGet() == 8)
                        throw signal;
                }));

            assertSame(signal, failure);
            assertEquals(new Value("int", 42), evaluate(interpreter, unit("", "7 * 6"), () -> {
            }));
        }
    }

    @Test
    public void checksCancellationImmediatelyAfterLookingUpSource() {
        String helper = "class Helper { static int f() { return 42; } }";
        String caller = "class Sample { static int run() { return Helper.f(); } }";
        JavaProjectSemanticIndex index = JavaProjectSemanticIndex.builder()
            .putFile(new JavaProjectSemanticIndexer().indexFile(Path.of("Helper.java"), helper)).build();
        var unit = new SourceUnit(Path.of("Sample.java"), caller, JavaSemanticAnalyzer.analyzeFacts(caller, index),
            true);
        var cancelled = new AtomicBoolean();
        var interpreter = new JavaInterpreter(name -> {
            assertEquals("Helper", name);
            cancelled.set(true);
            return null;
        });

        assertThrows(CancellationException.class, () -> evaluate(interpreter, unit, () -> {
            if (cancelled.get())
                throw new CancellationException();
        }));
    }

    @Test
    public void concurrentEvaluationsCanShareTheImmutableSource() throws Exception {
        SourceUnit source = unit("static final int X = 12; static int f(int x) { return x * X; }", "f(6)");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Value> first = executor.submit(() -> evaluate(new JavaInterpreter(_ -> null), source, () -> {
            }));

            Future<Value> second = executor.submit(() -> evaluate(new JavaInterpreter(_ -> null), source, () -> {
            }));

            assertEquals(new Value("int", 72), first.get());
            assertEquals(first.get(), second.get());
        }
    }

    private static void assertFailure(Kind kind, String members, String expression) {
        EvaluationException problem = assertThrows(EvaluationException.class, () -> evaluate(members, expression),
            expression);
        assertEquals(kind, problem.kind(), () -> expression + " -> " + problem.getMessage());
        assertNotNull(problem.location(), expression);
    }

    private static Value evaluate(String members, String expression) {
        return evaluate(new JavaInterpreter(_ -> null), unit(members, expression), () -> {
        });
    }

    private static Value evaluate(JavaInterpreter interpreter, SourceUnit source, Runnable check) {
        var root = new Code(source, source.model().syntaxTree().root());
        Code body = root.first("CLASS_DECLARATION").first("CLASS_BODY");
        Code method = body.nodes().getLast();
        SyntaxNode selection = method.first("BLOCK").first("RETURN_STATEMENT").nodes().getFirst().node();
        return interpreter.evaluateSelection(source, selection, check);
    }

    private static SourceUnit unit(String members, String expression) {
        String text = "class Sample { " + members
            + " static Object run(int input) { final int local = 3; return " + expression + "; } }";
        return new SourceUnit(Path.of("Sample.java"), text, JavaSemanticAnalyzer.analyzeFacts(text, JDK), true);
    }
}
