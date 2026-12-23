package io.jenkins.plugins.harbor.service;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Shared scheduler for Harbor scan polling.
 *
 * <p>A lightweight single-thread timer wakes due polls and hands each one to a bounded worker pool;
 * the timer thread never performs blocking Harbor I/O. Each poll {@link Handle} has at most one
 * pending trigger, though triggers for different executions may wait in the timer's scheduled
 * queue.
 *
 * <p>The worker pool has a fixed maximum number of concurrent polls (8 by default) and no queue
 * ({@link SynchronousQueue}). When every worker is busy, the poll is rescheduled after a short
 * overload delay instead of piling up in a worker queue, and no poll is silently dropped. This
 * bounds worker-queue growth and lets polls make progress as soon as a worker becomes free. It does
 * not preempt an in-flight blocking Harbor request: when all workers are saturated, other polls
 * wait and are retried until capacity frees, so their delay is bounded by the in-flight request
 * duration (including the HTTP client timeouts).
 *
 * <p>Polling is kept separate from {@link TimeoutScheduler} so blocking poll requests never delay
 * timeout delivery. Returned {@link Handle}s are transient execution state and are never serialized
 * with Pipeline data.
 */
public final class PollScheduler {
    static final int DEFAULT_MAX_CONCURRENT_POLLS = 8;
    static final long DEFAULT_OVERLOAD_RETRY_MILLIS = 250L;

    private static final Logger LOGGER = Logger.getLogger(PollScheduler.class.getName());
    private static final PollScheduler INSTANCE =
            new PollScheduler(DEFAULT_MAX_CONCURRENT_POLLS, DEFAULT_OVERLOAD_RETRY_MILLIS, "harbor-plugin-poll");

    private final long overloadRetryMillis;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService workers;

    private PollScheduler(int maxConcurrentPolls, long overloadRetryMillis, String threadNamePrefix) {
        if (maxConcurrentPolls <= 0) {
            throw new IllegalArgumentException("maxConcurrentPolls must be greater than zero");
        }
        if (overloadRetryMillis < 0) {
            throw new IllegalArgumentException("overloadRetryMillis must not be negative");
        }
        this.overloadRetryMillis = overloadRetryMillis;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory(threadNamePrefix + "-scheduler", new AtomicInteger()));
        this.workers = new ThreadPoolExecutor(
                maxConcurrentPolls,
                maxConcurrentPolls,
                0L,
                TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(),
                daemonThreadFactory(threadNamePrefix + "-worker", new AtomicInteger()));
    }

    static PollScheduler createForTesting(int maxConcurrentPolls, long overloadRetryMillis) {
        return new PollScheduler(maxConcurrentPolls, overloadRetryMillis, "harbor-plugin-poll-test");
    }

    public static Handle schedule(Runnable task, long delayMillis) {
        return INSTANCE.scheduleTask(task, delayMillis);
    }

    Handle scheduleTask(Runnable task, long delayMillis) {
        Objects.requireNonNull(task, "task");
        Handle handle = new Handle(task);
        scheduleTick(handle, delayMillis);
        return handle;
    }

    private void scheduleTick(Handle handle, long delayMillis) {
        if (handle.isCancelled()) {
            return;
        }
        ScheduledFuture<?> future =
                scheduler.schedule(() -> dispatch(handle), Math.max(0L, delayMillis), TimeUnit.MILLISECONDS);
        handle.setScheduled(future);
    }

    private void dispatch(Handle handle) {
        if (handle.isCancelled()) {
            return;
        }
        try {
            workers.execute(() -> {
                if (!handle.isCancelled()) {
                    handle.run();
                }
            });
        } catch (RejectedExecutionException e) {
            // Every worker is busy (or the pool is shutting down). Retry the trigger shortly
            // rather than queueing an unbounded number of polls behind slow Harbor requests.
            if (handle.isCancelled() || workers.isShutdown()) {
                return;
            }
            try {
                scheduleTick(handle, overloadRetryMillis);
            } catch (RejectedExecutionException rejected) {
                LOGGER.log(
                        Level.WARNING,
                        "Unable to reschedule Harbor scan poll because the poll scheduler is shut down",
                        rejected);
            }
        }
    }

    void shutdown() {
        scheduler.shutdownNow();
        workers.shutdownNow();
    }

    private static ThreadFactory daemonThreadFactory(String name, AtomicInteger counter) {
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, name + "-" + counter.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        };
    }

    /**
     * Cancellation handle for one scheduled poll. Cancelling a handle only cancels pending timer
     * triggers; a poll already running on a worker observes the execution's own completion state
     * and becomes harmless.
     */
    public static final class Handle {
        private final Runnable task;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile ScheduledFuture<?> scheduled;

        private Handle(Runnable task) {
            this.task = task;
        }

        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                ScheduledFuture<?> future = scheduled;
                if (future != null) {
                    future.cancel(false);
                }
            }
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        void setScheduled(ScheduledFuture<?> future) {
            this.scheduled = future;
            if (cancelled.get()) {
                future.cancel(false);
            }
        }

        void run() {
            task.run();
        }
    }
}
