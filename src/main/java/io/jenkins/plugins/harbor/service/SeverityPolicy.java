package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import java.io.Serializable;

/**
 * Pure, table-driven severity threshold policy.
 *
 * <p>Semantics:
 * <ul>
 *   <li>{@link Severity#None} (no findings) always passes.</li>
 *   <li>{@link Severity#Unknown} fails safe and is always treated as a risk.</li>
 *   <li>{@link Severity#Negligible} is explicitly ranked below {@link Severity#Low} instead of relying
 *       on enum declaration order.</li>
 *   <li>Any other severity is a risk when its rank is greater than or equal to the threshold rank.</li>
 *   <li>A missing threshold falls back to {@link #DEFAULT_THRESHOLD} ({@link Severity#High}).</li>
 * </ul>
 */
public final class SeverityPolicy {
    public static final Severity DEFAULT_THRESHOLD = Severity.High;

    private SeverityPolicy() {}

    public static ResolvedThreshold resolve(Severity stepSeverity, Severity serverSeverity, Severity globalSeverity) {
        if (stepSeverity != null) {
            return new ResolvedThreshold(stepSeverity, ThresholdSource.PIPELINE_STEP);
        }
        if (serverSeverity != null) {
            return new ResolvedThreshold(serverSeverity, ThresholdSource.SERVER_DEFAULT);
        }
        if (globalSeverity != null) {
            return new ResolvedThreshold(globalSeverity, ThresholdSource.GLOBAL_DEFAULT);
        }
        return new ResolvedThreshold(DEFAULT_THRESHOLD, ThresholdSource.GLOBAL_DEFAULT);
    }

    public static boolean isRisk(Severity result, Severity threshold) {
        if (result == null || result == Severity.Unknown) {
            return true;
        }
        if (result == Severity.None) {
            return false;
        }
        Severity effectiveThreshold = threshold == null ? DEFAULT_THRESHOLD : threshold;
        if (effectiveThreshold == Severity.None || effectiveThreshold == Severity.Unknown) {
            // No acceptable severity level: any finding is a risk.
            return true;
        }
        return severityRank(result) >= severityRank(effectiveThreshold);
    }

    public static ReportDecision decide(Severity result, Severity threshold, boolean abortPipeline) {
        if (!isRisk(result, threshold)) {
            return ReportDecision.PASSED;
        }
        return abortPipeline ? ReportDecision.FAILED : ReportDecision.PASSED_WITH_FINDINGS;
    }

    /**
     * Single severity ranking shared with {@link ScanDecisionAggregator}. {@code null} and
     * {@link Severity#Unknown} fail safe at the top of the ranking.
     */
    static int severityRank(Severity severity) {
        if (severity == null) {
            return Integer.MAX_VALUE;
        }
        switch (severity) {
            case None:
                return 0;
            case Negligible:
                return 1;
            case Low:
                return 2;
            case Medium:
                return 3;
            case High:
                return 4;
            case Critical:
                return 5;
            case Unknown:
            default:
                return Integer.MAX_VALUE;
        }
    }

    public static final class ResolvedThreshold implements Serializable {
        private static final long serialVersionUID = 1L;

        private final Severity threshold;
        private final ThresholdSource source;

        public ResolvedThreshold(Severity threshold, ThresholdSource source) {
            this.threshold = threshold;
            this.source = source;
        }

        public Severity getThreshold() {
            return threshold;
        }

        public ThresholdSource getSource() {
            return source;
        }
    }
}
