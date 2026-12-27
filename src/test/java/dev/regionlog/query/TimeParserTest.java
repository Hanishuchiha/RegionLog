package dev.regionlog.query;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TimeParserTest {

    @Test
    void parsesSingleUnits() {
        assertEquals(Duration.ofSeconds(30), TimeParser.parse("30s"));
        assertEquals(Duration.ofMinutes(10), TimeParser.parse("10m"));
        assertEquals(Duration.ofHours(2), TimeParser.parse("2h"));
        assertEquals(Duration.ofDays(7), TimeParser.parse("7d"));
        assertEquals(Duration.ofDays(14), TimeParser.parse("2w"));
    }

    @Test
    void parsesCompoundAndUppercase() {
        assertEquals(Duration.ofHours(36), TimeParser.parse("1d12h"));
        assertEquals(Duration.ofSeconds(90_061), TimeParser.parse("1D1H1M1S"));
    }

    @Test
    void rejectsInvalidInputs() {
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse(""));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("0s"));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("-5m"));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("10x"));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("10mfoo"));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("10"));
        assertThrows(IllegalArgumentException.class, () -> TimeParser.parse("99999d"));
    }
}
