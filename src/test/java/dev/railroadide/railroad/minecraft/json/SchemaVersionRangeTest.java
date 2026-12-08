package dev.railroadide.railroad.minecraft.json;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class SchemaVersionRangeTest {
    @Test
    public void includesSince() {
        var range = new SchemaVersionRange("1.21.2", null);

        assertFalse(range.contains("1.21.1"));
        assertTrue(range.contains("1.21.2"));
        assertTrue(range.contains("26.1"));
    }

    @Test
    public void excludesUntil() {
        var range = new SchemaVersionRange(null, "26.1");

        assertTrue(range.contains("1.21.11"));
        assertFalse(range.contains("26.1"));
        assertFalse(range.contains("26.2"));
    }

    @Test
    public void appliesBothLimits() {
        var range = new SchemaVersionRange("1.21.5", "26.3");

        assertFalse(range.contains("1.21.4"));
        assertTrue(range.contains("1.21.5"));
        assertTrue(range.contains("26.2"));
        assertFalse(range.contains("26.3"));
    }

    @Test
    public void comparesVersionPartsAsNumbers() {
        assertTrue(new SchemaVersionRange("1.21.2", null).contains("1.21.11"));
        assertFalse(new SchemaVersionRange(null, "1.21.2").contains("1.21.11"));
    }

    @Test
    public void treatsPreviewsAsTheirRelease() {
        assertTrue(new SchemaVersionRange("1.21.2", null).contains("1.21.2-pre1"));
        assertFalse(new SchemaVersionRange(null, "26.4").contains("26.4-rc-2"));
    }

    @Test
    public void allContainsEveryRelease() {
        assertTrue(SchemaVersionRange.ALL.contains("1.16"));
        assertTrue(SchemaVersionRange.ALL.contains("26.4"));
    }

    @Test
    public void rejectsVersionsThatDoNotNameARelease() {
        var range = new SchemaVersionRange("1.20.5", null);

        assertThrows(IllegalArgumentException.class, () -> range.contains("24w14a"));
    }
}
