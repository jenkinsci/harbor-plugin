package io.jenkins.plugins.harbor.util;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Pipeline-friendly durations such as {@code 30s}, {@code 5m}, {@code 1h}, {@code 1h30m},
 * or {@code 1d}. A bare number is interpreted as minutes.
 */
public final class DurationParser {
    public static final String DEFAULT_TIMEOUT = "1h";
    public static final String DEFAULT_POLL_INTERVAL = "30s";
    public static final long DEFAULT_POLL_INTERVAL_MILLIS = 30_000L;
    private static final Pattern PART = Pattern.compile("(\\d+)\\s*(ms|s|m|h|d)");
    private static final Pattern BARE_NUMBER = Pattern.compile("\\d+");
    private static final Pattern ZERO_DURATION = Pattern.compile("0+\\s*(ms|s|m|h|d)?");

    private DurationParser() {}

    public static Duration parse(String value) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Timeout value is required");
        }
        String input = value.trim().toLowerCase();
        try {
            return parseInternal(input, value);
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Timeout value is out of range: " + value, e);
        }
    }

    private static Duration parseInternal(String input, String original) {
        if (BARE_NUMBER.matcher(input).matches()) {
            long minutes = Long.parseLong(input);
            if (minutes <= 0) {
                throw new IllegalArgumentException("Timeout must be greater than zero");
            }
            return Duration.ofMinutes(minutes);
        }

        Matcher matcher = PART.matcher(input);
        long totalMillis = 0;
        int matchedLength = 0;
        while (matcher.find()) {
            if (matcher.start() != matchedLength) {
                throw new IllegalArgumentException("Invalid timeout value: " + original);
            }
            long amount = Long.parseLong(matcher.group(1));
            String unit = matcher.group(2);
            switch (unit) {
                case "ms":
                    totalMillis = Math.addExact(totalMillis, amount);
                    break;
                case "s":
                    totalMillis = Math.addExact(totalMillis, Math.multiplyExact(amount, 1000L));
                    break;
                case "m":
                    totalMillis = Math.addExact(totalMillis, Math.multiplyExact(amount, 60_000L));
                    break;
                case "h":
                    totalMillis = Math.addExact(totalMillis, Math.multiplyExact(amount, 3_600_000L));
                    break;
                case "d":
                    totalMillis = Math.addExact(totalMillis, Math.multiplyExact(amount, 86_400_000L));
                    break;
                default:
                    throw new IllegalArgumentException("Invalid timeout unit: " + unit);
            }
            matchedLength = matcher.end();
        }
        if (matchedLength == 0 || matchedLength != input.length()) {
            throw new IllegalArgumentException("Invalid timeout value: " + original);
        }
        if (totalMillis <= 0) {
            throw new IllegalArgumentException("Timeout must be greater than zero");
        }
        return Duration.ofMillis(totalMillis);
    }

    public static long parseMillisOrDefault(String value) {
        String effective = value == null || value.trim().isEmpty() ? DEFAULT_TIMEOUT : value;
        return parse(effective).toMillis();
    }

    /**
     * Parses a poll interval. Blank values use the default interval, while an explicit zero
     * (for example {@code 0}, {@code 0s}) disables polling.
     */
    public static long parsePollIntervalMillis(String value) {
        if (value == null || value.trim().isEmpty()) {
            return DEFAULT_POLL_INTERVAL_MILLIS;
        }

        String trimmed = value.trim();
        if (ZERO_DURATION.matcher(trimmed.toLowerCase()).matches()) {
            return 0L;
        }

        return parse(trimmed).toMillis();
    }
}
