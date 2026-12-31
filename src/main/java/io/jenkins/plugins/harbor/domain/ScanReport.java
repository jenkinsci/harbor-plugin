package io.jenkins.plugins.harbor.domain;

import io.jenkins.plugins.harbor.client.models.Severity;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Persisted, XStream-safe summary of one Harbor scan attempt attached to a Jenkins build.
 * Contains no credentials, request/response bodies, or secrets.
 */
public class ScanReport implements Serializable {
    private static final long serialVersionUID = 1L;

    private String serverName;
    private String serverBaseUrl;
    private String imageName;
    private String imageDigest;
    private String project;
    private String repository;
    private String scannerName;
    private String scannerVendor;
    private String scannerVersion;
    private String reportId;
    private ScanStatus scanStatus;
    private long startedAtEpochMillis;
    private long endedAtEpochMillis;
    private long durationMillis;
    private long generatedAtEpochMillis;
    private Severity severity;
    private VulnerabilitySummary summary = VulnerabilitySummary.empty();
    private Severity threshold;
    private ThresholdSource thresholdSource;
    private boolean abortPipeline;
    private boolean risk;
    private ReportDecision decision;
    private String harborArtifactUrl;
    private List<VulnerabilityFinding> findings = new ArrayList<>();
    private boolean findingsTruncated;
    private String message;

    public ScanReport() {
        // for serialization frameworks
    }

    public String getServerName() {
        return serverName;
    }

    public String getServerBaseUrl() {
        return serverBaseUrl;
    }

    public String getImageName() {
        return imageName;
    }

    public String getImageDigest() {
        return imageDigest;
    }

    public String getProject() {
        return project;
    }

    public String getRepository() {
        return repository;
    }

    public String getScannerName() {
        return scannerName;
    }

    public String getScannerVendor() {
        return scannerVendor;
    }

    public String getScannerVersion() {
        return scannerVersion;
    }

    public String getReportId() {
        return reportId;
    }

    public ScanStatus getScanStatus() {
        return scanStatus;
    }

    public long getStartedAtEpochMillis() {
        return startedAtEpochMillis;
    }

    public long getEndedAtEpochMillis() {
        return endedAtEpochMillis;
    }

    public long getDurationMillis() {
        return durationMillis;
    }

    public long getGeneratedAtEpochMillis() {
        return generatedAtEpochMillis;
    }

    public Severity getSeverity() {
        return severity;
    }

    public VulnerabilitySummary getSummary() {
        return summary == null ? VulnerabilitySummary.empty() : summary;
    }

    public Severity getThreshold() {
        return threshold;
    }

    public ThresholdSource getThresholdSource() {
        return thresholdSource;
    }

    public boolean isAbortPipeline() {
        return abortPipeline;
    }

    public boolean isRisk() {
        return risk;
    }

    public ReportDecision getDecision() {
        return decision;
    }

    public String getHarborArtifactUrl() {
        return harborArtifactUrl;
    }

    public List<VulnerabilityFinding> getFindings() {
        return findings == null ? Collections.emptyList() : Collections.unmodifiableList(findings);
    }

    public boolean isFindingsTruncated() {
        return findingsTruncated;
    }

    public String getMessage() {
        return message;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final ScanReport report = new ScanReport();

        private Builder() {}

        public Builder server(String name, String baseUrl) {
            report.serverName = name;
            report.serverBaseUrl = baseUrl;
            return this;
        }

        public Builder image(ExecutableImage image) {
            if (image != null) {
                report.imageName = image.getImageName();
                report.imageDigest = image.getImageDigest();
                report.project = image.getProject();
                report.repository = image.getRepository();
            }
            return this;
        }

        public Builder outcome(ScanOutcome outcome) {
            if (outcome != null) {
                report.scanStatus = outcome.getScanStatus();
                report.severity = outcome.getSeverity();
                report.summary = outcome.getSummary() == null ? VulnerabilitySummary.empty() : outcome.getSummary();
                report.reportId = outcome.getReportId();
                report.scannerName = outcome.getScannerName();
                report.scannerVendor = outcome.getScannerVendor();
                report.scannerVersion = outcome.getScannerVersion();
                report.durationMillis = outcome.getDurationMillis();
            }
            return this;
        }

        public Builder startedAt(long epochMillis) {
            report.startedAtEpochMillis = epochMillis;
            return this;
        }

        public Builder endedAt(long epochMillis) {
            report.endedAtEpochMillis = epochMillis;
            report.generatedAtEpochMillis = epochMillis;
            if (report.startedAtEpochMillis > 0 && epochMillis >= report.startedAtEpochMillis) {
                // Intentionally replaces the Harbor-reported scan duration (set by outcome())
                // with the step's wall-clock duration: the build report describes how long the
                // pipeline step waited, which is what Jenkins users compare against build history.
                report.durationMillis = epochMillis - report.startedAtEpochMillis;
            }
            return this;
        }

        public Builder scanStatus(ScanStatus scanStatus) {
            report.scanStatus = scanStatus;
            return this;
        }

        public Builder policy(Severity threshold, ThresholdSource source, boolean abortPipeline, boolean risk) {
            report.threshold = threshold;
            report.thresholdSource = source;
            report.abortPipeline = abortPipeline;
            report.risk = risk;
            return this;
        }

        public Builder decision(ReportDecision decision) {
            report.decision = decision;
            return this;
        }

        public Builder harborArtifactUrl(String url) {
            report.harborArtifactUrl = url;
            return this;
        }

        public Builder findings(List<VulnerabilityFinding> findings, boolean truncated) {
            report.findings = findings == null ? new ArrayList<>() : new ArrayList<>(findings);
            report.findingsTruncated = truncated;
            return this;
        }

        public Builder message(String message) {
            report.message = message;
            return this;
        }

        public ScanReport build() {
            return report;
        }
    }
}
