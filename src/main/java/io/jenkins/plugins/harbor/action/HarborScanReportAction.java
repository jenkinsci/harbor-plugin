package io.jenkins.plugins.harbor.action;

import hudson.model.Action;
import hudson.model.Api;
import hudson.model.Item;
import hudson.model.Run;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.VulnerabilityFinding;
import io.jenkins.plugins.harbor.domain.VulnerabilitySummary;
import io.jenkins.plugins.harbor.service.HarborUrlBuilder;
import io.jenkins.plugins.harbor.service.SarifReportWriter;
import io.jenkins.plugins.harbor.service.ScanReportJson;
import java.io.IOException;
import java.io.Serializable;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletResponse;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.StaplerRequest;
import org.kohsuke.stapler.StaplerResponse;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;

/**
 * Persisted build action exposing the structured Harbor scan report through the build page,
 * Jenkins remote API, stable JSON endpoint, and SARIF 2.1.0 endpoint.
 */
@ExportedBean
public class HarborScanReportAction implements Action, Serializable {
    private static final long serialVersionUID = 1L;
    public static final String URL_NAME = "harbor-scan-report";

    private ScanReport report;

    public HarborScanReportAction() {
        // for serialization frameworks
    }

    public HarborScanReportAction(ScanReport report) {
        this.report = report;
    }

    public ScanReport getReport() {
        return report;
    }

    public Api getApi() {
        return new Api(this);
    }

    @Override
    public String getIconFileName() {
        return "/plugin/harbor/images/harbor.svg";
    }

    @Override
    public String getDisplayName() {
        return "Harbor Scan Report";
    }

    @Override
    public String getUrlName() {
        return URL_NAME;
    }

    @Exported(visibility = 2)
    public String getServer() {
        return report == null ? null : report.getServerName();
    }

    @Exported(visibility = 2)
    public String getServerBaseUrl() {
        return report == null ? null : report.getServerBaseUrl();
    }

    @Exported(visibility = 2)
    public String getImage() {
        return report == null ? null : report.getImageName();
    }

    @Exported(visibility = 2)
    public String getDigest() {
        return report == null ? null : report.getImageDigest();
    }

    @Exported(visibility = 2)
    public String getProject() {
        return report == null ? null : report.getProject();
    }

    @Exported(visibility = 2)
    public String getRepository() {
        return report == null ? null : report.getRepository();
    }

    @Exported(visibility = 2)
    public String getScannerName() {
        return report == null ? null : report.getScannerName();
    }

    @Exported(visibility = 2)
    public String getScannerVendor() {
        return report == null ? null : report.getScannerVendor();
    }

    @Exported(visibility = 2)
    public String getScannerVersion() {
        return report == null ? null : report.getScannerVersion();
    }

    @Exported(visibility = 2)
    public String getReportId() {
        return report == null ? null : report.getReportId();
    }

    @Exported(visibility = 2)
    public String getScanStatus() {
        return report == null || report.getScanStatus() == null
                ? null
                : report.getScanStatus().getDisplayValue();
    }

    @Exported(visibility = 2)
    public String getSeverity() {
        return report == null || report.getSeverity() == null
                ? null
                : report.getSeverity().getSeverity();
    }

    @Exported(visibility = 2)
    public String getThreshold() {
        return report == null || report.getThreshold() == null
                ? null
                : report.getThreshold().getSeverity();
    }

    @Exported(visibility = 2)
    public String getThresholdSource() {
        return report == null || report.getThresholdSource() == null
                ? null
                : report.getThresholdSource().name();
    }

    @Exported(visibility = 2)
    public boolean isAbortPipeline() {
        return report != null && report.isAbortPipeline();
    }

    @Exported(visibility = 2)
    public boolean isRisk() {
        return report != null && report.isRisk();
    }

    @Exported(visibility = 2)
    public String getDecision() {
        return report == null || report.getDecision() == null
                ? null
                : report.getDecision().name();
    }

    @Exported(visibility = 2)
    public int getTotal() {
        return report == null ? 0 : report.getSummary().getTotal();
    }

    @Exported(visibility = 2)
    public int getFixable() {
        return report == null ? 0 : report.getSummary().getFixable();
    }

    @Exported(visibility = 2)
    public Map<String, Integer> getSeverityCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        VulnerabilitySummary summary = report == null ? VulnerabilitySummary.empty() : report.getSummary();
        for (Severity severity : Severity.values()) {
            counts.put(severity.getSeverity(), summary.getCount(severity));
        }
        return counts;
    }

    @Exported(visibility = 2)
    public long getStartedAtEpochMillis() {
        return report == null ? 0 : report.getStartedAtEpochMillis();
    }

    @Exported(visibility = 2)
    public long getEndedAtEpochMillis() {
        return report == null ? 0 : report.getEndedAtEpochMillis();
    }

    @Exported(visibility = 2)
    public long getDurationMillis() {
        return report == null ? 0 : report.getDurationMillis();
    }

    @Exported(visibility = 2)
    public String getHarborArtifactUrl() {
        return report == null ? null : HarborUrlBuilder.safeHttpUrl(report.getHarborArtifactUrl());
    }

    @Exported(visibility = 2)
    public boolean isFindingsTruncated() {
        return report != null && report.isFindingsTruncated();
    }

    @Exported(visibility = 2)
    public String getMessage() {
        return report == null ? null : report.getMessage();
    }

    @Exported(visibility = 2)
    public List<ExportedFinding> getFindings() {
        List<ExportedFinding> exported = new ArrayList<>();
        if (report != null) {
            for (VulnerabilityFinding finding : report.getFindings()) {
                exported.add(new ExportedFinding(finding));
            }
        }
        return exported;
    }

    public String getJsonReport() {
        return ScanReportJson.toJson(report);
    }

    public String getSarifReport() {
        return SarifReportWriter.toSarif(report);
    }

    @SuppressWarnings("lgtm[jenkins/csrf]")
    public void doJson(StaplerRequest req, StaplerResponse rsp) throws IOException {
        Run<?, ?> run = req.findAncestorObject(Run.class);
        if (run != null) {
            run.checkPermission(Item.READ);
        } else {
            Jenkins.get().checkPermission(Jenkins.READ);
        }
        writeResponse(rsp, "application/json;charset=UTF-8", "harbor-scan-report.json", getJsonReport());
    }

    @SuppressWarnings("lgtm[jenkins/csrf]")
    public void doSarif(StaplerRequest req, StaplerResponse rsp) throws IOException {
        Run<?, ?> run = req.findAncestorObject(Run.class);
        if (run != null) {
            run.checkPermission(Item.READ);
        } else {
            Jenkins.get().checkPermission(Jenkins.READ);
        }
        writeResponse(rsp, "application/sarif+json;charset=UTF-8", "harbor-scan-report.sarif", getSarifReport());
    }

    private void writeResponse(StaplerResponse rsp, String contentType, String filename, String body)
            throws IOException {
        rsp.setStatus(HttpServletResponse.SC_OK);
        rsp.setContentType(contentType);
        rsp.setHeader("Content-Disposition", "inline; filename=\"" + filename + "\"");
        rsp.setHeader("X-Content-Type-Options", "nosniff");
        try (Writer writer = rsp.getWriter()) {
            writer.write(body);
        }
    }

    @ExportedBean
    public static class ExportedFinding implements Serializable {
        private static final long serialVersionUID = 1L;
        private final String id;
        private final String packageName;
        private final String version;
        private final String fixVersion;
        private final String severity;
        private final String description;
        private final List<String> links;

        public ExportedFinding(VulnerabilityFinding finding) {
            this.id = finding.getId();
            this.packageName = finding.getPackageName();
            this.version = finding.getVersion();
            this.fixVersion = finding.getFixVersion();
            this.severity =
                    finding.getSeverity() == null ? null : finding.getSeverity().getSeverity();
            this.description = finding.getDescription();
            this.links = finding.getLinks();
        }

        @Exported(visibility = 2)
        public String getId() {
            return id;
        }

        @Exported(visibility = 2)
        public String getPackageName() {
            return packageName;
        }

        @Exported(visibility = 2)
        public String getVersion() {
            return version;
        }

        @Exported(visibility = 2)
        public String getFixVersion() {
            return fixVersion;
        }

        @Exported(visibility = 2)
        public String getSeverity() {
            return severity;
        }

        @Exported(visibility = 2)
        public String getDescription() {
            return description;
        }

        @Exported(visibility = 2)
        public List<String> getLinks() {
            return links;
        }
    }
}
