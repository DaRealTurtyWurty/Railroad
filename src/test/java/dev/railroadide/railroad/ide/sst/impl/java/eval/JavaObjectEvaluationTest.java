package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.CompiledJava;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static dev.railroadide.railroad.ide.sst.impl.java.eval.SelectionTestSupport.evaluate;
import static dev.railroadide.railroad.ide.sst.impl.java.eval.SelectionTestSupport.value;
import static org.junit.jupiter.api.Assertions.*;

public class JavaObjectEvaluationTest {
    @TempDir
    public Path directory;

    @Test
    public void constructorChainingInstanceBlocksSuperAndVirtualDispatchFollowJavaOrder() {
        compare("""
            static String trace = "";
            static class Parent {
                int n = 3;
                Parent(int x) { trace += "P" + read(); n = x; }
                int read() { return n; }
            }
            static class Child extends Parent {
                int n = 5;
                { trace += "I" + n; }
                Child() { this(7); trace += "C"; }
                Child(int x) { super(x); n++; }
                int read() { return super.read() + n; }
                void add(int x) { this.n += x; }
            }
            public static String run() {
                Child child = new Child();
                Parent parent = child;
                child.add(4);
                return trace + ":" + parent.read() + ":" + parent.n + ":" + child.n;
            }
            """);
    }

    @Test
    public void evaluatesDefaultMethodsGenericOverridesAndBoundedTypeVariables() {
        compare("""
            interface Op<T> {
                int apply(T value);
                default int twice(T x) { return apply(x) * 2; }
            }
            static class Length implements Op<String> {
                public int apply(String value) { return value.length(); }
            }
            static class Box<T> {
                final T item;
                Box(T item) { this.item = item; }
                T get() { return item; }
            }
            static <T extends Number> int integer(T value) { return value.intValue(); }
            static <T> T identity(T input) { return input; }
            public static String run() {
                Op<String> op = new Length();
                Box<String> box = new Box<>("abc");
                return identity(box.get()) + ":" + op.twice(box.get()) + ":" + integer(42L);
            }
            """);
    }

    @Test
    public void boundedGenericOverloadsVarargsAndFunctionalDefaultsUseSourceTypes() {
        compare("""
            interface Action {
                int perform(int n);
                default int twice(int n) { return perform(perform(n)); }
            }
            static String choose(Object x) { return "object"; }
            static <T extends Number> String choose(T x) { return "number"; }
            static <T extends Number> int sum(T... values) {
                int result = 0;
                for (T value : values) result += value.intValue();
                return result;
            }
            public static String run() {
                Action action = n -> n + 1;
                Object token = new Object();
                return choose(3) + ":" + choose(token) + ":" + sum(2, 3) + ":" + action.twice(4)
                    + ":" + token.equals(new Object());
            }
            """);
    }

    @Test
    public void enumConstantsAreSingletonsAndMayOverrideMethods() {
        compare("""
            enum Mode {
                LOW(2), HIGH(5) { int score() { return super.score() * 2; } };
                final int n;
                Mode(int n) { this.n = n; }
                int score() { return n; }
            }
            public static String run() {
                Mode[] modes = Mode.values();
                modes[0] = Mode.HIGH;
                Mode high = Mode.valueOf("HIGH");
                return Mode.values()[0].name() + ":" + high.ordinal() + ":" + high.score()
                    + ":" + (high == Mode.HIGH) + ":" + Mode.LOW.compareTo(high);
            }
            """);
    }

    @Test
    public void recordCanonicalAndCompactConstructorsAndGeneratedMethods() {
        compare("""
            record Point(int x, int y) {
                Point { x = Math.abs(x); }
                Point(int x) { this(x, 2); }
                int sum() { return x + y; }
            }
            record Name(String text) {
                Name(String text) { this.text = text + "!"; }
            }
            public static String run() {
                Point point = new Point(-3);
                return point + ":" + point.x() + ":" + point.sum() + ":" + point.equals(new Point(3, 2))
                    + ":" + point.hashCode() + ":" + new Name("hello").text();
            }
            """);
    }

    @Test
    public void initializesStaticsOnceInDeclarationOrderAndKeepsConstantsPassive() {
        compare("""
            static String trace = "";
            static int mark(int value) { trace += value; return value; }
            static class Parent { static int first = mark(1); }
            static class Child extends Parent {
                static final int CONSTANT = 8;
                static int x = mark(2);
                static { x += mark(3); }
                static int y = mark(4) + x;
                static { x++; }
            }
            public static String run() {
                int n = Child.CONSTANT;
                String before = trace;
                int a = Child.y;
                Child.x += 10;
                return before + ":" + n + ":" + trace + ":" + Child.x + ":" + a + ":" + Child.y;
            }
            """);
    }

    @Test
    public void previewsAreDetachedBoundedAndNeverInvokeProjectToString() {
        EvaluationResult.Value node = evaluate("""
            static class Link {
                Link next = this;
                int n = 3;
                public String toString() { while (true) {} }
            }
            """, "new Link()");
        assertEquals("Sample.Link", node.type());
        assertEquals(new EvaluationResult.Preview("{next=<cycle>, n=3}"), node.value());
        EvaluationResult.Value array = evaluate("", "new int[500]");
        assertEquals("int[]", array.type());
        String text = assertInstanceOf(EvaluationResult.Preview.class, array.value()).text();
        assertTrue(text.startsWith("[0, 0, "));
        assertTrue(text.endsWith("…]"));
        assertEquals(new EvaluationResult.Preview("{x=2, y=4}"),
            value("record Point(int x, int y) {}", "new Point(2, 4)"));
    }

    @Test
    public void failedClassInitializationIsNotRetried() {
        compare("""
            static int attempts;
            static class Broken {
                static int state = fail();
                static int fail() { attempts++; throw new IllegalStateException("broken"); }
            }
            public static String run() {
                String result;
                try { result = "unexpected" + Broken.state; }
                catch (ExceptionInInitializerError e) { result = e.getCause().getMessage(); }
                try { result += Broken.state; }
                catch (NoClassDefFoundError e) { result += ":" + attempts; }
                return result;
            }
            """);
    }

    @Test
    public void sourceOverloadsUseDeclaredTypesAndFixedArityBeforeVarargs() {
        compare("""
            static int pick(Object value) { return 1; }
            static int pick(String value) { return 2; }
            static int pick(int... values) { return 3; }
            static int pick(long value) { return 4; }
            static int pick(Integer value) { return 5; }
            public static String run() {
                Object text = "a";
                Integer boxed = 1;
                return "" + pick(text) + pick("a") + pick(1, 2) + pick(1) + pick(boxed);
            }
            """);
    }

    @Test
    public void overloadsRespectDeclaredLibrarySupertypesEvenForNullAndBoxedValues() {
        compare("""
            static int text(CharSequence value) { return 1; }
            static int text(String value) { return 2; }
            static int number(Number value) { return 3; }
            static int number(Integer value) { return 4; }
            static int error(Exception value) { return 5; }
            static int error(IllegalArgumentException value) { return 6; }
            static int unbox(Number... values) { return 7; }
            static int unbox(int value) { return 8; }
            public static String run() {
                CharSequence word = "a";
                Number count = 1;
                RuntimeException cause = new IllegalArgumentException();
                return "" + text(word) + text((CharSequence) null) + number(count) + number((Integer) count)
                    + error(cause) + error(new IllegalArgumentException()) + unbox(count);
            }
            """);
    }

    @Test
    public void explicitSuperCallsUseDeclaredTypesAndNullUnboxingIsCatchable() {
        compare("""
            static class Base {
                int choice;
                Base(String text) { choice = 1; }
                Base(Object value) { choice = 2; }
            }
            static class Child extends Base {
                Child(Object value) { super(value); }
            }
            static int unbox(int n) { return n; }
            public static String run() {
                Integer input = null;
                int result;
                try { result = unbox(input); }
                catch (NullPointerException e) { result = 3; }
                return new Child("hello").choice + ":" + result;
            }
            """);
    }

    @Test
    public void nestedAndAnonymousClassesKeepTheirEnclosingReceiver() {
        compare("""
            interface Action { int run(); }
            static class Outer {
                int x = 2;
                class Inner { int value() { return Outer.this.x; } }
                Action action(int y) {
                    return new Action() { public int run() { return x + y; } };
                }
                int value() { return new Inner().value() + action(3).run(); }
            }
            public static String run() { return "value=" + new Outer().value(); }
            """);
    }

    @Test
    public void concatenationCallsSourceToStringButPreviewingDoesNot() {
        assertEquals("name=Name[value=Alice]", value("record Name(String value) {}",
            "\"name=\" + new Name(\"Alice\")"));
        assertEquals("x=custom", value("static class Item { public String toString() { return \"custom\"; } }",
            "\"x=\" + new Item()"));
    }

    @Test
    public void initializationAndConstructionCannotEscapeTheExecutionBoundary() {
        assertEquals(EvaluationResult.Kind.UNSUPPORTED, assertThrows(EvaluationException.class, () -> value("""
            static class Task { static { System.nanoTime(); } }
            """, "new Task()")).kind());
        assertEquals(EvaluationResult.Kind.LIMIT_EXCEEDED, assertThrows(EvaluationException.class, () -> value("""
            static class Recursive { Recursive child = new Recursive(); }
            """, "new Recursive()")).kind());
    }

    private void compare(String members) {
        String source = "public class Sample { " + members + " }";
        String compiled = CompiledJava.run(directory, Map.of("Sample.java", source), "Sample");
        assertEquals(compiled, value(members, "run()"));
    }
}
