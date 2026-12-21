package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.VulnerabilityFinding;
import io.jenkins.plugins.harbor.util.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Produces a SARIF 2.1.0 document from a scan report so downstream tools (GitHub code scanning,
 * DefectDojo, etc.) can consume Harbor findings without scraping Jenkins logs.
 */
public final class SarifReportWriter {
    public static final String SARIF_VERSION = "2.1.0";
    public static final String SARIF_SCHEMA = "https://json.schemastore.org/sarif-2.1.0.json";

    private SarifReportWriter() {}

    public static String toSarif(ScanReport report) {
        return JsonParser.toJson(toSarifMap(report));
    }

    public static Map<String, Object> toSarifMap(ScanReport report) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$schema", SARIF_SCHEMA);
        root.put("version", SARIF_VERSION);

        Map<String, Object> driver = new LinkedHashMap<>();
        driver.put("name", "Harbor Plugin");
        driver.put("informationUri", "https://plugins.jenkins.io/harbor/");

        List<Map<String, Object>> rules = new ArrayList<>();
        List<Map<String, Object>> results = new ArrayList<>();
        Set<String> ruleIds = new LinkedHashSet<>();
        String artifactUri = artifactUri(report);

        if (report != null) {
            for (VulnerabilityFinding finding : report.getFindings()) {
                String ruleId = ruleId(finding);
                if (ruleIds.add(ruleId)) {
                    Map<String, Object> rule = new LinkedHashMap<>();
                    rule.put("id", ruleId);
                    Map<String, Object> shortDescription = new LinkedHashMap<>();
                    shortDescription.put(
                            "text",
                            "Vulnerability " + ruleId
                                    + (finding.getSeverity() == null
                                            ? ""
                                            : " (" + finding.getSeverity().getSeverity() + ")"));
                    rule.put("shortDescription", shortDescription);
                    rules.add(rule);
                }

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("ruleId", ruleId);
                result.put("level", sarifLevel(finding.getSeverity()));
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("text", findingMessage(finding));
                result.put("message", message);

                Map<String, Object> artifactLocation = new LinkedHashMap<>();
                artifactLocation.put("uri", artifactUri);
                Map<String, Object> physicalLocation = new LinkedHashMap<>();
                physicalLocation.put("artifactLocation", artifactLocation);
                Map<String, Object> location = new LinkedHashMap<>();
                location.put("physicalLocation", physicalLocation);
                List<Map<String, Object>> locations = new ArrayList<>();
                locations.add(location);
                result.put("locations", locations);

                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put(
                        "severity",
                        finding.getSeverity() == null
                                ? "Unknown"
                                : finding.getSeverity().getSeverity());
                properties.put("package", finding.getPackageName());
                properties.put("version", finding.getVersion());
                properties.put("fixVersion", finding.getFixVersion());
                result.put("properties", properties);
                results.add(result);
            }
        }
        driver.put("rules", rules);

        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("driver", driver);
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("tool", tool);
        run.put("results", results);

        Map<String, Object> runProperties = new LinkedHashMap<>();
        if (report != null) {
            runProperties.put(
                    "decision",
                    report.getDecision() == null ? null : report.getDecision().name());
            runProperties.put(
                    "severity",
                    report.getSeverity() == null ? null : report.getSeverity().getSeverity());
            runProperties.put(
                    "threshold",
                    report.getThreshold() == null ? null : report.getThreshold().getSeverity());
            runProperties.put(
                    "scanStatus",
                    report.getScanStatus() == null
                            ? null
                            : report.getScanStatus().getDisplayValue());
            runProperties.put("server", report.getServerName());
            runProperties.put("digest", report.getImageDigest());
        }
        run.put("properties", runProperties);

        List<Map<String, Object>> runs = new ArrayList<>();
        runs.add(run);
        root.put("runs", runs);
        return root;
    }

    private static String artifactUri(ScanReport report) {
        if (report == null) {
            return "harbor-image";
        }
        String image = report.getImageName() == null ? "harbor-image" : report.getImageName();
        String digest = report.getImageDigest();
        if (digest != null && !digest.isEmpty() && !image.contains("@")) {
            return image + "@" + digest;
        }
        return image;
    }

    private static String ruleId(VulnerabilityFinding finding) {
        String id = finding.getId();
        return id == null || id.trim().isEmpty() ? "HARBOR-FINDING" : id.trim();
    }

    private static String findingMessage(VulnerabilityFinding finding) {
        StringBuilder builder = new StringBuilder();
        builder.append(ruleId(finding));
        if (finding.getPackageName() != null) {
            builder.append(" in package ").append(finding.getPackageName());
            if (finding.getVersion() != null) {
                builder.append(" ").append(finding.getVersion());
            }
        }
        if (finding.getFixVersion() != null && !finding.getFixVersion().isEmpty()) {
            builder.append(" (fixed in ").append(finding.getFixVersion()).append(")");
        }
        if (finding.getDescription() != null && !finding.getDescription().isEmpty()) {
            builder.append(": ").append(finding.getDescription());
        }
        return builder.toString();
    }

    private static String sarifLevel(Severity severity) {
        if (severity == null) {
            return "warning";
        }
        switch (severity) {
            case Critical:
            case High:
                return "error";
            case Medium:
            case Unknown:
                return "warning";
            case Low:
            case Negligible:
                return "note";
            case None:
            default:
                return "none";
        }
    }
}
