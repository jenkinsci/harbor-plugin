package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import io.jenkins.plugins.harbor.domain.VulnerabilityFinding;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class ScanReportFactoryTest {

    @Test
    void createsPopulatedReport() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/team/app:1.0", "sha256:abc");
        ScanOutcome outcome = new ScanOutcome(
                ScanStatus.SUCCESS, Severity.High, null, "report-1", "Trivy", "Aqua", "1.0", 100L, null, null);
        VulnerabilityFinding finding = new VulnerabilityFinding("CVE-1", "pkg", "1", "2", Severity.High, "desc", null);
        ScanReport report = ScanReportFactory.create(
                "Harbor",
                "https://harbor.example.com/api/v2.0",
                image,
                outcome,
                outcome.getScanStatus(),
                1000L,
                2500L,
                Severity.High,
                ThresholdSource.SERVER_DEFAULT,
                true,
                true,
                ReportDecision.FAILED,
                "https://harbor.example.com/harbor/...",
                new HarborScanService.FindingResult(Collections.singletonList(finding), true),
                "threshold exceeded");
        assertEquals("Harbor", report.getServerName());
        assertEquals("sha256:abc", report.getImageDigest());
        assertEquals(ScanStatus.SUCCESS, report.getScanStatus());
        assertEquals(ReportDecision.FAILED, report.getDecision());
        assertEquals(ThresholdSource.SERVER_DEFAULT, report.getThresholdSource());
        assertEquals(1500L, report.getDurationMillis());
        assertEquals(1, report.getFindings().size());
        assertTrue(report.isFindingsTruncated());
        assertEquals("threshold exceeded", report.getMessage());
    }

    @Test
    void handlesNullOutcomeAndFindingsForErrorReports() {
        ScanReport report = ScanReportFactory.create(
                "Harbor",
                null,
                null,
                null,
                ScanStatus.UNKNOWN,
                1000L,
                1000L,
                Severity.High,
                ThresholdSource.GLOBAL_DEFAULT,
                true,
                true,
                ReportDecision.TIMED_OUT,
                "",
                null,
                "timed out");
        assertEquals(ScanStatus.UNKNOWN, report.getScanStatus());
        assertEquals(ReportDecision.TIMED_OUT, report.getDecision());
        assertTrue(report.getFindings().isEmpty());
        assertEquals(0, report.getSummary().getTotal());
        assertEquals("timed out", report.getMessage());
    }
}
