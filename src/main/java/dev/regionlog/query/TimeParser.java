package dev.regionlog.query;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict parser for duration strings such as {@code 30s}, {@code 10m}, {@code 2h},
 * {@code 7d}, or compound expressions like {@code 1d12h30m}.
 */
public final class TimeParser {
    private static final Pattern TOKEN = Pattern.compile("(\\d+)([smhdw])");
    private static final long MAX_SECONDS = 3650L * 24L * 3600L; // 10 years cap

    private TimeParser() {
    }

    public static Duration parse(String input) {
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("Time value cannot be empty.");
        }
        String normalized = input.trim().toLowerCase(Locale.ROOT);
        Matcher matcher = TOKEN.matcher(normalized);
        long totalSeconds = 0L;
        int end = 0;

        while (matcher.find()) {
            if (matcher.start() != end) {
                throw new IllegalArgumentException("Invalid time format: '" + input + "'. Use e.g. 30s, 10m, 2h, 7d, 1d12h.");
            }
            long value;
            try {
                value = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Time value out of range: '" + input + "'.");
            }
            if (value <= 0L) {
                throw new IllegalArgumentException("Time segments must be positive: '" + input + "'.");
            }
            char unit = matcher.group(2).charAt(0);
            long multiplier = switch (unit) {
                case 's' -> 1L;
                case 'm' -> 60L;
                case 'h' -> 3600L;
                case 'd' -> 86_400L;
                case 'w' -> 604_800L;
                default -> throw new IllegalArgumentException("Unknown time unit: " + unit);
            };

            if (value > MAX_SECONDS / multiplier) {
                throw new IllegalArgumentException("Time duration exceeds maximum allowed (10 years): '" + input + "'.");
            }
            long added = value * multiplier;
            if (totalSeconds > MAX_SECONDS - added) {
                throw new IllegalArgumentException("Time duration exceeds maximum allowed (10 years): '" + input + "'.");
            }
            totalSeconds += added;
            end = matcher.end();
        }

        if (end != normalized.length() || totalSeconds <= 0L) {
            throw new IllegalArgumentException("Invalid time format: '" + input + "'. Use e.g. 30s, 10m, 2h, 7d, 1d12h.");
        }
        return Duration.ofSeconds(totalSeconds);
    }
}
