package io.jenkins.plugins.harbor.domain;

/**
 * Effective waiting policy for a step execution, resolved once from the pipeline step, the Harbor
 * server record, and the global configuration.
 */
public final class WaitingPolicy implements java.io.Serializable {
    private static final long serialVersionUID = 1L;

    private final String timeout;
    private final String pollInterval;
    private final boolean abortPipeline;
    private final WaitingPolicySource timeoutSource;
    private final WaitingPolicySource pollIntervalSource;
    private final WaitingPolicySource abortPipelineSource;

    public WaitingPolicy(
            String timeout,
            String pollInterval,
            boolean abortPipeline,
            WaitingPolicySource timeoutSource,
            WaitingPolicySource pollIntervalSource,
            WaitingPolicySource abortPipelineSource) {
        this.timeout = timeout;
        this.pollInterval = pollInterval;
        this.abortPipeline = abortPipeline;
        this.timeoutSource = timeoutSource;
        this.pollIntervalSource = pollIntervalSource;
        this.abortPipelineSource = abortPipelineSource;
    }

    public String getTimeout() {
        return timeout;
    }

    public String getPollInterval() {
        return pollInterval;
    }

    public boolean isAbortPipeline() {
        return abortPipeline;
    }

    public WaitingPolicySource getTimeoutSource() {
        return timeoutSource;
    }

    public WaitingPolicySource getPollIntervalSource() {
        return pollIntervalSource;
    }

    public WaitingPolicySource getAbortPipelineSource() {
        return abortPipelineSource;
    }
}
