package io.jenkins.plugins.harbor.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DurationParserTest {

    @Test
    void parsesSingleAndCompoundDurations() {
        assertEquals(Duration.ofSeconds(30), DurationParser.parse("30s"));
        assertEquals(Duration.ofMinutes(5), DurationParser.parse("5m"));
        assertEquals(Duration.ofMinutes(90), DurationParser.parse("1h30m"));
        assertEquals(Duration.ofHours(24), DurationParser.parse("1d"));
        assertEquals(Duration.ofMillis(250), DurationParser.parse("250ms"));
        assertEquals(Duration.ofMinutes(15), DurationParser.parse("15"));
        assertEquals(Duration.ofHours(1), DurationParser.parse("1H"));
    }

    @Test
    void defaultIsOneHour() {
        assertEquals(Duration.ofHours(1).toMillis(), DurationParser.parseMillisOrDefault(null));
        assertEquals(Duration.ofHours(1).toMillis(), DurationParser.parseMillisOrDefault("  "));
        assertEquals(45_000L, DurationParser.parseMillisOrDefault("45s"));
    }

    @Test
    void pollIntervalUsesDefaultForBlankAndAllowsExplicitDisabling() {
        assertEquals(DurationParser.DEFAULT_POLL_INTERVAL_MILLIS, DurationParser.parsePollIntervalMillis(null));
        assertEquals(30_000L, DurationParser.parsePollIntervalMillis("30s"));
        assertEquals(250L, DurationParser.parsePollIntervalMillis("250ms"));
        assertEquals(DurationParser.DEFAULT_POLL_INTERVAL_MILLIS, DurationParser.parsePollIntervalMillis(""));
        assertEquals(DurationParser.DEFAULT_POLL_INTERVAL_MILLIS, DurationParser.parsePollIntervalMillis("  "));
        assertEquals(0L, DurationParser.parsePollIntervalMillis("0"));
        assertEquals(0L, DurationParser.parsePollIntervalMillis("0s"));
        assertEquals(0L, DurationParser.parsePollIntervalMillis("0ms"));
        // 0h0m is a zero total but a well-formed timeout string; parse() rejects it
        // because a timeout must be greater than zero. Only the poll interval accepts 0.
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("0h0m"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parsePollIntervalMillis("nope"));
    }

    @Test
    void rejectsOutOfRangeValuesAsIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("99999999999999999999s"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("99999999999999999999"));
    }

    @Test
    void rejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse(""));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("0"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("0s"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("10x"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("1h30"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("abc"));
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse("1h junk"));
    }
}
