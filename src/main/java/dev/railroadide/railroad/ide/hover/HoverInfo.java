package dev.railroadide.railroad.ide.hover;

/**
 * Describes a part of a document that the mouse points at.
 *
 * @param start offset of the described text
 * @param end offset after the described text
 * @param title short name of what is described
 * @param text plain text description, which can have several lines
 */
public record HoverInfo(int start, int end, String title, String text) {
}
