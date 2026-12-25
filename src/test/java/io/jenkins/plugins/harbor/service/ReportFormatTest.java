package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jenkins.plugins.harbor.action.HarborBuildBadgeAction;
import io.jenkins.plugins.harbor.action.HarborScanReportAction;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import io.jenkins.plugins.harbor.domain.VulnerabilityFinding;
import io.jenkins.plugins.harbor.domain.VulnerabilitySummary;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportFormatTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ScanReport sampleReport() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/library/ubuntu:22.04", "sha256:abc");
        EnumMap<Severity, Integer> counts = new EnumMap<>(Severity.class);
        counts.put(Severity.High, 2);
        counts.put(Severity.Low, 1);
        ScanOutcome outcome = new ScanOutcome(
                ScanStatus.SUCCESS,
                Severity.High,
                new VulnerabilitySummary(3, 2, counts),
                "report-1",
                "Trivy",
                "Aqua Security",
                "v0.76.2",
                2456L,
                null,
                null);
        List<VulnerabilityFinding> findings = Arrays.asList(
                new VulnerabilityFinding(
                        "CVE-2024-0001",
                        "openssl",
                        "1.0",
                        "1.1",
                        Severity.High,
                        "description",
                        Collections.singletonList("https://example.com/cve")),
                new VulnerabilityFinding("CVE-2024-0002", "zlib", "1.2", "", Severity.Low, null, null));
        return ScanReport.builder()
                .server("Harbor", "https://harbor.example.com/api/v2.0")
                .image(image)
                .outcome(outcome)
                .startedAt(1000L)
                .endedAt(3500L)
                .policy(Severity.High, ThresholdSource.GLOBAL_DEFAULT, true, true)
                .decision(ReportDecision.FAILED)
                .harborArtifactUrl(
                        "https://harbor.example.com/harbor/projects/library/repositories/ubuntu/artifacts-tab/artifacts/sha256:abc")
                .findings(findings, true)
                .message("threshold exceeded")
                .build();
    }

    @Test
    void jsonReportContainsStructuredFieldsAndNoSecrets() throws Exception {
        String json = ScanReportJson.toJson(sampleReport());
        JsonNode root = MAPPER.readTree(json);
        assertEquals("Harbor", root.get("server").asText());
        assertEquals("sha256:abc", root.get("digest").asText());
        assertEquals("Trivy", root.get("scanner").get("name").asText());
        assertEquals("Success", root.get("scanStatus").asText());
        assertEquals("High", root.get("severity").asText());
        assertEquals("High", root.get("threshold").asText());
        assertEquals("GLOBAL_DEFAULT", root.get("thresholdSource").asText());
        assertEquals("FAILED", root.get("decision").asText());
        assertEquals(3, root.get("summary").get("total").asInt());
        assertEquals(2, root.get("summary").get("fixable").asInt());
        assertEquals(2, root.get("summary").get("counts").get("High").asInt());
        assertEquals(2, root.get("findings").size());
        assertTrue(root.get("findingsTruncated").asBoolean());
        assertTrue(root.get("findings").get(0).get("package").asText().equals("openssl"));
        assertFalse(json.contains("password"));
        assertFalse(json.contains("Harbor12345"));
    }

    @Test
    void sarifReportHasValidStructureAndLevels() throws Exception {
        String sarif = SarifReportWriter.toSarif(sampleReport());
        JsonNode root = MAPPER.readTree(sarif);
        assertEquals("2.1.0", root.get("version").asText());
        assertTrue(root.has("$schema"));
        JsonNode run = root.get("runs").get(0);
        assertEquals("Harbor Plugin", run.get("tool").get("driver").get("name").asText());
        assertEquals(2, run.get("tool").get("driver").get("rules").size());
        assertEquals(2, run.get("results").size());
        assertEquals("error", run.get("results").get(0).get("level").asText());
        assertEquals("note", run.get("results").get(1).get("level").asText());
        assertEquals("CVE-2024-0002", run.get("results").get(1).get("ruleId").asText());
        assertEquals("FAILED", run.get("properties").get("decision").asText());
        assertTrue(run.get("results")
                .get(0)
                .get("locations")
                .get(0)
                .get("physicalLocation")
                .get("artifactLocation")
                .get("uri")
                .asText()
                .contains("sha256:abc"));
    }

    @Test
    void reportSupportsNullAndEmptyInputs() throws Exception {
        JsonNode emptyJson = MAPPER.readTree(ScanReportJson.toJson(null));
        assertTrue(emptyJson.isEmpty());
        JsonNode emptySarif = MAPPER.readTree(SarifReportWriter.toSarif(null));
        assertEquals("2.1.0", emptySarif.get("version").asText());
        assertEquals(0, emptySarif.get("runs").get(0).get("results").size());

        ScanReport minimal = ScanReport.builder().build();
        assertEquals(0, minimal.getSummary().getTotal());
        assertTrue(minimal.getFindings().isEmpty());
        Map<String, Object> map = ScanReportJson.toMap(minimal);
        assertEquals("CLOSED_PLACEHOLDER", map.getOrDefault("missing", "CLOSED_PLACEHOLDER"));
    }

    @Test
    void sarifReportMatchesOfficialSarif210Schema() throws Exception {
        JsonNode schema;
        try (java.io.InputStream in = ReportFormatTest.class.getResourceAsStream(
                "/io/jenkins/plugins/harbor/contracts/sarif-schema-2.1.0.json")) {
            assertTrue(in != null, "SARIF schema fixture not found");
            schema = MAPPER.readTree(in);
        }
        SarifSchemaValidator.validate(schema, MAPPER.readTree(SarifReportWriter.toSarif(sampleReport())));
        SarifSchemaValidator.validate(schema, MAPPER.readTree(SarifReportWriter.toSarif(null)));
        SarifSchemaValidator.validate(
                schema,
                MAPPER.readTree(SarifReportWriter.toSarif(
                        ScanReport.builder().decision(ReportDecision.PASSED).build())));
    }

    @Test
    void harborUrlBuilderStripsApiSuffixAndKeepsPortalPath() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/library/ubuntu:22.04", "sha256:abc");
        assertEquals(
                "https://harbor.example.com/harbor/projects/library/repositories/ubuntu/artifacts-tab/artifacts/sha256:abc",
                HarborUrlBuilder.artifactUrl("https://harbor.example.com/api/v2.0/", image));
        assertEquals(
                "http://localhost:8080/harbor/projects/library/repositories/ubuntu/artifacts-tab/artifacts/sha256:abc",
                HarborUrlBuilder.artifactUrl("http://localhost:8080/api/v2.0", image));
        assertEquals("", HarborUrlBuilder.artifactUrl(null, image));
    }

    @Test
    void harborUrlBuilderAndActionsRejectNonHttpSchemesAndInvalidUrls() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/library/ubuntu:22.04", "sha256:abc");
        for (String invalid : new String[] {
            "",
            "   ",
            "javascript:alert(1)",
            "JAVASCRIPT:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "ftp://harbor.example.com/api/v2.0",
            "file:///etc/passwd",
            "https:///no-host",
            "not a url"
        }) {
            assertNotNull(HarborUrlBuilder.validateBaseUrl(invalid), invalid);
            assertNull(HarborUrlBuilder.safeHttpUrl(invalid), invalid);
            assertEquals("", HarborUrlBuilder.artifactUrl(invalid, image), invalid);
            assertNull(new HarborBuildBadgeAction(invalid).getUrlName(), invalid);
            ScanReport report = ScanReport.builder().harborArtifactUrl(invalid).build();
            assertNull(new HarborScanReportAction(report).getHarborArtifactUrl(), invalid);
        }

        assertNull(HarborUrlBuilder.validateBaseUrl("https://harbor.example.com/api/v2.0"));
        assertNull(HarborUrlBuilder.validateBaseUrl("http://localhost:8080/api/v2.0"));
        assertEquals(
                "https://harbor.example.com/harbor/projects/library/repositories/ubuntu/artifacts-tab/artifacts/sha256:abc",
                new HarborBuildBadgeAction(
                                "https://harbor.example.com/harbor/projects/library/repositories/ubuntu/artifacts-tab/artifacts/sha256:abc")
                        .getUrlName());
    }
}
