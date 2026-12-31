package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.jenkins.plugins.harbor.action.model.VulnerabilityScanStatus;
import io.jenkins.plugins.harbor.client.models.NativeReportSummary;
import io.jenkins.plugins.harbor.client.models.Scanner;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.client.models.VulnerabilitySummary;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.util.HarborConstants;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ScanOverviewResolverTest {

    @Test
    void returnsNullForNullOrEmptyOverview() {
        assertNull(ScanOverviewResolver.select(null));
        assertNull(ScanOverviewResolver.select(Collections.emptyMap()));
        Map<String, NativeReportSummary> nullValues = new HashMap<>();
        nullValues.put(HarborConstants.HarborVulnerabilityReportV11MimeType, null);
        assertNull(ScanOverviewResolver.select(nullValues));
    }

    @Test
    void prefersV11ThenLegacyV10ThenDeterministicFallback() {
        NativeReportSummary v11 = summary("v11", Severity.High);
        NativeReportSummary legacy = summary("legacy", Severity.Low);
        NativeReportSummary custom = summary("custom", Severity.Medium);

        Map<String, NativeReportSummary> overview = new HashMap<>();
        overview.put(HarborConstants.HarborVulnerabilityReportV11MimeType, v11);
        overview.put(HarborConstants.HarborVulnReportv1MimeType, legacy);
        overview.put("application/vnd.custom", custom);
        assertEquals("v11", ScanOverviewResolver.select(overview).getReportId());

        overview.remove(HarborConstants.HarborVulnerabilityReportV11MimeType);
        assertEquals("legacy", ScanOverviewResolver.select(overview).getReportId());

        overview.remove(HarborConstants.HarborVulnReportv1MimeType);
        assertEquals("custom", ScanOverviewResolver.select(overview).getReportId());
    }

    @Test
    void mapsWireSummaryIntoDomainOutcome() {
        NativeReportSummary summary = summary("report-1", Severity.Critical);
        summary.setScanStatus(VulnerabilityScanStatus.SUCCESS);
        summary.setDuration(2456L);
        Date start = new Date(1000L);
        Date end = new Date(3456L);
        summary.setStartTime(start);
        summary.setEndTime(end);
        Scanner scanner = new Scanner();
        scanner.setName("Trivy");
        scanner.setVendor("Aqua Security");
        scanner.setVersion("v0.76.2");
        summary.setScanner(scanner);
        VulnerabilitySummary wire = new VulnerabilitySummary();
        wire.setTotal(3);
        wire.setFixable(2);
        HashMap<Severity, Integer> counts = new HashMap<>();
        counts.put(Severity.Critical, 1);
        counts.put(Severity.High, 2);
        wire.setSummary(counts);
        summary.setSummary(wire);

        ScanOutcome outcome = ScanOverviewResolver.toOutcome(summary);
        assertNotNull(outcome);
        assertEquals(ScanStatus.SUCCESS, outcome.getScanStatus());
        assertEquals(Severity.Critical, outcome.getSeverity());
        assertEquals("report-1", outcome.getReportId());
        assertEquals("Trivy", outcome.getScannerName());
        assertEquals("Aqua Security", outcome.getScannerVendor());
        assertEquals("v0.76.2", outcome.getScannerVersion());
        // Harbor's wire `duration` is in whole seconds; the domain model uses millis.
        assertEquals(2456_000L, outcome.getDurationMillis());
        assertEquals(3, outcome.getSummary().getTotal());
        assertEquals(2, outcome.getSummary().getFixable());
        assertEquals(1, outcome.getSummary().getCount(Severity.Critical));
        assertEquals(2, outcome.getSummary().getCount(Severity.High));
        assertEquals(0, outcome.getSummary().getCount(Severity.Low));
        assertEquals(1000L, outcome.getStartTime().getTime());
        assertEquals(3456L, outcome.getEndTime().getTime());
    }

    @Test
    void nullSummaryMapsToEmptySummaryAndUnknownStatus() {
        NativeReportSummary summary = new NativeReportSummary();
        ScanOutcome outcome = ScanOverviewResolver.toOutcome(summary);
        assertEquals(ScanStatus.UNKNOWN, outcome.getScanStatus());
        assertEquals(0, outcome.getSummary().getTotal());
        assertNull(ScanOverviewResolver.toOutcome(null));
    }

    private static NativeReportSummary summary(String reportId, Severity severity) {
        NativeReportSummary summary = new NativeReportSummary();
        summary.setReportId(reportId);
        summary.setSeverity(severity);
        summary.setScanStatus(VulnerabilityScanStatus.SUCCESS);
        return summary;
    }
}
