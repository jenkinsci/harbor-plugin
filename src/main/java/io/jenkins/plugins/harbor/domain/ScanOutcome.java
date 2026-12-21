package io.jenkins.plugins.harbor.domain;

import io.jenkins.plugins.harbor.client.models.Severity;
import java.io.Serializable;
import java.util.Date;

/**
 * Harbor scan result summary mapped into the plugin domain model.
 */
public class ScanOutcome implements Serializable {
    private static final long serialVersionUID = 1L;

    private ScanStatus scanStatus;
    private Severity severity;
    private VulnerabilitySummary summary;
    private String reportId;
    private String scannerName;
    private String scannerVendor;
    private String scannerVersion;
    private long durationMillis;
    private Date startTime;
    private Date endTime;
    private boolean vulnerabilityAdditionAvailable;

    public ScanOutcome() {
        // for serialization frameworks
    }

    public ScanOutcome(
            ScanStatus scanStatus,
            Severity severity,
            VulnerabilitySummary summary,
            String reportId,
            String scannerName,
            String scannerVendor,
            String scannerVersion,
            long durationMillis,
            Date startTime,
            Date endTime) {
        this.scanStatus = scanStatus;
        this.severity = severity;
        this.summary = summary;
        this.reportId = reportId;
        this.scannerName = scannerName;
        this.scannerVendor = scannerVendor;
        this.scannerVersion = scannerVersion;
        this.durationMillis = durationMillis;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    public ScanStatus getScanStatus() {
        return scanStatus;
    }

    public Severity getSeverity() {
        return severity;
    }

    public VulnerabilitySummary getSummary() {
        return summary;
    }

    public String getReportId() {
        return reportId;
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

    public long getDurationMillis() {
        return durationMillis;
    }

    public Date getStartTime() {
        return startTime;
    }

    public Date getEndTime() {
        return endTime;
    }

    /**
     * Whether the Harbor artifact response advertised a vulnerabilities addition link, allowing
     * detailed findings to be fetched without issuing blindly failing extra requests.
     */
    public boolean isVulnerabilityAdditionAvailable() {
        return vulnerabilityAdditionAvailable;
    }

    public void setVulnerabilityAdditionAvailable(boolean vulnerabilityAdditionAvailable) {
        this.vulnerabilityAdditionAvailable = vulnerabilityAdditionAvailable;
    }
}
