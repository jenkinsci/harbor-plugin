package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.action.model.EventType;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import io.jenkins.plugins.harbor.client.models.Artifact;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.client.models.VulnerabilityReport;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.util.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Scanner;
import org.junit.jupiter.api.Test;

/**
 * Contract tests against versioned Harbor API and webhook payload fixtures. Adding a Harbor
 * version should only require a fixture and an expectation here, not production changes.
 */
class ContractFixturesTest {

    private static String fixture(String name) {
        try (InputStream in =
                        ContractFixturesTest.class.getResourceAsStream("/io/jenkins/plugins/harbor/contracts/" + name);
                Scanner scanner = new Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            return scanner.hasNext() ? scanner.next() : "";
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read fixture " + name, e);
        }
    }

    @Test
    void artifactV11Contract() throws JsonProcessingException {
        Artifact artifact = JsonParser.toJava(fixture("harbor-v2.0-artifact-v11.json"), Artifact.class);
        assertTrue(artifact.getAdditionLinks().containsKey("vulnerabilities"));
        ScanOutcome outcome = ScanOverviewResolver.toOutcome(ScanOverviewResolver.select(artifact.getScanOverview()));
        assertNotNull(outcome);
        assertEquals(ScanStatus.SUCCESS, outcome.getScanStatus());
        assertEquals(Severity.High, outcome.getSeverity());
        assertEquals(12, outcome.getSummary().getTotal());
        assertEquals(5, outcome.getSummary().getFixable());
        assertEquals(1, outcome.getSummary().getCount(Severity.Critical));
        assertEquals(2, outcome.getSummary().getCount(Severity.High));
        assertEquals(5, outcome.getSummary().getCount(Severity.Medium));
        assertEquals(4, outcome.getSummary().getCount(Severity.Low));
        assertEquals("Trivy", outcome.getScannerName());
        assertEquals("22.04", artifact.getAnnotations().get("org.opencontainers.image.ref.name"));
        assertEquals("https://example.com/repo", artifact.getAnnotations().get("org.opencontainers.image.source"));
        assertEquals(1, artifact.getReferences().size());
        assertEquals(
                "sha256:2222222222222222222222222222222222222222222222222222222222222222",
                artifact.getReferences().get(0).get("child_digest"));
        assertEquals(1, artifact.getTags().size());
        assertEquals("22.04", artifact.getTags().get(0).getName());
        assertEquals(
                Instant.parse("2024-12-18T07:28:00Z").toEpochMilli(),
                artifact.getTags().get(0).getPushTime().getTime());
        assertEquals(
                Instant.parse("2024-12-18T07:29:00Z").toEpochMilli(),
                artifact.getTags().get(0).getPullTime().getTime());
        assertEquals(1, artifact.getLabels().size());
        assertEquals("production", artifact.getLabels().get(0).getName());
        assertEquals(1, artifact.getAccessories().size());
        assertEquals(
                "application/vnd.example.sbom", artifact.getAccessories().get(0).get("type"));
    }

    @Test
    void artifactLegacyV1Contract() throws JsonProcessingException {
        Artifact artifact = JsonParser.toJava(fixture("harbor-v2.0-artifact-legacy-v1.json"), Artifact.class);
        ScanOutcome outcome = ScanOverviewResolver.toOutcome(ScanOverviewResolver.select(artifact.getScanOverview()));
        assertNotNull(outcome);
        assertEquals(ScanStatus.SUCCESS, outcome.getScanStatus());
        assertEquals(Severity.Medium, outcome.getSeverity());
        assertEquals(3, outcome.getSummary().getTotal());
        assertEquals(1, outcome.getSummary().getFixable());
        assertEquals(2, outcome.getSummary().getCount(Severity.Medium));
    }

    @Test
    void vulnerabilitiesV11AndLegacyContracts() throws JsonProcessingException {
        Map<String, VulnerabilityReport> v11 = JsonParser.toJava(
                fixture("harbor-v2.0-vulnerabilities-v11.json"),
                new TypeReference<Map<String, VulnerabilityReport>>() {});
        VulnerabilityReport preferred = v11.get("application/vnd.security.vulnerability.report; version=1.1");
        assertNotNull(preferred);
        assertEquals(Severity.High, preferred.getSeverity());
        assertEquals("Trivy", preferred.getScanner().getName());
        assertEquals("CVE-2024-0001", preferred.getVulnerabilities().get(0).getId());
        assertEquals("openssl", preferred.getVulnerabilities().get(0).getPackageName());
        assertEquals("1.0.1", preferred.getVulnerabilities().get(0).getFixVersion());

        Map<String, VulnerabilityReport> legacy = JsonParser.toJava(
                fixture("harbor-v2.0-vulnerabilities-legacy-v1.json"),
                new TypeReference<Map<String, VulnerabilityReport>>() {});
        VulnerabilityReport fallback =
                legacy.get("application/vnd.scanner.adapter.vuln.report.harbor+json; version=1.0");
        assertNotNull(fallback);
        assertEquals(Severity.Medium, fallback.getSeverity());
        assertEquals("CVE-2024-0002", fallback.getVulnerabilities().get(0).getId());
    }

    @Test
    void webhookV11LegacyAndMultiResourceContracts() throws JsonProcessingException {
        WebhookEventPayload v11 =
                JsonParser.toJava(fixture("webhook-scanning-completed-v11.json"), WebhookEventPayload.class);
        assertEquals(EventType.SCANNING_COMPLETED, v11.getType());
        HarborWebhookEvent event = new HarborWebhookEvent(v11);
        assertEquals("sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6", event.getDigest());
        assertEquals(
                Severity.High,
                ScanOverviewResolver.select(event.getResourcesForDigest(event.getDigest())
                                .get(0)
                                .getScanOverview())
                        .getSeverity());

        WebhookEventPayload legacy =
                JsonParser.toJava(fixture("webhook-scanning-completed-legacy-v1.json"), WebhookEventPayload.class);
        HarborWebhookEvent legacyEvent = new HarborWebhookEvent(legacy);
        assertEquals(
                Severity.Medium,
                ScanOverviewResolver.select(legacyEvent
                                .getResourcesForDigest(legacyEvent.getDigest())
                                .get(0)
                                .getScanOverview())
                        .getSeverity());

        WebhookEventPayload multi =
                JsonParser.toJava(fixture("webhook-scanning-completed-multi-resource.json"), WebhookEventPayload.class);
        HarborWebhookEvent multiEvent = new HarborWebhookEvent(multi);
        assertEquals(3, multiEvent.getResources().size());
        assertEquals(
                2,
                multiEvent
                        .getResourcesForDigest(multiEvent.getResourceDigests().get(0))
                        .size());
    }
}
