package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.CompiledJava;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.project.JavaJdkSymbolIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class JavaScalarSemanticsTest {
    private static final JavaJdkSymbolIndex JDK = JavaJdkSymbolIndex.fromCurrentRuntime();

    @Test
    public void promotesBothOperandsBeforeComparing(@TempDir Path directory) {
        compare(directory,
            "return 1L == 1.5d;",
            "return 1L != 1.5d;",
            "return 16777217 == 16777216f;",
            "return 16777217 != 16777216f;",
            "return 9_007_199_254_740_993L == 9_007_199_254_740_992L;",
            "double nan = 0.0 / 0.0; return nan == nan;",
            "return -0.0d == 0.0f;",
            "return 'a' == 97L;",
            "Integer a = 500; Integer b = 500; return a == b;",
            "Integer a = 500; return a == 500;",
            "Integer a = 500; Integer b = 500; return a == +b;",
            "return (true ? 1 : 1.5) + 2 == (true ? 1 : 1.5) + 2;",
            "Integer a = 500; Integer b = a; return a == b;");
    }

    @Test
    public void distinguishesStringConstantsFromNewStrings(@TempDir Path directory) {
        compare(directory,
            "return new String(\"x\") == new String(\"x\");",
            "return \"x\" == \"x\";",
            "return \"\\u0078\" == \"x\";",
            "return \"ab\" == \"a\" + \"b\";",
            "return \"a3\" == \"a\" + (1 + 2);",
            "return \"null3\" == \"\" + null + 3;",
            "final String x = \"b\"; return \"a\" + x == \"ab\";",
            "String x = \"b\"; return \"a\" + x == \"ab\";",
            "String x = null; return x + 3;",
            "String x = null; x += 3; return x;",
            "return \"x\" + null;",
            "return switch (new String(\"x\")) { case \"x\" -> 1; default -> 2; };");
    }

    @Test
    public void preservesPromotionsAndNarrowing(@TempDir Path directory) {
        compare(directory,
            "return 2147483647 + 1;",
            "return -2147483648 / -1;",
            "return -9223372036854775808L;",
            "return 0xffff_ffff;",
            "return 0xffff_ffff_ffff_ffffL;",
            "return 0x1.8p+1f;",
            "return -7 % 3;",
            "return 1.0 / -0.0;",
            "return -0.0f;",
            "return -1 >>> 33L;",
            "return 1L << 65;",
            "return 'a' + (byte) 1;",
            "byte x = 127; x += 1; return x;",
            "char c = 65535; return ++c;",
            "return (char) -1;",
            "return (long) (0.0 / 0.0);",
            "return (int) 1e100;",
            "return false ? (byte) 1 : 9;",
            "return true ? 2 + 3 : (byte) 1;",
            "return true ? (byte) 1 : 1 / 0;",
            "return true ? (byte) 1 : (short) 2;",
            "return true ? (byte) 1 : (char) 2;",
            "return true ? 16777217 : 0f;",
            "return true ? 1L : 1.5;");
    }

    @Test
    public void respectsNullUnboxingAndEvaluationOrder(@TempDir Path directory) {
        compare(directory,
            "Integer n = null; return n == null;",
            "Integer n = null; return n == 1;",
            "Integer n = null; return n == 1 / 0;",
            "Integer n = null; return n + 1 / 0;",
            "Integer n = null; return true ? n : 1;",
            "Boolean flag = null; return flag ? 1 : 2;",
            "Boolean flag = null; return flag && true;",
            "return false && 1 / 0 > 0;",
            "return true || 1 / 0 > 0;",
            "return true ? 1 : 1 / 0;",
            "int n = 1; return n++ + ++n;",
            "int zero = 0; return 1 % zero;",
            "Object x = 1; return (double) x;",
            "Object x = 1; return (String) x;");
    }

    private static void compare(Path directory, String... bodies) {
        var source = new StringBuilder("public class Example {\n");
        var run = new StringBuilder("public static String run() { StringBuilder results = new StringBuilder();\n");
        for (int i = 0; i < bodies.length; i++) {
            source.append("static Object test").append(i).append("() { ").append(bodies[i]).append(" }\n");
            run.append("""
                try {
                    Object value = test%d();
                    results.append(value == null ? "null" : value.getClass().getName() + " " + value);
                } catch (RuntimeException failure) {
                    results.append(failure.getClass().getName());
                }
                results.append('\\n');
                """.formatted(i));
        }

        String text = source.append(run).append("return results.toString(); } }").toString();
        String[] expected = CompiledJava.run(directory, Map.of("Example.java", text), "Example").split("\n");
        var unit = new SourceUnit(Path.of("Example.java"), text, JavaSemanticAnalyzer.analyzeFacts(text, JDK), true);
        var interpreter = new JavaInterpreter(_ -> null);
        SourceClass type = interpreter.classes().load(unit).getFirst();
        interpreter.begin(() -> {
        });

        for (int i = 0; i < bodies.length; i++) {
            String actual;
            try {
                Object value = interpreter.invoke(type.methods().get(i), null, List.of());
                actual = value == null ? "null" : value.getClass().getName() + " " + value;
            } catch (EvaluationException failure) {
                if (failure.thrown() == null)
                    throw failure;

                actual = failure.thrown().getClass().getName();
                CodeLocation location = failure.location();
                assertNotNull(location);
                assertTrue(bodies[i].contains(text.substring(location.start(), location.end())), bodies[i]);
            }

            assertEquals(expected[i], actual, bodies[i]);
        }
    }
}
