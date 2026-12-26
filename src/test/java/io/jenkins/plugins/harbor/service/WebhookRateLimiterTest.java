package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WebhookRateLimiterTest {

    @Test
    void existingSourceRemainsLimitedAtCapacity() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);

        for (int i = 0; i < WebhookRateLimiter.MAX_TRACKED_KEYS; i++) {
            assertTrue(limiter.allow("source-" + i, 0L));
        }

        assertFalse(limiter.allow("source-0", 1L));
        assertFalse(limiter.allow("source-1", 1L));
    }

    @Test
    void evictsLeastRecentlyUsedSourceAtCapacity() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);

        for (int i = 0; i < WebhookRateLimiter.MAX_TRACKED_KEYS; i++) {
            assertTrue(limiter.allow("source-" + i, 0L));
        }

        assertFalse(limiter.allow("source-0", 1L));

        assertTrue(limiter.allow("new-source", 2L));

        assertFalse(limiter.allow("source-0", 3L));
        assertFalse(limiter.allow("source-2", 3L));
        assertTrue(limiter.allow("source-1", 3L));
    }

    @Test
    void prunesExpiredSourcesBeforeEvictingActiveSources() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);

        assertTrue(limiter.allow("expired-source", 0L));

        for (int i = 1; i < WebhookRateLimiter.MAX_TRACKED_KEYS; i++) {
            assertTrue(limiter.allow("source-" + i, 500L));
        }

        assertFalse(limiter.allow("expired-source", 600L));

        assertTrue(limiter.allow("new-source", 1_000L));

        assertFalse(limiter.allow("source-1", 1_001L));
        assertFalse(limiter.allow("source-2", 1_001L));
        assertFalse(limiter.allow("new-source", 1_001L));
    }

    @Test
    void preservesActiveCountersDuringRepeatedEvictions() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);

        for (int i = 0; i < WebhookRateLimiter.MAX_TRACKED_KEYS; i++) {
            assertTrue(limiter.allow("source-" + i, 0L));
        }

        assertTrue(limiter.allow("new-source-1", 100L));
        assertTrue(limiter.allow("new-source-2", 200L));
        assertTrue(limiter.allow("new-source-3", 300L));

        assertFalse(limiter.allow("source-3", 400L));
        assertFalse(limiter.allow("new-source-1", 400L));
        assertFalse(limiter.allow("new-source-2", 400L));
        assertFalse(limiter.allow("new-source-3", 400L));
    }

    @Test
    void resumesPruningWhenWindowExpires() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);

        assertTrue(limiter.allow("old-source", 0L));

        for (int i = 1; i < WebhookRateLimiter.MAX_TRACKED_KEYS; i++) {
            assertTrue(limiter.allow("source-" + i, 500L));
        }

        assertFalse(limiter.allow("old-source", 600L));
        assertTrue(limiter.allow("new-source-1", 700L));
        assertTrue(limiter.allow("new-source-2", 800L));

        assertTrue(limiter.allow("new-source-3", 1_000L));

        assertFalse(limiter.allow("source-3", 1_001L));
        assertFalse(limiter.allow("new-source-1", 1_001L));
    }

    @Test
    void prunesFutureWindowsAfterClockRollback() {
        WebhookRateLimiter limiter = new WebhookRateLimiter(1, 1_000L);

        for (int i = 0; i < WebhookRateLimiter.MAX_TRACKED_KEYS; i++) {
            assertTrue(limiter.allow("source-" + i, 500L));
        }

        assertTrue(limiter.allow("new-source-1", 600L));
        assertTrue(limiter.allow("new-source-2", 100L));

        assertTrue(limiter.allow("source-2", 500L));
        assertFalse(limiter.allow("new-source-2", 500L));
    }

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
