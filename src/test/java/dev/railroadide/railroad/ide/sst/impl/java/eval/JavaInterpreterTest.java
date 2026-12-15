package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.project.JavaJdkSymbolIndex;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

public class JavaInterpreterTest {
    private static final JavaJdkSymbolIndex JDK = JavaJdkSymbolIndex.fromCurrentRuntime();

    @Test
    public void followsJavasRulesForNumbers() {
        assertEquals(3, run("return 7 / 2;"));
        assertEquals(3.5F, run("return 7 / 2F;"));
        assertEquals(-2, run("return -7 % 5;"));
        assertEquals((byte) -126, run("byte b = 127; b += 3; return b;"));
        assertEquals('b', run("char c = 'a'; c++; return c;"));
        assertEquals(98, run("return 'a' + 1;"));
        assertEquals("a1.5true", run("return \"a\" + 1.5F + true;"));
        assertEquals(1.0F, run("float f = 1; return f;"));
        assertEquals(2.0, run("return true ? 2 : 1.0;"));
        assertEquals(-1 >>> 28, run("return -1 >>> 28;"));
        assertEquals(0x7fL, run("return 0x7fL;"));
        assertEquals(1_000_000, run("return 1_000_000;"));
        assertEquals(Integer.MIN_VALUE, run("return -2147483648;"));
        assertEquals((int) 1.9e10, run("return (int) 1.9e10;"));
        assertEquals("line\n", run("return \"\"\"\n            line\n            \"\"\";"));
    }

    @Test
    public void runsLoopsSwitchesAndExceptions() {
        assertEquals(10, run("int sum = 0; for (int i = 0, j = 4; i <= j; i++) sum += i; return sum;"));
        assertEquals(6, run("""
            int found = 0;
            outer:
            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < 5; j++) {
                    if (j == 3) continue outer;
                    if (i == 2) break outer;
                    found++;
                }
            }
            return found;"""));
        assertEquals(3, run("int i = 0; do { i++; } while (i < 3); return i;"));
        assertEquals("two", run("""
            String text = switch (2) { case 1 -> "one"; case 2, 3 -> { yield "two"; } default -> "many"; };
            return text;"""));
        assertEquals(5,
            run("int r = 0; switch (1) { case 1: r += 2; case 2: r += 3; break; case 3: r = 9; } return r;"));
        assertEquals("caught / by zero, finally", run("""
            String log = "";
            try {
                int zero = 0;
                log += 1 / zero;
            } catch (IllegalStateException | ArithmeticException e) {
                log += "caught " + e.getMessage();
            } finally {
                log += ", finally";
            }
            return log;"""));
    }

    @Test
    public void createsObjectsEnumsAndRecords() {
        String types = """
            static class Base {
                int value = 1;
                Base() { value += 10; }
                int value() { return value; }
                String name() { return "base " + value(); }
            }

            static class Child extends Base {
                final int extra;
                Child(int extra) { super(); this.extra = extra; }
                @Override int value() { return super.value() + extra; }
            }

            enum Size {
                SMALL(1), LARGE(5) { @Override int weight() { return 50; } };
                final int amount;
                Size(int amount) { this.amount = amount; }
                int weight() { return amount * 2; }
            }

            record Point(int x, int y) {
                Point { if (x < 0) throw new IllegalArgumentException("negative"); }
                int sum() { return x + y(); }
            }
            """;
        assertEquals("base 14", run("return new Child(3).name();", types));
        assertEquals("[2, 50] LARGE 1", run(
            "return java.util.Arrays.toString(new int[] {Size.SMALL.weight(), Size.LARGE.weight()}) + \" \""
                + " + Size.valueOf(\"LARGE\") + \" \" + Size.LARGE.ordinal();",
            types));
        assertEquals(true, run("return new java.util.HashSet<>(java.util.List.of(new Point(1, 2))).contains("
            + "new Point(1, 2)) && new Point(3, 4).sum() == 7;", types));
        EvaluationException problem = assertThrows(EvaluationException.class, () -> run("return new Point(-1, 0);",
            types));
        assertInstanceOf(IllegalArgumentException.class, problem.thrown());
        assertEquals(2, run("java.util.Set<Size> sizes = java.util.EnumSet.allOf(Size.class); return sizes.size();",
            types));
    }

    @Test
    public void runsLambdasAndMethodReferencesThroughLibraryCode() {
        assertEquals(List.of(2, 4, 6), run("""
            java.util.function.IntUnaryOperator twice = x -> x * 2;
            return java.util.stream.IntStream.rangeClosed(1, 3).map(twice).boxed().toList();"""));
        assertEquals("A-B", run("""
            return java.util.List.of("a", "b").stream().map(String::toUpperCase)
                .collect(java.util.stream.Collectors.joining("-"));"""));
        assertEquals(3, run("""
            int[] count = {0};
            Runnable increment = new Runnable() {
                @Override
                public void run() { count[0]++; }
            };
            for (int i = 0; i < 3; i++) increment.run();
            return count[0];"""));
        assertEquals(7, run("""
            java.util.function.Supplier<StringBuilder> make = StringBuilder::new;
            return make.get().append("seven").append(2).length() + 1;"""));
    }

    @Test
    public void rejectsParallelLibraryCallbacksBeforeTheyRun() {
        for (String call : List.of(
            "java.util.Arrays.parallelSetAll(new int[2], i -> i)",
            "java.util.Arrays.parallelSort(new String[]{\"b\", \"a\"}, (a, b) -> a.compareTo(b))",
            "java.util.Arrays.parallelPrefix(new int[]{1, 2}, (a, b) -> a + b)",
            "java.util.stream.IntStream.of(1).parallel().sum()",
            "java.util.List.of(1).parallelStream().count()")) {
            EvaluationException problem = assertThrows(EvaluationException.class, () -> run(call + "; return 0;"),
                call);
            assertNull(problem.thrown(), call);
            assertTrue(problem.getMessage().startsWith("parallel"), problem::getMessage);
        }

        assertEquals(3, run("int[] a = new int[3]; java.util.Arrays.setAll(a, i -> i + 1); return a[2];"));
    }

    @Test
    public void refusesCodeThatCouldReachOutsideTheModel() {
        for (String code : List.of("System.exit(1); return 0;", "return new java.io.File(\"x\").exists();",
            "return Thread.currentThread();", "return \"x\".getClass();")) {
            EvaluationException problem = assertThrows(EvaluationException.class, () -> run(code), code);
            assertNull(problem.thrown(), code);
        }
    }

    @Test
    public void reportsWhereUnsupportedCodeIs() {
        EvaluationException problem = assertThrows(EvaluationException.class, () -> run("""
            int a = 1;
            Object b = new Object() {}.hashCode();
            return unknownMethod(a);"""));

        assertNull(problem.thrown());
        assertEquals(7, problem.location().line());
        assertTrue(problem.getMessage().contains("unknownMethod"), problem.getMessage());
    }

    @Test
    public void stopsWhenTheRunIsNoLongerWantedOrTooLong() {
        int[] checks = {0};

        assertThrows(CancellationException.class, () -> run("while (true) { }", "", () -> {
            if (++checks[0] > 3)
                throw new CancellationException();
        }));

        EvaluationException deep = assertThrows(EvaluationException.class,
            () -> run("return depth(0);", "static int depth(int n) { return depth(n + 1); }"));
        assertTrue(deep.getMessage().contains("nested too deeply"), deep.getMessage());
        EvaluationException large = assertThrows(EvaluationException.class,
            () -> run("return new long[100_000][100_000];"));
        assertTrue(large.getMessage().contains("too much memory"), large.getMessage());
    }

    private static @Nullable Object run(String body) {
        return run(body, "");
    }

    private static @Nullable Object run(String body, String types) {
        return run(body, types, () -> {
        });
    }

    private static @Nullable Object run(String body, String types, Runnable check) {
        String text = "package example;\n\npublic class Example {\n    static Object run() {\n" + body
            + "\n    }\n\n" + types + "\n}\n";
        var unit = new SourceUnit(Path.of("Example.java"), text, JavaSemanticAnalyzer.analyzeFacts(text, JDK), true);
        var interpreter = new JavaInterpreter(_ -> null);
        SourceClass type = interpreter.classes().load(unit).getFirst();
        interpreter.begin(check);
        return interpreter.invoke(type.methods().getFirst(), null, List.of());
    }
}
