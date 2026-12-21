package io.jenkins.plugins.harbor.domain;

/**
 * Where the effective acceptable severity threshold came from.
 */
public enum ThresholdSource {
    PIPELINE_STEP("pipeline step"),
    SERVER_DEFAULT("server default"),
    GLOBAL_DEFAULT("global default");

    private final String displayName;

    ThresholdSource(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
