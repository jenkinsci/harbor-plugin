package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WebhookRateLimiterTest {

    @Test
    void limitsPerSourceAndResetsAfterWindow() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(2, 1_000L);
        assertTrue(limiter.allow("10.0.0.1", 0L));
        assertTrue(limiter.allow("10.0.0.1", 10L));
        assertFalse(limiter.allow("10.0.0.1", 20L));
        assertTrue(limiter.allow("10.0.0.2", 20L));
        assertTrue(limiter.allow("10.0.0.1", 1_000L));
        assertTrue(limiter.allow("10.0.0.1", 1_001L));
        assertFalse(limiter.allow("10.0.0.1", 1_002L));
    }

    @Test
    void zeroMaxDisablesLimitingAndNullSourceUsesPlaceholder() {
        assertTrue(new WebhookRateLimiter(0, 1_000L).allow("10.0.0.1", 0L));
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);
        assertTrue(limiter.allow(null, 0L));
        assertFalse(limiter.allow("", 1L));
    }
}
