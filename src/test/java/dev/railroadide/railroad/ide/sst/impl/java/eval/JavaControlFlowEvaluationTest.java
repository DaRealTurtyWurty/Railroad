package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import dev.railroadide.railroad.ide.sst.request.api.DeadlineExceededException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.railroadide.railroad.ide.sst.impl.java.eval.SelectionTestSupport.evaluate;
import static dev.railroadide.railroad.ide.sst.impl.java.eval.SelectionTestSupport.value;
import static org.junit.jupiter.api.Assertions.*;

public class JavaControlFlowEvaluationTest {
    @Test
    public void supportsGroupedCasesFallThroughAndNestedYield() {
        String members = """
            static int f(int n) {
                int total = 0;
                switch (n) {
                    default: total = 3;
                    case 1: total += 2;
                    case 2: total++; break;
                    case 3: return -1;
                }
                return total;
            }
            """;
        assertEquals(631, value(members, "100 * f(0) + 10 * f(1) + f(2)"));
        assertEquals(8, value(members, """
            switch (f(1)) {
                case 2, 3 -> {
                    switch (f(2)) { case 1: yield 8; }
                    yield 9;
                }
                default -> throw new IllegalStateException();
            }
            """));
    }

    @Test
    public void promotesStandaloneNumericSwitchResultsWithoutRunningOtherArms() {
        assertEquals(0.5, value("", "(switch (1) { case 1 -> 1; default -> 2.5; }) / 2"));
        assertEquals(1.5f, value("", "(switch (2) { case 2 -> { yield 3; } default -> 1.0f / 0; }) / 2"));
        assertEquals(3L, value("", "(switch (2) { case 1 -> 0L; case 2 -> 3; default -> 1 / 0; }) + 0"));
        String members = """
            static byte f(int n) {
                byte result = switch (n) { case 1 -> 2; default -> { yield 3; } };
                return switch (n) { case 1 -> result; default -> 4; };
            }
            """;
        assertEquals((byte) 2, value(members, "f(1)"));
        assertEquals((byte) 4, value(members, "f(2)"));
    }

    @Test
    public void matchesNullExplicitlyAndUsesStringContent() {
        assertEquals(1, value("", "switch ((String) null) { case null -> 1; default -> 0; }"));
        assertEquals(2, value("", "switch (\"y\") { case \"x\" -> 0; case null, default -> 2; }"));
        assertEquals(3, value("static String key(String s) { return s + \"y\"; }",
            "switch (key(\"x\")) { case \"xy\" -> 3; default -> 0; }"));
        assertEquals(4, value("""
            static int f(String text) {
                try { return switch (text) { default -> 0; }; }
                catch (NullPointerException e) { return 4; }
            }
            """, "f(null)"));
    }

    @Test
    public void evaluatesPatternGuardsInTheirOwnScope() {
        String members = """
            record Pair(int x, int y) {}
            static int f(Object input) {
                return switch (input) {
                    case Pair(int x, int y) when x < y -> x;
                    case Pair(var x, var y) -> y;
                    case String s when s.length() > 1 -> s.length();
                    default -> -1;
                };
            }
            """;
        assertEquals(2, value(members, "f(new Pair(2, 5))"));
        assertEquals(4, value(members, "f(new Pair(6, 4))"));
        assertEquals(3, value(members, "f(\"abc\")"));
        assertEquals(-1, value(members, "f(\"x\")"));
    }

    @Test
    public void deconstructsThroughRecordAccessorsAndWrapsTheirJavaFailures() {
        String members = """
            record Entry(int n) {
                public int n() {
                    if (n < 0) throw new IllegalArgumentException("negative");
                    return n + 1;
                }
            }
            static int f(Entry entry) {
                try {
                    return switch (entry) { case Entry(int n) -> n; };
                } catch (MatchException failed) {
                    return -1;
                }
            }
            """;
        assertEquals(4, value(members, "f(new Entry(3))"));
        assertEquals(-1, value(members, "f(new Entry(-3))"));
    }

    @Test
    public void unboxesNullOperandsBeforeEvaluatingTheNextOperand() {
        String members = """
            static int run() {
                Integer n = null;
                int calls = 0;
                try { return n + 1 / ++calls; }
                catch (NullPointerException e) { return calls; }
            }
            """;
        assertEquals(0, value(members, "run()"));
        for (String operation : List.of("n + 1 / 0", "1 + n", "n == 1 ? 1 : 0", "-n", "n++", "n += 1 / 0")) {
            String source = members.replace("n + 1 / ++calls", operation);
            assertEquals(0, value(source, "run()"), operation);
        }

        assertEquals(true, value("", "(Integer) null == null"));
        assertEquals("null1", value("", "(Integer) null + \"1\""));
    }

    @Test
    public void handlesJavaAndExplicitExceptionsWithTheFirstMatchingHandler() {
        String members = """
            static String f(int x) {
                try {
                    if (x < 0) throw new IllegalArgumentException("negative");
                    if (x == 2) throw null;
                    return "" + (8 / x);
                } catch (ArithmeticException | IllegalArgumentException e) {
                    return e.getMessage();
                } catch (RuntimeException e) {
                    return "runtime";
                }
            }
            """;
        assertEquals("negative", value(members, "f(-1)"));
        assertEquals("/ by zero", value(members, "f(0)"));
        assertEquals("8", value(members, "f(1)"));
        assertEquals("runtime", value(members, "f(2)"));
        assertEquals(2, value("""
            static int f() {
                try { throw new AssertionError("failed"); }
                catch (Exception e) { return 1; }
                catch (Error e) { return 2; }
            }
            """, "f()"));
    }

    @Test
    public void catchesSourceExceptionsAndReportsTheThrowSite() {
        String members = """
            static class Problem extends RuntimeException {
                Problem(String message) { super(message); }
            }
            static int fail() { throw new Problem("bad"); }
            static String inspect() {
                try { return "" + fail(); }
                catch (Problem problem) { return problem.getMessage(); }
            }
            """;
        assertEquals("bad", value(members, "inspect()"));
        EvaluationException failure = assertThrows(EvaluationException.class, () -> value(members, "fail()"));
        assertEquals(Kind.THROWN, failure.kind());
        assertTrue(failure.getMessage().contains("bad"));
        CodeLocation location = failure.location();
        assertNotNull(location);
        assertEquals("throw new Problem(\"bad\");", location.unit().text().substring(location.start(), location.end()));
    }

    @Test
    public void finallyRunsOnRethrowAndCanReplaceAJavaCompletion() {
        assertEquals(12, value("""
            static int f() {
                int n = 0;
                try {
                    try { throw new IllegalArgumentException(); }
                    catch (IllegalArgumentException e) { n++; throw e; }
                    finally { n = n * 10; }
                } catch (Exception e) { n += 2; }
                return n;
            }
            """, "f()"));
        assertEquals(7, value("static int f() { try { return 1; } finally { return 7; } }", "f()"));
        assertEquals(8, value("static int f() { try { throw null; } finally { return 8; } }", "f()"));
        assertEquals(13, value("""
            static int f() {
                int n = 0;
                outer: for (int i = 0; i < 4; i++) {
                    try {
                        if (i == 0) continue;
                        if (i == 2) break outer;
                        n += 10;
                    } finally { n++; }
                }
                return n;
            }
            """, "f()"));
    }

    @Test
    public void closesSourceResourcesInReverseOrderAndPreservesThePrimaryFailure() {
        String members = """
            static int order;
            static class Resource implements AutoCloseable {
                int index;
                Resource(int index) { this.index = index; }
                public void close() {
                    order = order * 10 + index;
                    if (index == 3) throw new IllegalStateException("close");
                }
            }
            static int ordered() {
                try (Resource a = new Resource(1); Resource b = new Resource(2)) { order = 4; }
                return order;
            }
            static String fail() {
                try (Resource r = new Resource(3)) { throw new IllegalArgumentException("body"); }
                catch (IllegalArgumentException e) { return e.getMessage() + e.getSuppressed().length; }
            }
            """;
        assertEquals(421, value(members, "ordered()"));
        assertEquals("body1", value(members, "fail()"));
    }

    @Test
    public void neitherCatchNorFinallyCanSwallowEvaluationFailures() {
        String members = """
            static int f() {
                try { while (true) {} }
                catch (Throwable ignored) { return 1; }
                finally { return 2; }
            }
            """;
        EvaluationException failure = assertThrows(EvaluationException.class, () -> value(members, "f()"));
        assertEquals(Kind.LIMIT_EXCEEDED, failure.kind());
        EvaluationException denied = assertThrows(EvaluationException.class,
            () -> value(members.replace("while (true) {}", "return (int) System.nanoTime();"), "f()"));
        assertEquals(Kind.UNSUPPORTED, denied.kind());
        for (CancellationException signal : List.of(new CancellationException(), new DeadlineExceededException())) {
            var polls = new AtomicInteger();
            CancellationException actual = assertThrows(CancellationException.class,
                () -> evaluate(members, "f()", () -> {
                    if (polls.incrementAndGet() == 40)
                        throw signal;
                }));

            assertSame(signal, actual);
        }
    }
}
