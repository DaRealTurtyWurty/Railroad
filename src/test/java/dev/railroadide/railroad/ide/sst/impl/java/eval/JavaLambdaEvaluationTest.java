package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import org.junit.jupiter.api.Test;

import static dev.railroadide.railroad.ide.sst.impl.java.eval.SelectionTestSupport.value;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class JavaLambdaEvaluationTest {
    @Test
    public void lambdasKeepTheirOwnCapturedScopesAfterTheDeclaringCallReturns() {
        assertEquals(25, value("""
            interface Operation { int apply(int input); }
            static Operation add(int offset) { return n -> n + offset; }
            static int go() {
                Operation one = add(1);
                Operation two = add(2);
                return one.apply(10) + two.apply(12);
            }
            """, "go()"));
    }

    @Test
    public void sourceInterfaceCanHaveGenericParametersAndDefaultMethods() {
        assertEquals(8, value("""
            interface Mapper<T, R> {
                R transform(T input);
                default int unused() { return 0; }
            }
            static int go() {
                Mapper<String, Integer> mapper = text -> text.length();
                return mapper.transform("Railroad");
            }
            """, "go()"));
    }

    @Test
    public void primitiveFunctionalInterfacesConvertArgumentsBeforeEvaluatingTheBody() {
        assertEquals(3_000_000_000L, value("""
            static long go() {
                java.util.function.LongUnaryOperator twice = number -> number * 2;
                return twice.applyAsLong(1_500_000_000);
            }
            """, "go()"));
        assertEquals(9, value("""
            static int go() {
                java.util.function.IntBinaryOperator sum = (left, right) -> {
                    int total = left + right;
                    return total;
                };
                java.util.function.IntPredicate positive = n -> n > 0;
                return positive.test(1) ? sum.applyAsInt(4, 5) : 0;
            }
            """, "go()"));
    }

    @Test
    public void staticReferencesAndInlineLambdasWorkAsSourceMethodArguments() {
        String members = """
            interface Operation { int run(int x); }
            static int twice(int x) { return x * 2; }
            static int apply(Operation op) { return op.run(4); }
            """;
        assertEquals(8, value(members, "apply(Sample::twice)"));
        assertEquals(7, value(members, "apply(n -> n + 3)"));
    }

    @Test
    public void overloadResolutionUsesTheFunctionalParameterTypeEvenForTheSameRuntimeValue() {
        assertEquals(1221, value("""
            interface Score { int score(Object input); }
            interface Mapper<T> { int score(T input); }
            static int score(Object input) { return 1; }
            static int score(String input) { return 2; }
            static int go() {
                Score object = Sample::score;
                Mapper<String> string = Sample::score;
                java.util.function.Function<String, Integer> function = Sample::score;
                java.util.function.Function<Object, Integer> erased = Sample::score;
                return 1000 * object.score("a") + 100 * string.score("a")
                    + 10 * function.apply("a") + erased.apply("a");
            }
            """, "go()"));
    }

    @Test
    public void voidBodiesCanUpdateCapturedObjectsAndSourceInterfacesCanInheritTheSam() {
        assertEquals(10, value("""
            interface Twice extends java.util.function.IntUnaryOperator {}
            static class Box {
                int n;
                void add(int amount) { n += amount; }
            }
            static int go() {
                Box box = new Box();
                java.util.function.IntConsumer add = box::add;
                Runnable increment = () -> { box.n++; };
                Twice doubleIt = value -> value * 2;
                add.accept(4);
                increment.run();
                return doubleIt.applyAsInt(box.n);
            }
            """, "go()"));
    }

    @Test
    public void boundReferencesCaptureTheReceiverOnceAndLambdasRetainThis() {
        assertEquals(10, value("""
            static class Box {
                int n;
                Box(int n) { this.n = n; }
                int read() { return n; }
                java.util.function.IntSupplier reader() { return () -> this.n; }
            }
            static int go() {
                Box box = new Box(4);
                java.util.function.IntSupplier read = box::read;
                java.util.function.IntSupplier lambda = box.reader();
                box.n = 5;
                box = new Box(10);
                return read.getAsInt() + lambda.getAsInt();
            }
            """, "go()"));
    }

    @Test
    public void constructorAndUnboundReferencesUseSourceMethods() {
        assertEquals(7, value("""
            static class Box {
                final int n;
                Box(int n) { this.n = n; }
                int read() { return n; }
            }
            static int go() {
                java.util.function.IntFunction<Box> box = Box::new;
                java.util.function.ToIntFunction<Box> read = Box::read;
                return read.applyAsInt(box.apply(7));
            }
            """, "go()"));
        assertEquals(4, value("""
            record Point(int x) {}
            static int go() {
                java.util.function.IntFunction<Point> point = Point::new;
                java.util.function.ToIntFunction<Point> coordinate = Point::x;
                return coordinate.applyAsInt(point.apply(4));
            }
            """, "go()"));
        assertEquals(6, value("""
            static int go() {
                java.util.function.IntFunction<int[]> create = int[]::new;
                return create.apply(6).length;
            }
            """, "go()"));
    }

    @Test
    public void exactLibraryReferencesUseTheSameOperationsAsDirectCalls() {
        assertEquals(11, value("""
            static int go() {
                java.util.function.ToIntFunction<String> length = String::length;
                java.util.function.IntSupplier bound = "abc"::length;
                java.util.function.IntUnaryOperator abs = Math::abs;
                return length.applyAsInt("hello") + bound.getAsInt() + abs.applyAsInt(-3);
            }
            """, "go()"));
    }

    @Test
    public void nullReceiverFailsWhenTheReferenceIsCreated() {
        EvaluationException failure = assertThrows(EvaluationException.class, () -> value("""
            static int go() {
                String text = null;
                java.util.function.IntSupplier size = text::length;
                return 1;
            }
            """, "go()"));
        assertEquals(Kind.THROWN, failure.kind());
    }

    @Test
    public void referencesCannotReachUnauditedLibraryOperationsOrDefaultCallbacks() {
        assertThrows(EvaluationException.class, () -> value("""
            static String go() {
                java.util.function.Supplier<String> operation = System::lineSeparator;
                return operation.get();
            }
            """, "go()"));
        assertThrows(EvaluationException.class, () -> value("""
            static boolean go() {
                java.util.function.IntPredicate predicate = n -> n == 3;
                return predicate.negate().test(3);
            }
            """, "go()"));
    }

    @Test
    public void capturedVariablesCannotBeAssignedAndRecursionUsesTheRequestDepthBudget() {
        assertThrows(EvaluationException.class, () -> value("""
            static int go() {
                int captured = 1;
                java.util.function.IntSupplier counter = () -> ++captured;
                return counter.getAsInt();
            }
            """, "go()"));
        EvaluationException failure = assertThrows(EvaluationException.class, () -> value("""
            interface Recursive { int run(Recursive self); }
            static int go() {
                Recursive loop = self -> self.run(self);
                return loop.run(loop);
            }
            """, "go()"));
        assertEquals(Kind.LIMIT_EXCEEDED, failure.kind());
    }
}
