package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import java.util.List;

/**
 * Pure aggregation of scan outcomes from multiple webhook resources. Failures take precedence;
 * otherwise the highest-severity {@code SUCCESS} outcome is selected. Pending outcomes produce
 * {@code null} so the caller keeps waiting.
 */
public final class ScanDecisionAggregator {
    private ScanDecisionAggregator() {}

    public static ScanOutcome select(List<ScanOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return null;
        }
        for (ScanOutcome outcome : outcomes) {
            if (outcome != null
                    && outcome.getScanStatus() != null
                    && outcome.getScanStatus().isFailure()) {
                return outcome;
            }
        }
        ScanOutcome aggregate = null;
        for (ScanOutcome outcome : outcomes) {
            if (outcome != null && outcome.getScanStatus() == ScanStatus.SUCCESS) {
                if (aggregate == null || severityRank(outcome.getSeverity()) > severityRank(aggregate.getSeverity())) {
                    aggregate = outcome;
                }
            }
        }
        return aggregate;
    }

    static int severityRank(Severity severity) {
        if (severity == null) {
            return Integer.MAX_VALUE;
        }
        switch (severity) {
            case Critical:
                return 6;
            case High:
                return 5;
            case Medium:
                return 4;
            case Low:
                return 3;
            case Negligible:
                return 2;
            case Unknown:
                return 1;
            case None:
            default:
                return 0;
        }
    }
}
