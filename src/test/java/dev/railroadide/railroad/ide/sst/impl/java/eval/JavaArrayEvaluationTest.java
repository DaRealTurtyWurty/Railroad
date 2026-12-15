package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult.Kind;
import org.junit.jupiter.api.Test;

import static dev.railroadide.railroad.ide.sst.impl.java.eval.SelectionTestSupport.value;
import static org.junit.jupiter.api.Assertions.*;

public class JavaArrayEvaluationTest {
    @Test
    public void arraysKeepTheirComponentTypesAndDefaultValues() {
        assertEquals(2, value("", "new int[]{1, 2, 3}[1]"));
        assertEquals((byte) 127, value("", "new byte[]{127}[0]"));
        assertEquals('a', value("", "new char[]{97}[0]"));
        assertEquals(4L, value("", "new long[]{4}[0]"));
        assertEquals("rail", value("", "new String[]{\"rail\"}[0]"));
        assertEquals(false, value("", "(new boolean[1])[0]"));
        assertEquals(0.0, value("", "(new double[2][3])[1][2]"));
        assertNull(value("", "(new String[2])[1]"));
        assertNull(value("", "(new int[2][])[0]"));
        assertEquals(5, value("", "new int[2].length + new int[3].length"));
    }

    @Test
    public void elementAssignmentsPreserveAliasingAndEvaluateIndicesOnce() {
        String members = """
            static int run() {
                final int[] a = {1, 2};
                int[] b = a;
                int i = 0;
                b[i++] += 4;
                a[1] = b[0]++;
                return i * 100 + a[0] * 10 + b[1];
            }
            """;
        assertEquals(165, value(members, "run()"));
    }

    @Test
    public void enhancedForReadsTheCurrentElementOfEachRow() {
        String members = """
            static int run() {
                int[][] rows = {{1, 2}, {3}};
                int total = 0;
                for (int[] row : rows) {
                    for (var n : row) {
                        total += n;
                        if (n == 1) row[1] = 9;
                    }
                }
                return total;
            }
            """;
        assertEquals(13, value(members, "run()"));
    }

    @Test
    public void varargsPackOnlyTrailingValuesAndKeepExplicitArrays() {
        String members = """
            static long total(int seed, long... values) {
                long result = seed;
                for (long n : values) result += n;
                return result;
            }
            static void increment(int... values) { values[0]++; }
            static int run() {
                int[] a = {3};
                increment(a);
                return a[0];
            }
            """;
        assertEquals(1L, value(members, "total(1)"));
        assertEquals(6L, value(members, "total(1, 2, 3)"));
        assertEquals(6L, value(members, "total(1, new long[]{2, 3})"));
        assertEquals(4, value(members, "run()"));
    }

    @Test
    public void referenceVarargsDistinguishAnArrayFromASingleElement() {
        String members = """
            static int count(Object... values) {
                if (values == null) return -1;
                return values.length;
            }
            static int run() {
                Object item = new String[]{"a", "b"};
                return count(item);
            }
            """;
        assertEquals(2, value(members, "count(new String[]{\"a\", \"b\"})"));
        assertEquals(1, value(members, "count(new int[]{1, 2})"));
        assertEquals(1, value(members, "count((String) null)"));
        assertEquals(-1, value(members, "count((Object[]) null)"));
        assertEquals(1, value(members, "run()"));
    }

    @Test
    public void sourceArraysKeepTheirRuntimeTypeThroughARecordAndCovariantAssignment() {
        String members = """
            record Point(int x) {}
            record Group(Point... points) {}
            static int run() {
                Point[] points = {new Point(4)};
                Object[] objects = points;
                objects[0] = "wrong type";
                return points[0].x();
            }
            """;
        assertEquals(5, value(members, "new Group(new Point(4), new Point(5)).points()[1].x()"));
        assertEquals(4, value(members, "new Group(new Point[]{new Point(4)}).points()[0].x()"));
        assertThrown(ArrayStoreException.class, members, "run()");
    }

    @Test
    public void refusesUnknownComponentsAndMalformedDimensions() {
        assertEquals(Kind.UNKNOWN,
            assertThrows(EvaluationException.class, () -> value("", "new Missing[1].length")).kind());
        for (String invalid : new String[]{"new int[1][][2].length", "new int[2]{1}[0]", "new int[2L].length",
            "new int[(Object) 1].length", "((Object) new int[]{1})[0]"}) {
            assertEquals(Kind.UNSUPPORTED, assertThrows(EvaluationException.class, () -> value("", invalid)).kind());
        }
    }

    @Test
    public void arrayExceptionsFollowJavaEvaluationOrder() {
        assertThrown(ArrayIndexOutOfBoundsException.class, "", "new int[]{1}[1]");
        assertThrown(NegativeArraySizeException.class, "", "new int[0][-1]");
        assertThrown(ArithmeticException.class, "", "new int[-1][1 / 0]");
        assertThrown(NullPointerException.class, "", "new int[(Integer) null].length");
        assertThrown(NullPointerException.class, "static int run() { int[] a = null; return a[0]; }", "run()");
        assertThrown(ArithmeticException.class, "static int run() { int[] a = {}; return a[0] = 1 / 0; }", "run()");
        assertThrown(ArrayIndexOutOfBoundsException.class,
            "static int run() { int[] a = {}; return a[0] += 1 / 0; }", "run()");
    }

    @Test
    public void chargesEveryArrayAndSubarrayBeforeAllocation() {
        for (String expression : new String[]{"new int[2147483647]", "new int[400][400]", "new int[60000][0]"}) {
            EvaluationException exceeded = assertThrows(EvaluationException.class, () -> value("", expression),
                expression);
            assertEquals(Kind.LIMIT_EXCEEDED, exceeded.kind(), expression);
        }

        String members = "static int run() { int[] a = new int[60000]; int[] b = new int[60000]; return 0; }";
        assertEquals(Kind.LIMIT_EXCEEDED,
            assertThrows(EvaluationException.class, () -> value(members, "run()")).kind());
        assertEquals(7, value("", "new int[]{7}[0]"));
    }

    private static void assertThrown(Class<? extends Throwable> type, String members, String expression) {
        EvaluationException failure = assertThrows(EvaluationException.class, () -> value(members, expression));
        assertEquals(Kind.THROWN, failure.kind(), failure::getMessage);
        assertInstanceOf(type, failure.thrown());
    }
}
