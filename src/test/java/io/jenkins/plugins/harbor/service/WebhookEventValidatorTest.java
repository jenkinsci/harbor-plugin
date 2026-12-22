package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import io.jenkins.plugins.harbor.util.JsonParser;
import org.junit.jupiter.api.Test;

class WebhookEventValidatorTest {
    private static final String DIGEST = "sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6";

    private static HarborWebhookEvent event(String type, String digest) throws Exception {
        String json = "{\"type\":\"" + type + "\",\"event_data\":{"
                + "\"repository\":{\"name\":\"ubuntu\",\"namespace\":\"library\"},"
                + "\"resources\":[{\"digest\":\"" + digest + "\",\"tag\":\"22.04\","
                + "\"scan_overview\":{\"application/vnd.security.vulnerability.report; version=1.1\":"
                + "{\"scan_status\":\"Success\",\"severity\":\"High\"}}}]}}";
        return new HarborWebhookEvent(JsonParser.toJava(json, WebhookEventPayload.class));
    }

    @Test
    void acceptsMatchingScanningCompletedEvent() throws Exception {
        assertNull(WebhookEventValidator.validationError(event("SCANNING_COMPLETED", DIGEST), DIGEST));
    }

    @Test
    void rejectsNullUnsupportedTypeAndDigestMismatch() throws Exception {
        assertNotNull(WebhookEventValidator.validationError(null, DIGEST));
        assertNotNull(WebhookEventValidator.validationError(event("PUSH_ARTIFACT", DIGEST), DIGEST));
        assertNotNull(WebhookEventValidator.validationError(event("SCANNING_COMPLETED", DIGEST), null));
        assertNotNull(WebhookEventValidator.validationError(event("SCANNING_COMPLETED", DIGEST), "sha256:other"));
    }

    @Test
    void reportsMalformedPayloadMessage() throws Exception {
        HarborWebhookEvent event = event("SCANNING_COMPLETED", DIGEST);
        event.setWebhookEventPayload(null);
        String error = WebhookEventValidator.validationError(event, DIGEST);
        assertEquals("Webhook payload is required", error);
    }
}
