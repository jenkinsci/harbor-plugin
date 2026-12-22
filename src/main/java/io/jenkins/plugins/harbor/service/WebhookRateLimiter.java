package io.jenkins.plugins.harbor.service;

import java.util.HashMap;
import java.util.Map;

/**
 * Small fixed-window per-source rate limiter for the unauthenticated Harbor webhook endpoint.
 * Tracks a bounded number of source keys so a flood of spoofed/random addresses cannot grow memory
 * without bound.
 */
public class WebhookRateLimiter {
    static final int MAX_TRACKED_KEYS = 4096;

    private final int maxRequests;
    private final long windowMillis;
    private final Map<String, Window> windows = new HashMap<>();

    public WebhookRateLimiter(int maxRequests, long windowMillis) {
        this.maxRequests = maxRequests;
        this.windowMillis = Math.max(1L, windowMillis);
    }

    public synchronized boolean allow(String sourceKey, long nowMillis) {
        if (maxRequests <= 0) {
            return true;
        }
        String key = sourceKey == null || sourceKey.trim().isEmpty() ? "<unknown>" : sourceKey;
        if (windows.size() >= MAX_TRACKED_KEYS) {
            pruneExpired(nowMillis);
            if (windows.size() >= MAX_TRACKED_KEYS) {
                windows.clear();
            }
        }
        Window window = windows.get(key);
        if (window == null || nowMillis < window.startMillis || nowMillis - window.startMillis >= windowMillis) {
            windows.put(key, new Window(nowMillis, 1));
            return true;
        }
        if (window.count >= maxRequests) {
            return false;
        }
        window.count++;
        return true;
    }

    private void pruneExpired(long nowMillis) {
        windows.entrySet()
                .removeIf(entry -> nowMillis < entry.getValue().startMillis
                        || nowMillis - entry.getValue().startMillis >= windowMillis);
    }

    private static final class Window {
        private final long startMillis;
        private int count;

        private Window(long startMillis, int count) {
            this.startMillis = startMillis;
            this.count = count;
        }
    }
}
