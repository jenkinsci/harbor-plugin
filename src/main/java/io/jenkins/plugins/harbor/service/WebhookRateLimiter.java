package io.jenkins.plugins.harbor.service;

import java.util.LinkedHashMap;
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
    // Conservative pruning deadline; evictions and window resets may
    // leave it earlier than necessary, but never later.
    private Long nextPruneMillis;
    private long lastSeenMillis = Long.MIN_VALUE;
    private final Map<String, Window> windows = new LinkedHashMap<>(16, 0.75f, true);

    public WebhookRateLimiter(int maxRequests, long windowMillis) {
        this.maxRequests = maxRequests;
        this.windowMillis = Math.max(1L, windowMillis);
    }

    public synchronized boolean allow(String sourceKey, long nowMillis) {
        if (maxRequests <= 0) {
            return true;
        }
        if (nowMillis < lastSeenMillis) {
            nextPruneMillis = null;
        }
        lastSeenMillis = nowMillis;

        String key = sourceKey == null || sourceKey.trim().isEmpty() ? "<unknown>" : sourceKey.trim();
        Window window = windows.get(key);

        if (window == null) {
            if (windows.size() >= MAX_TRACKED_KEYS) {
                if (nextPruneMillis == null || nowMillis >= nextPruneMillis) {
                    pruneExpired(nowMillis);
                }
                if (windows.size() >= MAX_TRACKED_KEYS) {
                    windows.remove(windows.keySet().iterator().next());
                }
            }

            windows.put(key, new Window(nowMillis, 1));
            return true;
        }

        if (nowMillis < window.startMillis || nowMillis - window.startMillis >= windowMillis) {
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
        long earliestExpiry = Long.MAX_VALUE;
        var iterator = windows.entrySet().iterator();

        while (iterator.hasNext()) {
            Window window = iterator.next().getValue();

            if (nowMillis < window.startMillis || nowMillis - window.startMillis >= windowMillis) {
                iterator.remove();
            } else {
                long expiry = window.startMillis > Long.MAX_VALUE - windowMillis
                        ? Long.MAX_VALUE
                        : window.startMillis + windowMillis;

                earliestExpiry = Math.min(earliestExpiry, expiry);
            }
        }

        long newWindowExpiry = nowMillis > Long.MAX_VALUE - windowMillis ? Long.MAX_VALUE : nowMillis + windowMillis;

        nextPruneMillis = Math.min(earliestExpiry, newWindowExpiry);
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
