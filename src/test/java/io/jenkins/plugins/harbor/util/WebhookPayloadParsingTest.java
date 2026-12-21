package io.jenkins.plugins.harbor.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.action.model.EventType;
import io.jenkins.plugins.harbor.action.model.VulnerabilityScanStatus;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import io.jenkins.plugins.harbor.client.models.NativeReportSummary;
import io.jenkins.plugins.harbor.client.models.Severity;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Scanner;
import org.junit.jupiter.api.Test;

/**
 * Deserializes a real Harbor SCANNING_COMPLETED webhook payload fixture to guard the wire format
 * contract between Harbor and this plugin.
 */
class WebhookPayloadParsingTest {

    private static final String MIME_TYPE_V11 = "application/vnd.security.vulnerability.report; version=1.1";

    @Test
    void parsesScanningCompletedPayload() throws JsonProcessingException {
        WebhookEventPayload payload =
                JsonParser.toJava(readFixture("webhook-scanning-completed.json"), WebhookEventPayload.class);

        assertEquals(EventType.SCANNING_COMPLETED, payload.getType());
        assertEquals("admin", payload.getOperator());
        assertEquals(1734526190L, payload.getOccurAt());

        assertEquals(1, payload.getEventData().getResources().length);
        assertEquals(
                "sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6",
                payload.getEventData().getResources()[0].getDigest());
        assertEquals("22.04", payload.getEventData().getResources()[0].getTag());
        assertEquals("library", payload.getEventData().getRepository().getNamespace());
        assertEquals("ubuntu", payload.getEventData().getRepository().getName());

        HashMap<String, NativeReportSummary> scanOverview =
                payload.getEventData().getResources()[0].getScanOverview();
        assertNotNull(scanOverview);
        NativeReportSummary summary = scanOverview.get(MIME_TYPE_V11);
        assertNotNull(summary, "scan_overview must be keyed by the v1.1 vulnerability mime type");
        assertEquals(VulnerabilityScanStatus.SUCCESS, summary.getScanStatus());
        assertEquals(Severity.High, summary.getSeverity());
        assertEquals(12, summary.getSummary().getTotal());
        assertEquals(5, summary.getSummary().getFixable());
        assertEquals(Integer.valueOf(1), summary.getSummary().getSummary().get(Severity.Critical));
    }

    @Test
    void harborWebhookEventExtractsIdentityFromPayload() throws JsonProcessingException {
        WebhookEventPayload payload =
                JsonParser.toJava(readFixture("webhook-scanning-completed.json"), WebhookEventPayload.class);
        HarborWebhookEvent event = new HarborWebhookEvent(payload);

        assertEquals("sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6", event.getDigest());
        assertEquals("ubuntu", event.getName());
        assertEquals("library", event.getNamespace());
        assertEquals("22.04", event.getTag());
        assertEquals(
                "library/ubuntu:22.04@sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6",
                event.getImageName());
    }

    @Test
    void unknownFieldsAreIgnored() throws JsonProcessingException {
        // Harbor adds new payload fields across versions; the plugin must not break on them.
        String json = "{\"type\":\"SCANNING_COMPLETED\",\"future_field\":{\"a\":1},"
                + "\"event_data\":{\"resources\":[],\"repository\":{\"name\":\"r\",\"namespace\":\"n\"}}}";
        WebhookEventPayload payload = JsonParser.toJava(json, WebhookEventPayload.class);
        assertEquals(EventType.SCANNING_COMPLETED, payload.getType());
        assertEquals(0, payload.getEventData().getResources().length);
    }

    private static String readFixture(String name) {
        try (InputStream in =
                        WebhookPayloadParsingTest.class.getResourceAsStream("/io/jenkins/plugins/harbor/" + name);
                Scanner scanner = new Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            return scanner.hasNext() ? scanner.next() : "";
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read fixture " + name, e);
        }
    }
}
