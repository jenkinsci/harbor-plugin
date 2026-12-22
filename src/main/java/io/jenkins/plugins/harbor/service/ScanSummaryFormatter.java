package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.VulnerabilitySummary;

/**
 * Renders a short, JUnit-style scan summary for the build console and a human-readable failure
 * message when the severity threshold aborts the pipeline. Pure formatting only; no Jenkins
 * dependencies.
 */
public final class ScanSummaryFormatter {
    private static final Severity[] SEVERITY_ORDER = {
        Severity.Critical, Severity.High, Severity.Medium, Severity.Low, Severity.Negligible, Severity.Unknown
    };

    private ScanSummaryFormatter() {}

    /** Multi-line console block printed for evaluated scan outcomes (pass or threshold failure). */
    public static String consoleSummary(ScanReport report) {
        VulnerabilitySummary summary = report.getSummary();
        StringBuilder block = new StringBuilder();
        block.append("----- Harbor Scan Summary -----\n");
        block.append("Image:           ").append(orUnknown(report.getImageName()));
        if (report.getImageDigest() != null && !report.getImageDigest().isEmpty()) {
            block.append(" (").append(report.getImageDigest()).append(")");
        }
        block.append("\n");
        String scanner = scannerLabel(report);
        if (scanner != null) {
            block.append("Scanner:         ").append(scanner).append("\n");
        }
        block.append("Overall severity: ").append(severityLabel(report)).append("\n");
        block.append("Vulnerabilities:  ")
                .append(summary.getTotal())
                .append(" total, ")
                .append(summary.getFixable())
                .append(" fixable - ")
                .append(countsBySeverity(summary, report.getThreshold()))
                .append("\n");
        block.append("Threshold:        ").append(thresholdLabel(report)).append("\n");
        block.append("Result:           ").append(resultLine(report)).append("\n");
        String url = report.getHarborArtifactUrl();
        if (url != null && !url.isEmpty()) {
            block.append("Harbor:           ").append(url).append("\n");
        }
        block.append("-----------------------------");
        return block.toString();
    }

    /** Single-line, actionable failure message used as the {@code AbortException} text. */
    public static String failureMessage(ScanReport report) {
        Severity threshold = report.getThreshold();
        StringBuilder blocking = new StringBuilder();
        for (Severity severity : SEVERITY_ORDER) {
            int count = report.getSummary().getCount(severity);
            if (count > 0 && SeverityPolicy.isRisk(severity, threshold)) {
                if (blocking.length() > 0) {
                    blocking.append(", ");
                }
                blocking.append(count).append(" ").append(severity.getSeverity());
            }
        }
        StringBuilder message = new StringBuilder();
        message.append("Harbor scan failed the security policy for '")
                .append(orUnknown(report.getImageName()))
                .append("'");
        if (blocking.length() > 0) {
            message.append(": found ").append(blocking).append(" at or above the acceptable severity threshold");
        } else {
            message.append(": overall severity ")
                    .append(severityLabel(report))
                    .append(" is at or above the acceptable severity threshold");
        }
        message.append(" - acceptable severity threshold: ")
                .append(thresholdLabel(report))
                .append(". ")
                .append("Fix the image vulnerabilities or adjust the acceptable severity threshold ")
                .append("(pipeline step, Harbor server, or global configuration)");
        String url = report.getHarborArtifactUrl();
        if (url != null && !url.isEmpty()) {
            message.append(". Details: ").append(url);
        }
        return message.toString();
    }

    private static String countsBySeverity(VulnerabilitySummary summary, Severity threshold) {
        StringBuilder counts = new StringBuilder();
        for (Severity severity : SEVERITY_ORDER) {
            if (counts.length() > 0) {
                counts.append(", ");
            }
            counts.append(severity.getSeverity()).append(": ").append(summary.getCount(severity));
        }
        return counts.toString();
    }

    private static String resultLine(ScanReport report) {
        ReportDecision decision = report.getDecision();
        if (decision == ReportDecision.FAILED) {
            return "FAILED - pipeline aborted: vulnerabilities at or above the acceptable severity threshold";
        }
        if (decision == ReportDecision.PASSED_WITH_FINDINGS) {
            return "PASSED WITH FINDINGS - vulnerabilities at or above the threshold, but abortPipeline is disabled";
        }
        return "PASSED - no vulnerabilities at or above the acceptable severity threshold";
    }

    private static String thresholdLabel(ScanReport report) {
        Severity threshold = report.getThreshold();
        if (threshold == null) {
            return null;
        }
        String source = report.getThresholdSource() == null
                ? null
                : report.getThresholdSource().getDisplayName();
        return source == null ? threshold.getSeverity() : threshold.getSeverity() + " (" + source + ")";
    }

    private static String severityLabel(ScanReport report) {
        Severity severity = report.getSeverity();
        return severity == null ? Severity.Unknown.getSeverity() : severity.getSeverity();
    }

    private static String scannerLabel(ScanReport report) {
        if (report.getScannerName() == null || report.getScannerName().isEmpty()) {
            return null;
        }
        String version = report.getScannerVersion();
        return version == null || version.isEmpty() ? report.getScannerName() : report.getScannerName() + " " + version;
    }

    private static String orUnknown(String value) {
        return value == null || value.isEmpty() ? "<unknown>" : value;
    }
}
