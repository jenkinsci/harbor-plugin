package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.jenkins.plugins.harbor.client.HarborRequestException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;

class HarborApiRetryTest {

    @Test
    void retriesTransientErrorsOnly() {
        assertTrue(HarborApiRetry.isRetryable(new HarborRequestException(429, "too many requests")));
        assertTrue(HarborApiRetry.isRetryable(new HarborRequestException(500, "server error")));
        assertTrue(HarborApiRetry.isRetryable(new HarborRequestException(503, "unavailable")));
        assertTrue(HarborApiRetry.isRetryable(new SocketTimeoutException("timeout")));
        assertTrue(HarborApiRetry.isRetryable(new IOException("connection reset")));

        assertFalse(HarborApiRetry.isRetryable(new HarborRequestException(400, "bad request")));
        assertFalse(HarborApiRetry.isRetryable(new HarborRequestException(401, "unauthorized")));
        assertFalse(HarborApiRetry.isRetryable(new HarborRequestException(404, "not found")));
        assertFalse(HarborApiRetry.isRetryable(new JsonProcessingException("invalid json") {}));
        assertFalse(HarborApiRetry.isRetryable(new RuntimeException("unexpected")));
        assertFalse(HarborApiRetry.isRetryable(null));
    }

    @Test
    void backoffIsExponentialAndBounded() {
        assertEquals(0L, HarborApiRetry.delayMillis(0, 250L));
        assertEquals(250L, HarborApiRetry.delayMillis(1, 250L));
        assertEquals(500L, HarborApiRetry.delayMillis(2, 250L));
        assertEquals(2_000L, HarborApiRetry.delayMillis(4, 250L));
        assertEquals(HarborApiRetry.MAX_DELAY_MILLIS, HarborApiRetry.delayMillis(20, 250L));
    }
}
