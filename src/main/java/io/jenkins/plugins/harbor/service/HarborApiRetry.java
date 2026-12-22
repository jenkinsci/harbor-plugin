package io.jenkins.plugins.harbor.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.jenkins.plugins.harbor.client.HarborRequestException;
import java.io.IOException;

/**
 * Retry classification and backoff for transient Harbor API failures. Client errors (4xx other
 * than 429) and malformed response payloads fail fast.
 */
public final class HarborApiRetry {
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    public static final long DEFAULT_BASE_DELAY_MILLIS = 250L;
    public static final long MAX_DELAY_MILLIS = 5_000L;

    private HarborApiRetry() {}

    public static boolean isRetryable(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        if (throwable instanceof HarborRequestException) {
            int code = ((HarborRequestException) throwable).getHttpCode();
            return code == 429 || (code >= 500 && code <= 599);
        }
        if (throwable instanceof JsonProcessingException) {
            return false;
        }
        return throwable instanceof IOException;
    }

    public static long delayMillis(int failedAttempt, long baseDelayMillis) {
        if (failedAttempt <= 0) {
            return 0L;
        }
        long base = Math.max(0L, baseDelayMillis);
        long shift = Math.min(failedAttempt - 1, 10);
        long delay = base << shift;
        return Math.min(delay, MAX_DELAY_MILLIS);
    }
}
