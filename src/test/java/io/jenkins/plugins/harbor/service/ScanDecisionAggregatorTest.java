package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class ScanDecisionAggregatorTest {

    private static ScanOutcome outcome(ScanStatus status, Severity severity) {
        return new ScanOutcome(status, severity, null, null, null, null, null, 0, null, null);
    }

    @Test
    void selectsHighestSeveritySuccessOutcome() {
        ScanOutcome low = outcome(ScanStatus.SUCCESS, Severity.Low);
        ScanOutcome critical = outcome(ScanStatus.SUCCESS, Severity.Critical);
        ScanOutcome high = outcome(ScanStatus.SUCCESS, Severity.High);
        assertEquals(critical, ScanDecisionAggregator.select(Arrays.asList(low, critical, high)));
        assertEquals(critical, ScanDecisionAggregator.select(Arrays.asList(high, critical)));
    }

    @Test
    void failureTakesPrecedenceOverSuccess() {
        ScanOutcome success = outcome(ScanStatus.SUCCESS, Severity.Critical);
        ScanOutcome failure = outcome(ScanStatus.ERROR, Severity.Unknown);
        assertEquals(failure, ScanDecisionAggregator.select(Arrays.asList(success, failure)));
    }

    @Test
    void pendingOrEmptyOutcomesReturnNullSoCallerKeepsWaiting() {
        assertNull(ScanDecisionAggregator.select(null));
        assertNull(ScanDecisionAggregator.select(Collections.emptyList()));
        assertNull(
                ScanDecisionAggregator.select(Collections.singletonList(outcome(ScanStatus.RUNNING, Severity.None))));
        assertNull(ScanDecisionAggregator.select(
                Collections.singletonList(outcome(ScanStatus.PENDING, Severity.Unknown))));
    }

    @Test
    void waitsForEveryResourceBeforeSelectingSuccess() {
        ScanOutcome success = outcome(ScanStatus.SUCCESS, Severity.Low);
        ScanOutcome running = outcome(ScanStatus.RUNNING, Severity.Unknown);
        ScanOutcome failed = outcome(ScanStatus.ERROR, Severity.Unknown);

        assertNull(ScanDecisionAggregator.select(Arrays.asList(success, running)));
        assertNull(ScanDecisionAggregator.select(Arrays.asList(running, success)));
        assertEquals(failed, ScanDecisionAggregator.select(Arrays.asList(success, running, failed)));
    }

    @Test
    void severityRankFollowsExplicitOrderWithUnknownAndNullFailingSafe() {
        assertEquals(0, ScanDecisionAggregator.severityRank(Severity.None));
        assertEquals(1, ScanDecisionAggregator.severityRank(Severity.Negligible));
        assertEquals(2, ScanDecisionAggregator.severityRank(Severity.Low));
        assertEquals(3, ScanDecisionAggregator.severityRank(Severity.Medium));
        assertEquals(4, ScanDecisionAggregator.severityRank(Severity.High));
        assertEquals(5, ScanDecisionAggregator.severityRank(Severity.Critical));
        assertEquals(Integer.MAX_VALUE, ScanDecisionAggregator.severityRank(Severity.Unknown));
        assertEquals(Integer.MAX_VALUE, ScanDecisionAggregator.severityRank(null));
    }

    @Test
    void unknownSeverityOutranksKnownSeverities() {
        ScanOutcome unknown = outcome(ScanStatus.SUCCESS, Severity.Unknown);
        assertEquals(
                unknown,
                ScanDecisionAggregator.select(Arrays.asList(outcome(ScanStatus.SUCCESS, Severity.Low), unknown)));
        assertEquals(
                unknown,
                ScanDecisionAggregator.select(Arrays.asList(outcome(ScanStatus.SUCCESS, Severity.Medium), unknown)));
        assertEquals(
                unknown,
                ScanDecisionAggregator.select(Arrays.asList(outcome(ScanStatus.SUCCESS, Severity.High), unknown)));
        assertEquals(
                unknown,
                ScanDecisionAggregator.select(Arrays.asList(outcome(ScanStatus.SUCCESS, Severity.Critical), unknown)));
    }

    @Test
    void nullSeveritySuccessWinsAndIsPreservedForFailSafeEvaluation() {
        ScanOutcome nullSeverity = outcome(ScanStatus.SUCCESS, null);
        ScanOutcome critical = outcome(ScanStatus.SUCCESS, Severity.Critical);
        assertEquals(nullSeverity, ScanDecisionAggregator.select(Arrays.asList(critical, nullSeverity)));
    }
}
