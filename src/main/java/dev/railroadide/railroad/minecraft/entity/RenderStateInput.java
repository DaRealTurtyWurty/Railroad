package dev.railroadide.railroad.minecraft.entity;

import dev.railroadide.railroad.ide.sst.impl.java.eval.Values;

import java.util.List;

/**
 * An editable field of a render state or the scalar argument of a model's animation method.
 */
public record RenderStateInput(String name, String type, List<String> choices) {
    public RenderStateInput {
        choices = List.copyOf(choices);
    }

    public boolean supportsRotation() {
        String primitive = Values.unboxed(type);
        return "float".equals(primitive) || "double".equals(primitive);
    }

    /**
     * Parses a literal without evaluating Java or accessing the interpreter from the UI thread.
     */
    public Object parse(String text) {
        if (!choices.isEmpty()) {
            if (!choices.contains(text))
                throw new IllegalArgumentException("Invalid choice for " + name);

            return text;
        }

        if (Values.isString(type))
            return text;

        return switch (Values.unboxed(type)) {
            case "boolean" -> switch (text) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException("Expected true or false");
            };

            case "char" -> {
                if (text.length() != 1)
                    throw new IllegalArgumentException("Expected one character");

                yield text.charAt(0);
            }

            case "byte" -> Byte.valueOf(text);
            case "short" -> Short.valueOf(text);
            case "int" -> Integer.valueOf(text);
            case "long" -> Long.valueOf(text);
            case "float" -> {
                float number = Float.parseFloat(text);
                if (!Float.isFinite(number))
                    throw new IllegalArgumentException("Expected a finite float");

                yield number;
            }

            case "double" -> {
                double number = Double.parseDouble(text);
                if (!Double.isFinite(number))
                    throw new IllegalArgumentException("Expected a finite double");

                yield number;
            }

            case null, default -> throw new IllegalArgumentException("Unsupported state type " + type);
        };
    }
}
