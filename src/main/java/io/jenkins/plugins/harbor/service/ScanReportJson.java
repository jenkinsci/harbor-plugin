package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.VulnerabilityFinding;
import io.jenkins.plugins.harbor.domain.VulnerabilitySummary;
import io.jenkins.plugins.harbor.util.JsonParser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stable JSON representation of a scan report, used for the build action's JSON endpoint and
 * shared with the SARIF writer.
 */
public final class ScanReportJson {
    private ScanReportJson() {}

    public static String toJson(ScanReport report) {
        return JsonParser.toJson(toMap(report));
    }

    public static Map<String, Object> toMap(ScanReport report) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (report == null) {
            return map;
        }
        map.put("server", report.getServerName());
        map.put("serverBaseUrl", report.getServerBaseUrl());
        map.put("image", report.getImageName());
        map.put("digest", report.getImageDigest());
        map.put("project", report.getProject());
        map.put("repository", report.getRepository());

        Map<String, Object> scanner = new LinkedHashMap<>();
        scanner.put("name", report.getScannerName());
        scanner.put("vendor", report.getScannerVendor());
        scanner.put("version", report.getScannerVersion());
        map.put("scanner", scanner);

        map.put(
                "scanStatus",
                report.getScanStatus() == null ? null : report.getScanStatus().getDisplayValue());
        map.put("reportId", report.getReportId());
        map.put("startedAt", epochToIso(report.getStartedAtEpochMillis()));
        map.put("endedAt", epochToIso(report.getEndedAtEpochMillis()));
        map.put("durationMillis", report.getDurationMillis());
        map.put("generatedAt", epochToIso(report.getGeneratedAtEpochMillis()));
        map.put(
                "severity",
                report.getSeverity() == null ? null : report.getSeverity().getSeverity());
        map.put(
                "threshold",
                report.getThreshold() == null ? null : report.getThreshold().getSeverity());
        map.put(
                "thresholdSource",
                report.getThresholdSource() == null
                        ? null
                        : report.getThresholdSource().name());
        map.put("abortPipeline", report.isAbortPipeline());
        map.put("risk", report.isRisk());
        map.put(
                "decision",
                report.getDecision() == null ? null : report.getDecision().name());
        map.put("harborArtifactUrl", report.getHarborArtifactUrl());

        VulnerabilitySummary summary = report.getSummary();
        Map<String, Object> summaryMap = new LinkedHashMap<>();
        summaryMap.put("total", summary.getTotal());
        summaryMap.put("fixable", summary.getFixable());
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Severity severity : Severity.values()) {
            counts.put(severity.getSeverity(), summary.getCount(severity));
        }
        summaryMap.put("counts", counts);
        map.put("summary", summaryMap);

        List<Map<String, Object>> findings = new ArrayList<>();
        for (VulnerabilityFinding finding : report.getFindings()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", finding.getId());
            item.put("package", finding.getPackageName());
            item.put("version", finding.getVersion());
            item.put("fixVersion", finding.getFixVersion());
            item.put(
                    "severity",
                    finding.getSeverity() == null ? null : finding.getSeverity().getSeverity());
            item.put("description", finding.getDescription());
            item.put("links", finding.getLinks());
            findings.add(item);
        }
        map.put("findings", findings);
        map.put("findingsTruncated", report.isFindingsTruncated());
        map.put("message", report.getMessage());
        return map;
    }

    private static String epochToIso(long epochMillis) {
        return epochMillis <= 0 ? null : Instant.ofEpochMilli(epochMillis).toString();
    }
}
