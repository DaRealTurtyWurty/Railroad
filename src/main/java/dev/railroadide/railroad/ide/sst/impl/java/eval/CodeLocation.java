package dev.railroadide.railroad.ide.sst.impl.java.eval;

/**
 * A stretch of source code.
 *
 * @param unit file that holds the code
 * @param start offset of its first character
 * @param end offset after its last character
 */
public record CodeLocation(SourceUnit unit, int start, int end) {
    /**
     * Returns the line the code starts on.
     *
     * @return line number, counted from 1
     */
    public int line() {
        return 1 + (int) unit.text().substring(0, start).chars().filter(character -> character == '\n').count();
    }
}
