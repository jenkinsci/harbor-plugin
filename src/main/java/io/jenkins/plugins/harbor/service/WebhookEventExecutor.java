package io.jenkins.plugins.harbor.service;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Shared daemon executor for processing Harbor webhook events off the Jetty HTTP thread that
 * delivers them. Blocking Harbor API calls and Pipeline completion therefore never hold the
 * webhook request thread or an execution monitor.
 */
public final class WebhookEventExecutor {
    static final int MAX_CONCURRENT_EVENTS = 8;
    private static final Logger LOGGER = Logger.getLogger(WebhookEventExecutor.class.getName());
    private static final ExecutorService EXECUTOR =
            Executors.newFixedThreadPool(MAX_CONCURRENT_EVENTS, daemonThreadFactory("harbor-plugin-webhook-event"));

    private WebhookEventExecutor() {}

    public static void execute(Runnable task) {
        if (task == null) {
            return;
        }
        try {
            EXECUTOR.execute(task);
        } catch (RejectedExecutionException e) {
            LOGGER.log(Level.WARNING, "Unable to dispatch Harbor webhook event handler", e);
        }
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
