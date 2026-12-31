package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.action.model.VulnerabilityScanStatus;
import io.jenkins.plugins.harbor.client.models.NativeReportSummary;
import io.jenkins.plugins.harbor.client.models.Scanner;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.client.models.VulnerabilitySummary;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.util.HarborConstants;
import java.util.Date;
import java.util.Map;
import java.util.TreeMap;

/**
 * Selects a Harbor vulnerability report from a {@code scan_overview} map, supporting both the
 * v1.1 generic MIME type and the legacy v1.0 Harbor MIME type.
 */
public final class ScanOverviewResolver {
    private ScanOverviewResolver() {}

    /**
     * @return the preferred report summary, or {@code null} when the map has no usable report
     */
    public static NativeReportSummary select(Map<String, NativeReportSummary> scanOverview) {
        if (scanOverview == null || scanOverview.isEmpty()) {
            return null;
        }
        NativeReportSummary summary =
                nonNullEntry(scanOverview.get(HarborConstants.HarborVulnerabilityReportV11MimeType));
        if (summary != null) {
            return summary;
        }
        summary = nonNullEntry(scanOverview.get(HarborConstants.HarborVulnReportv1MimeType));
        if (summary != null) {
            return summary;
        }
        // Deterministic fallback for Harbor variants that use a slightly different MIME string.
        for (Map.Entry<String, NativeReportSummary> entry : new TreeMap<>(scanOverview).entrySet()) {
            NativeReportSummary value = nonNullEntry(entry.getValue());
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static NativeReportSummary nonNullEntry(NativeReportSummary summary) {
        return summary == null ? null : summary;
    }

    public static ScanOutcome toOutcome(NativeReportSummary summary) {
        if (summary == null) {
            return null;
        }
        VulnerabilityScanStatus wireStatus = summary.getScanStatus();
        ScanStatus status =
                wireStatus == null ? ScanStatus.UNKNOWN : ScanStatus.fromDisplayValue(wireStatus.getScanStatus());

        io.jenkins.plugins.harbor.domain.VulnerabilitySummary domainSummary = toDomainSummary(summary.getSummary());
        Scanner scanner = summary.getScanner();
        return new ScanOutcome(
                status,
                summary.getSeverity(),
                domainSummary,
                summary.getReportId(),
                scanner == null ? null : scanner.getName(),
                scanner == null ? null : scanner.getVendor(),
                scanner == null ? null : scanner.getVersion(),
                // Harbor's native report summary expresses `duration` in whole seconds
                // (EndTime.Unix() - StartTime.Unix()); the domain model uses millis.
                summary.getDuration() * 1000L,
                copy(summary.getStartTime()),
                copy(summary.getEndTime()));
    }

    private static io.jenkins.plugins.harbor.domain.VulnerabilitySummary toDomainSummary(
            VulnerabilitySummary wireSummary) {
        if (wireSummary == null) {
            return io.jenkins.plugins.harbor.domain.VulnerabilitySummary.empty();
        }
        Map<Severity, Integer> counts = wireSummary.getSummary();
        return new io.jenkins.plugins.harbor.domain.VulnerabilitySummary(
                wireSummary.getTotal(), wireSummary.getFixable(), counts);
    }

    private static Date copy(Date date) {
        return date == null ? null : new Date(date.getTime());
    }
}
