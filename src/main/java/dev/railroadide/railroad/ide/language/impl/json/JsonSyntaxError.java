package dev.railroadide.railroad.ide.language.impl.json;

/**
 * Describes why a text is not valid JSON.
 *
 * @param start offset of the first character that is wrong
 * @param end offset after the last character that is wrong
 * @param message description of the mistake
 */
public record JsonSyntaxError(int start, int end, String message) {
}
