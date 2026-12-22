package io.jenkins.plugins.harbor.domain;

/**
 * Where an effective waiting-policy value (timeout, poll interval, abort pipeline) came from.
 */
public enum WaitingPolicySource {
    PIPELINE_STEP("pipeline step"),
    SERVER_DEFAULT("server default"),
    GLOBAL_DEFAULT("global default"),
    BUILT_IN("built-in default");

    private final String displayName;

    WaitingPolicySource(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
