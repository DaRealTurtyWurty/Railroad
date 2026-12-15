package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.impl.java.JavaUnicodeEscapes;
import org.jspecify.annotations.Nullable;
import java.util.Locale;

/**
 * Java's rules for numbers, conversions and operators. Primitive values are held in their wrapper types.
 */
public final class Values {
    private Values() {
    }

    public static @Nullable Object assign(@Nullable Object value, @Nullable String type) {
        return assign(value, type, false);
    }

    /**
     * Applies assignment conversion to a scalar. Narrowing is allowed only for a representable constant
     * of type byte, short, char or int. Explicit casts and compound assignments use {@link #convert} instead.
     */
    public static @Nullable Object assign(@Nullable Object value, @Nullable String type, boolean constant) {
        if (!canAssign(value, type, constant))
            throw new IllegalArgumentException("Cannot assign "
                + (value == null ? "null" : value.getClass().getSimpleName()) + " to " + type);

        return convert(value, type);
    }

    public static boolean canAssign(@Nullable Object value, @Nullable String type, boolean constant) {
        return switch (type) {
            case "String", "java.lang.String" -> value == null || value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "double" -> isNumber(value);
            case "float" -> isNumber(value) && !(value instanceof Double);
            case "long" -> value instanceof Long || isInt(value);
            case "int" -> isInt(value);
            case "byte" -> value instanceof Byte || constant && fits(value, type);
            case "short" -> value instanceof Short || value instanceof Byte || constant && fits(value, type);
            case "char" -> value instanceof Character || constant && fits(value, type);
            case null, default -> false;
        };
    }

    private static boolean isInt(@Nullable Object value) {
        return value instanceof Integer || value instanceof Byte || value instanceof Short
            || value instanceof Character;
    }

    public static boolean canCast(@Nullable Object value, @Nullable String target) {
        return isNumber(value) ? isPrimitive(target) && !"boolean".equals(target) : canAssign(value, target, false);
    }

    public static boolean fits(@Nullable Object value, String type) {
        return isInt(value) && toInt(value) == toInt(convert(value, type));
    }

    /**
     * Converts a value to the type of the variable, parameter or result that receives it.
     *
     * @param value value to convert
     * @param type type name, or null when it isn't known
     * @return value of a primitive type when the type is one, otherwise the value itself
     * @throws NullPointerException if null is converted to a primitive type
     */
    public static @Nullable Object convert(@Nullable Object value, @Nullable String type) {
        if (type == null || !isPrimitive(type))
            return value;

        if (value instanceof Placeholder)
            return defaultValue(type);

        if (value == null)
            throw new NullPointerException("A " + type + " can't be null");

        if (type.equals("boolean"))
            return (Boolean) value;

        return switch (type) {
            case "float" -> value instanceof Float ? value : (Object) number(value).floatValue();
            case "int" -> value instanceof Integer ? value : (Object) toInt(value);
            case "double" -> number(value).doubleValue();
            case "long" -> number(value).longValue();
            case "short" -> (short) toInt(value);
            case "byte" -> (byte) toInt(value);
            case "char" -> value instanceof Character ? value : (Object) (char) toInt(value);
            default -> value;
        };
    }

    private static int toInt(Object value) {
        return number(value).intValue();
    }

    /**
     * A cast from a general reference to a primitive checks for that primitive's wrapper before unboxing.
     * For example, an Object holding an Integer can be cast to int but not directly to double.
     */
    public static @Nullable Object cast(@Nullable Object value, @Nullable String from, @Nullable String to) {
        if (value == null || value instanceof Placeholder || to == null)
            return convert(value, to);

        if (isString(to))
            return (String) value;

        String target = unboxed(to);
        if (target == null)
            return value;

        if ((!isPrimitive(to) || from != null && unboxed(from) == null)
            && !target.equals(unboxed(value.getClass().getName())))
            throw new ClassCastException(value.getClass().getName() + " cannot be cast to " + to);

        return convert(value, to);
    }

    public static boolean isString(@Nullable String type) {
        return "String".equals(type) || "java.lang.String".equals(type);
    }

    public static @Nullable String unboxed(@Nullable String type) {
        return switch (type) {
            case "Float", "java.lang.Float" -> "float";
            case "Integer", "java.lang.Integer" -> "int";
            case "Boolean", "java.lang.Boolean" -> "boolean";
            case "Double", "java.lang.Double" -> "double";
            case "Long", "java.lang.Long" -> "long";
            case "Character", "java.lang.Character" -> "char";
            case "Byte", "java.lang.Byte" -> "byte";
            case "Short", "java.lang.Short" -> "short";
            case null, default -> isPrimitive(type) ? type : null;
        };
    }

    /**
     * Returns whether a type name is one of Java's primitive types.
     *
     * @param type type name
     * @return whether it is primitive
     */
    public static boolean isPrimitive(@Nullable String type) {
        return type != null && primitive(type) != null;
    }

    /**
     * Finds the class of a primitive type.
     *
     * @param type type name
     * @return class such as {@code int.class}, or null for other types
     */
    public static @Nullable Class<?> primitive(String type) {
        return switch (type) {
            case "float" -> float.class;
            case "int" -> int.class;
            case "boolean" -> boolean.class;
            case "double" -> double.class;
            case "long" -> long.class;
            case "char" -> char.class;
            case "byte" -> byte.class;
            case "short" -> short.class;
            default -> null;
        };
    }

    /**
     * Returns what a field holds before anything is assigned to it.
     *
     * @param type type name, or null when it isn't known
     * @return zero, false or null
     */
    public static @Nullable Object defaultValue(@Nullable String type) {
        return switch (type) {
            case "float" -> 0F;
            case "int" -> 0;
            case "boolean" -> false;
            case "double" -> 0D;
            case "long" -> 0L;
            case "char" -> '\0';
            case "byte" -> (byte) 0;
            case "short" -> (short) 0;
            case null, default -> null;
        };
    }

    /**
     * Applies an operator to two values.
     *
     * @param operator operator such as {@code +}
     * @param left left operand
     * @param right right operand
     * @return result
     * @throws IllegalArgumentException if the operator doesn't accept the operands
     */
    public static Object apply(String operator, @Nullable Object left, @Nullable Object right) {
        switch (operator) {
            case "==", "!=" -> {
                if (left == null || right == null || !isNumber(left) && !isNumber(right)
                    && !(left instanceof Boolean) && !(right instanceof Boolean))
                    return operator.equals("==") ? left == right : left != right;
            }

            case "+" -> {
                if (left instanceof String || right instanceof String)
                    return String.valueOf(left) + right;
            }

            case "<<", ">>", ">>>" -> {
                if (left instanceof Float || left instanceof Double || right instanceof Float
                    || right instanceof Double)
                    throw new IllegalArgumentException("Shift operands must be integral");

                return shift(operator, number(left), number(right).longValue());
            }

            default -> {
            }
        }

        if (left instanceof Boolean first && right instanceof Boolean second)
            return switch (operator) {
                case "==" -> first.booleanValue() == second.booleanValue();
                case "!=" -> first.booleanValue() != second.booleanValue();
                case "&" -> first & second;
                case "|" -> first | second;
                case "^" -> first ^ second;
                default -> throw unsupported(operator, left, right);
            };

        Number first = number(left);
        Number second = number(right);
        if (first instanceof Double || second instanceof Double)
            return apply(operator, first.doubleValue(), second.doubleValue());

        if (first instanceof Float || second instanceof Float)
            return apply(operator, first.floatValue(), second.floatValue());

        if (first instanceof Long || second instanceof Long)
            return apply(operator, first.longValue(), second.longValue());

        return apply(operator, first.intValue(), second.intValue());
    }

    private static Object apply(String operator, float left, float right) {
        return switch (operator) {
            case "==" -> left == right;
            case "!=" -> left != right;
            case "+" -> left + right;
            case "-" -> left - right;
            case "*" -> left * right;
            case "/" -> left / right;
            case "%" -> left % right;
            case "<" -> left < right;
            case ">" -> left > right;
            case "<=" -> left <= right;
            case ">=" -> left >= right;
            default -> throw unsupported(operator, left, right);
        };
    }

    private static Object apply(String operator, double left, double right) {
        return switch (operator) {
            case "==" -> left == right;
            case "!=" -> left != right;
            case "+" -> left + right;
            case "-" -> left - right;
            case "*" -> left * right;
            case "/" -> left / right;
            case "%" -> left % right;
            case "<" -> left < right;
            case ">" -> left > right;
            case "<=" -> left <= right;
            case ">=" -> left >= right;
            default -> throw unsupported(operator, left, right);
        };
    }

    private static Object apply(String operator, int left, int right) {
        return switch (operator) {
            case "==" -> left == right;
            case "!=" -> left != right;
            case "+" -> left + right;
            case "-" -> left - right;
            case "*" -> left * right;
            case "/" -> left / right;
            case "%" -> left % right;
            case "<" -> left < right;
            case ">" -> left > right;
            case "<=" -> left <= right;
            case ">=" -> left >= right;
            case "&" -> left & right;
            case "|" -> left | right;
            case "^" -> left ^ right;
            default -> throw unsupported(operator, left, right);
        };
    }

    private static Object apply(String operator, long left, long right) {
        return switch (operator) {
            case "==" -> left == right;
            case "!=" -> left != right;
            case "+" -> left + right;
            case "-" -> left - right;
            case "*" -> left * right;
            case "/" -> left / right;
            case "%" -> left % right;
            case "<" -> left < right;
            case ">" -> left > right;
            case "<=" -> left <= right;
            case ">=" -> left >= right;
            case "&" -> left & right;
            case "|" -> left | right;
            case "^" -> left ^ right;
            default -> throw unsupported(operator, left, right);
        };
    }

    private static Object shift(String operator, Number left, long distance) {
        if (left instanceof Long value)
            return switch (operator) {
                case "<<" -> value << distance;
                case ">>" -> value >> distance;
                default -> value >>> distance;
            };

        int value = left.intValue();
        return switch (operator) {
            case "<<" -> value << distance;
            case ">>" -> value >> distance;
            default -> value >>> distance;
        };
    }

    /**
     * Applies an operator to one value.
     *
     * @param operator {@code -}, {@code +}, {@code !} or {@code ~}
     * @param value operand
     * @return result
     * @throws IllegalArgumentException if the operator doesn't accept the operand
     */
    public static Object apply(String operator, @Nullable Object value) {
        if (operator.equals("!") && value instanceof Boolean flag)
            return !flag;

        return switch (number(value)) {
            case Float number when operator.equals("-") -> -number;
            case Double number when operator.equals("-") -> -number;
            case Long number when operator.equals("-") -> -number;
            case Long number when operator.equals("~") -> ~number;
            case Integer number when operator.equals("-") -> -number;
            case Integer number when operator.equals("~") -> ~number;
            case Number number when operator.equals("+") -> number;
            default -> throw new IllegalArgumentException(operator + " can't be used here");
        };
    }

    /**
     * Returns whether a value is a number or a character.
     *
     * @param value value to check
     * @return whether it takes part in arithmetic
     */
    public static boolean isNumber(@Nullable Object value) {
        return value instanceof Number || value instanceof Character;
    }

    private static Number number(@Nullable Object value) {
        return switch (value) {
            case Character character -> (int) character;
            case Short number -> number.intValue();
            case Byte number -> number.intValue();
            case Number number -> number;
            case Placeholder _ -> 0;
            case null -> throw new NullPointerException("A number is null");

            default -> throw new IllegalArgumentException("A number is needed here");
        };
    }

    private static IllegalArgumentException unsupported(String operator, Object left, Object right) {
        return new IllegalArgumentException("%s can't be used on %s and %s".formatted(operator,
            left.getClass().getSimpleName(), right.getClass().getSimpleName()));
    }

    /**
     * Reads a literal.
     *
     * @param text literal as written in the source
     * @param negated whether this literal is the direct operand of unary minus
     * @return its value
     * @throws IllegalArgumentException if the text isn't a literal
     */
    public static @Nullable Object literal(String text, boolean negated) {
        text = JavaUnicodeEscapes.translate(text);
        switch (text) {
            case "null" -> {
                return null;
            }

            case "true" -> {
                return true;
            }

            case "false" -> {
                return false;
            }

            default -> {
            }
        }

        if (text.startsWith("\"\"\"") && text.endsWith("\"\"\"") && text.length() >= 6) {
            String content = text.substring(3, text.length() - 3);
            return content.substring(content.indexOf('\n') + 1).stripIndent().translateEscapes();
        }

        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\""))
            return text.substring(1, text.length() - 1).translateEscapes();

        if (text.length() >= 3 && text.startsWith("'") && text.endsWith("'")) {
            String character = text.substring(1, text.length() - 1).translateEscapes();
            if (character.length() != 1)
                throw new IllegalArgumentException("A character literal must contain one character");

            return character.charAt(0);
        }

        String digits = text.replace("_", "").toLowerCase(Locale.ROOT);
        boolean hexadecimal = digits.startsWith("0x");
        if (hexadecimal ? digits.contains("p") : digits.matches(".*[.fde].*")) {
            Number value = digits.endsWith("f") ? (Number) Float.valueOf(digits) : Double.valueOf(digits);
            int exponent = digits.indexOf(hexadecimal ? 'p' : 'e');
            if (!Double.isFinite(value.doubleValue()) || value.doubleValue() == 0
                && digits.substring(0, exponent < 0 ? digits.length() : exponent)
                    .matches(hexadecimal ? ".*[1-9a-f].*" : ".*[1-9].*"))
                throw new IllegalArgumentException("Floating-point literal is out of range");

            return value;
        }

        boolean isLong = digits.endsWith("l");
        if (isLong) {
            digits = digits.substring(0, digits.length() - 1);
        }

        long value;
        if (hexadecimal) {
            value = Long.parseUnsignedLong(digits.substring(2), 16);
        } else if (digits.startsWith("0b")) {
            value = Long.parseUnsignedLong(digits.substring(2), 2);
        } else if (digits.length() > 1 && digits.startsWith("0")) {
            value = Long.parseUnsignedLong(digits, 8);
        } else {
            value = Long.parseUnsignedLong(digits);
            // Decimal MIN_VALUE is legal only as the direct operand of unary minus.
            if (isLong
                ? value < 0 && !(negated && value == Long.MIN_VALUE)
                : value < 0 || value > Integer.MAX_VALUE + (negated ? 1L : 0L))
                throw new IllegalArgumentException("Decimal integer literal is out of range");
        }

        if (!isLong && (value >>> 32) != 0)
            throw new IllegalArgumentException("Integer literal is out of range");

        return isLong ? (Object) value : (Object) (int) value;
    }
}
