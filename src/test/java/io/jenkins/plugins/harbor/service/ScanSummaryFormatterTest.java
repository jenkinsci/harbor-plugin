package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import io.jenkins.plugins.harbor.domain.VulnerabilitySummary;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ScanSummaryFormatterTest {

    private ScanReport report(
            Severity overallSeverity,
            Map<Severity, Integer> counts,
            Severity threshold,
            ThresholdSource source,
            ReportDecision decision) {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/team/app:1.0", "sha256:abc");
        ScanOutcome outcome = new ScanOutcome(
                ScanStatus.SUCCESS,
                overallSeverity,
                new VulnerabilitySummary(4, 2, counts),
                "report-1",
                "Trivy",
                null,
                "1.0",
                100L,
                null,
                null);
        return ScanReportFactory.create(
                "Harbor",
                "https://harbor.example.com",
                image,
                outcome,
                ScanStatus.SUCCESS,
                1000L,
                2500L,
                threshold,
                source,
                true,
                true,
                decision,
                "https://harbor.example.com/harbor/project",
                new HarborScanService.FindingResult(java.util.Collections.emptyList(), false),
                null);
    }

    @Test
    void consoleSummaryShowsSeverityCountsThresholdAndResult() {
        Map<Severity, Integer> counts = new EnumMap<>(Severity.class);
        counts.put(Severity.Critical, 1);
        counts.put(Severity.High, 2);
        counts.put(Severity.Low, 1);
        ScanReport failed =
                report(Severity.Critical, counts, Severity.High, ThresholdSource.PIPELINE_STEP, ReportDecision.FAILED);

        String summary = ScanSummaryFormatter.consoleSummary(failed);
        assertTrue(summary.contains("registry.example.com/team/app:1.0"));
        assertTrue(summary.contains("sha256:abc"));
        assertTrue(summary.contains("Trivy 1.0"));
        assertTrue(summary.contains("Critical: 1"));
        assertTrue(summary.contains("High: 2"));
        assertTrue(summary.contains("Low: 1"));
        assertTrue(summary.contains("4 total, 2 fixable"));
        assertTrue(summary.contains("High (pipeline step)"));
        assertTrue(summary.contains("FAILED"));
        assertTrue(summary.contains("https://harbor.example.com/harbor/project"));
    }

    @Test
    void consoleSummaryReportsPassedDecision() {
        ScanReport passed = report(
                Severity.None,
                java.util.Collections.emptyMap(),
                Severity.Medium,
                ThresholdSource.GLOBAL_DEFAULT,
                ReportDecision.PASSED);
        String summary = ScanSummaryFormatter.consoleSummary(passed);
        assertTrue(summary.contains("PASSED"));
        assertFalse(summary.contains("FAILED"));
        assertTrue(summary.contains("Medium (global default)"));
    }

    @Test
    void failureMessageExplainsBlockingSeveritiesThresholdAndFix() {
        Map<Severity, Integer> counts = new EnumMap<>(Severity.class);
        counts.put(Severity.Critical, 1);
        counts.put(Severity.High, 2);
        counts.put(Severity.Low, 1);
        ScanReport failed =
                report(Severity.Critical, counts, Severity.High, ThresholdSource.SERVER_DEFAULT, ReportDecision.FAILED);

        String message = ScanSummaryFormatter.failureMessage(failed);
        assertTrue(message.contains("registry.example.com/team/app:1.0"));
        assertTrue(message.contains("1 Critical"));
        assertTrue(message.contains("2 High"));
        // Low is below the High threshold and must not be listed as blocking.
        assertFalse(message.contains("Low"));
        assertTrue(message.contains("High (server default)"));
        assertTrue(message.contains("Fix the image vulnerabilities"));
        assertTrue(message.contains("https://harbor.example.com/harbor/project"));
    }

    @Test
    void failureMessageFallsBackToOverallSeverityWhenCountsMissing() {
        ScanReport failed = report(
                Severity.Unknown,
                java.util.Collections.emptyMap(),
                Severity.High,
                ThresholdSource.GLOBAL_DEFAULT,
                ReportDecision.FAILED);
        String message = ScanSummaryFormatter.failureMessage(failed);
        assertTrue(message.contains("overall severity Unknown"));
        assertTrue(message.contains("High (global default)"));
    }
}
