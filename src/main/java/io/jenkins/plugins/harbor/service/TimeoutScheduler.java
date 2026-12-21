package io.jenkins.plugins.harbor.service;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Shared daemon scheduler for scan wait timeouts. The returned futures are transient execution
 * state and are never stored in serialized Pipeline data.
 */
public final class TimeoutScheduler {
    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "harbor-plugin-timeout");
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private TimeoutScheduler() {}

    public static ScheduledFuture<?> schedule(Runnable task, long delayMillis) {
        return EXECUTOR.schedule(task, Math.max(0L, delayMillis), TimeUnit.MILLISECONDS);
    }
}
