package io.jenkins.plugins.harbor.service;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Shared daemon scheduler for Harbor scan polling. Kept separate from {@link TimeoutScheduler} so
 * blocking poll requests never delay timeout delivery. Returned futures are transient execution
 * state and are never serialized with Pipeline data.
 */
public final class PollScheduler {
    private static final ScheduledExecutorService EXECUTOR = Executors.newScheduledThreadPool(2, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "harbor-plugin-poll");
            thread.setDaemon(true);
            return thread;
        }
    });

    private PollScheduler() {}

    public static ScheduledFuture<?> schedule(Runnable task, long delayMillis) {
        return EXECUTOR.schedule(task, Math.max(0L, delayMillis), TimeUnit.MILLISECONDS);
    }
}
