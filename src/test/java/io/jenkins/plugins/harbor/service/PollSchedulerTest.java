package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PollSchedulerTest {
    private PollScheduler scheduler;

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    @Test
    void runsScheduledTask() throws Exception {
        scheduler = PollScheduler.createForTesting(1, 20L);
        CountDownLatch ran = new CountDownLatch(1);
        scheduler.scheduleTask(ran::countDown, 10L);
        assertTrue(ran.await(5, TimeUnit.SECONDS));
    }

    @Test
    void overloadedPollIsRetriedInsteadOfQueuedOrDropped() throws Exception {
        scheduler = PollScheduler.createForTesting(1, 20L);
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        scheduler.scheduleTask(
                () -> {
                    workerStarted.countDown();
                    await(releaseWorker);
                },
                0L);
        assertTrue(workerStarted.await(5, TimeUnit.SECONDS));

        CountDownLatch ran = new CountDownLatch(1);
        scheduler.scheduleTask(ran::countDown, 0L);
        // While the only worker is busy, the overloaded poll waits for a retry rather than
        // blocking or being dropped.
        assertFalse(ran.await(100, TimeUnit.MILLISECONDS));
        releaseWorker.countDown();
        assertTrue(ran.await(5, TimeUnit.SECONDS));
    }

    @Test
    void saturatedPoolRetriesAllPendingPollsWithoutDroppingThem() throws Exception {
        scheduler = PollScheduler.createForTesting(2, 20L);
        CountDownLatch workersStarted = new CountDownLatch(2);
        CountDownLatch releaseWorkers = new CountDownLatch(1);
        for (int i = 0; i < 2; i++) {
            scheduler.scheduleTask(
                    () -> {
                        workersStarted.countDown();
                        await(releaseWorkers);
                    },
                    0L);
        }
        assertTrue(workersStarted.await(5, TimeUnit.SECONDS));

        int pending = 3;
        CountDownLatch allRan = new CountDownLatch(pending);
        for (int i = 0; i < pending; i++) {
            scheduler.scheduleTask(allRan::countDown, 0L);
        }
        assertFalse(allRan.await(100, TimeUnit.MILLISECONDS));
        releaseWorkers.countDown();
        assertTrue(allRan.await(5, TimeUnit.SECONDS), "all rescheduled polls should run once workers free");
    }

    @Test
    void cancellingAnOverloadedPollPreventsExecution() throws Exception {
        scheduler = PollScheduler.createForTesting(1, 20L);
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        scheduler.scheduleTask(
                () -> {
                    workerStarted.countDown();
                    await(releaseWorker);
                },
                0L);
        assertTrue(workerStarted.await(5, TimeUnit.SECONDS));

        AtomicBoolean ran = new AtomicBoolean();
        PollScheduler.Handle handle = scheduler.scheduleTask(() -> ran.set(true), 0L);
        Thread.sleep(60L);
        handle.cancel();
        releaseWorker.countDown();
        Thread.sleep(150L);
        assertFalse(ran.get());
    }

    @Test
    void schedulingAfterShutdownFailsExplicitly() {
        PollScheduler local = PollScheduler.createForTesting(1, 20L);
        local.shutdown();
        assertThrows(RejectedExecutionException.class, () -> local.scheduleTask(() -> {}, 0L));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
