package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.action.model.EventType;

/**
 * Pure validation helpers for Harbor webhook events used by the Pipeline step.
 */
public final class WebhookEventValidator {
    private WebhookEventValidator() {}

    /**
     * @return {@code null} when the event is a valid terminal scan event for the given digest,
     *     otherwise a short validation error message
     */
    public static String validationError(HarborWebhookEvent event, String imageDigest) {
        if (event == null || event.getWebhookEventPayload() == null) {
            return "Webhook payload is required";
        }
        EventType eventType = event.getWebhookEventPayload().getType();
        if (eventType == null || !eventType.isTerminalScanEvent()) {
            return "Unsupported Harbor webhook event type";
        }
        try {
            HarborWebhookEvent.validate(event.getWebhookEventPayload());
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        if (imageDigest == null || event.getResourcesForDigest(imageDigest).isEmpty()) {
            return "Webhook event does not match the image digest";
        }
        return null;
    }
}
