package io.jenkins.plugins.harbor.client.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The severity ordering is the contract behind the threshold logic in
 * WaitForHarborWebhookExecution#handleSeverity: vulnerabilities with a severity at or above the
 * configured threshold abort the pipeline. If the enum order ever changes, that logic silently
 * breaks, so pin the order here.
 */
class SeverityTest {

    @Test
    void severityOrderMatchesHarborAscendingSeverity() {
        List<Severity> order = Arrays.asList(Severity.values());
        assertEquals(
                Arrays.asList(
                        Severity.None,
                        Severity.Unknown,
                        Severity.Negligible,
                        Severity.Low,
                        Severity.Medium,
                        Severity.High,
                        Severity.Critical),
                order);
    }

    @Test
    void thresholdCoversConfiguredSeverityAndAbove() {
        List<Severity> all = Arrays.asList(Severity.values());
        int thresholdIndex = all.indexOf(Severity.Medium);
        List<Severity> riskSeverities = all.subList(thresholdIndex, all.size());
        assertTrue(riskSeverities.contains(Severity.Medium));
        assertTrue(riskSeverities.contains(Severity.Critical));
        assertTrue(!riskSeverities.contains(Severity.Low));
    }

    @Test
    void jsonValueRoundTrips() {
        for (Severity severity : Severity.values()) {
            assertEquals(severity.name(), severity.getSeverity());
            assertEquals(severity, Severity.valueOf(severity.getSeverity()));
        }
    }
}
