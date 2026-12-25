package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WebhookEventExecutorTest {
    private WebhookEventExecutor executor;

    @AfterEach
    void tearDown() {
        if (executor != null) {
            executor.shutdown();
        }
    }

    @Test
    void rejectsTasksWhenWorkerAndQueueAreSaturated() throws Exception {
        executor = WebhookEventExecutor.createForTesting(1, 1);
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch queuedRan = new CountDownLatch(1);

        assertTrue(executor.submit(() -> {
            workerStarted.countDown();
            await(releaseWorker);
        }));
        assertTrue(workerStarted.await(5, TimeUnit.SECONDS));

        assertTrue(executor.submit(queuedRan::countDown));
        assertEquals(1, executor.getQueueSize());

        assertFalse(executor.submit(() -> {}), "saturated executor should reject instead of queueing unboundedly");
        assertEquals(1, executor.getQueueSize());

        releaseWorker.countDown();
        assertTrue(queuedRan.await(5, TimeUnit.SECONDS));
    }

    @Test
    void nullTaskIsIgnored() {
        executor = WebhookEventExecutor.createForTesting(1, 1);
        assertFalse(executor.submit(null));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
