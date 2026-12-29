package io.jenkins.plugins.harbor.util;

import io.jenkins.plugins.harbor.client.models.Severity;

/** Converts the optional severity form selection without silently accepting invalid values. */
public final class SeverityChoice {
    private SeverityChoice() {}

    public static Severity parse(String choice) {
        String value = choice == null ? "" : choice.trim();
        if (value.isEmpty()) {
            return null;
        }
        for (Severity severity : Severity.values()) {
            if (severity.getSeverity().equals(value)) {
                return severity;
            }
        }
        throw new IllegalArgumentException("Invalid severity choice: " + value);
    }

    public static String format(Severity severity) {
        return severity == null ? "" : severity.getSeverity();
    }
}
