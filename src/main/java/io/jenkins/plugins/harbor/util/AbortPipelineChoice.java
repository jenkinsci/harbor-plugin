package io.jenkins.plugins.harbor.util;

/** Converts the optional form selection without silently accepting invalid values. */
public final class AbortPipelineChoice {
    private AbortPipelineChoice() {}

    public static Boolean parse(String choice) {
        String value = choice == null ? "" : choice.trim();
        return switch (value) {
            case "" -> null;
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException("Invalid abort pipeline choice: " + value);
        };
    }
}
