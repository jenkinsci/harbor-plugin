package io.jenkins.plugins.harbor.service;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Shared daemon executor for processing Harbor webhook events off the Jetty HTTP thread that
 * delivers them. Blocking Harbor API calls and Pipeline completion therefore never hold the
 * webhook request thread or an execution monitor.
 *
 * <p>The worker pool and its queue are bounded. When the queue is full, new tasks are rejected
 * instead of accumulating in memory; the webhook event is already stored in the bounded event
 * cache, so the waiting step can still consume it on its next poll.
 */
public final class WebhookEventExecutor {
    static final int MAX_CONCURRENT_EVENTS = 8;
    static final int MAX_QUEUED_EVENTS = 256;
    private static final Logger LOGGER = Logger.getLogger(WebhookEventExecutor.class.getName());
    private static final WebhookEventExecutor INSTANCE =
            new WebhookEventExecutor(MAX_CONCURRENT_EVENTS, MAX_QUEUED_EVENTS, "harbor-plugin-webhook-event");

    private final ThreadPoolExecutor executor;

    private WebhookEventExecutor(int maxConcurrentEvents, int maxQueuedEvents, String threadNamePrefix) {
        if (maxConcurrentEvents <= 0) {
            throw new IllegalArgumentException("maxConcurrentEvents must be greater than zero");
        }
        if (maxQueuedEvents < 0) {
            throw new IllegalArgumentException("maxQueuedEvents must not be negative");
        }
        this.executor = new ThreadPoolExecutor(
                maxConcurrentEvents,
                maxConcurrentEvents,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(maxQueuedEvents),
                daemonThreadFactory(threadNamePrefix),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public static boolean execute(Runnable task) {
        return INSTANCE.submit(task);
    }

    boolean submit(Runnable task) {
        if (task == null) {
            return false;
        }
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            LOGGER.warning("Unable to dispatch Harbor webhook event handler: executor is saturated");
            return false;
        }
    }

    static WebhookEventExecutor createForTesting(int maxConcurrentEvents, int maxQueuedEvents) {
        return new WebhookEventExecutor(maxConcurrentEvents, maxQueuedEvents, "harbor-plugin-webhook-event-test");
    }

    int getQueueSize() {
        return executor.getQueue().size();
    }

    void shutdown() {
        executor.shutdownNow();
    }

    private static ThreadFactory daemonThreadFactory(String name) {
        AtomicInteger counter = new AtomicInteger();
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, name + "-" + counter.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        };
    }
}
