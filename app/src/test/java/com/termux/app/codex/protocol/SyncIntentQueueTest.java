package app.pforge.app.codex.protocol;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class SyncIntentQueueTest {

    @Test
    public void firstIntentStartsImmediately() {
        SyncIntentQueue queue = new SyncIntentQueue();

        Assert.assertEquals(SyncIntentQueue.Intent.STATUS, queue.enqueue(SyncIntentQueue.Intent.STATUS));
        Assert.assertTrue(queue.isInFlight());
        Assert.assertEquals(SyncIntentQueue.Intent.STATUS, queue.getActiveIntent());
        Assert.assertNull(queue.getPendingIntent());
    }

    @Test
    public void laterIntentsWaitForActiveIntent() {
        SyncIntentQueue queue = new SyncIntentQueue();

        queue.enqueue(SyncIntentQueue.Intent.STATUS);

        Assert.assertNull(queue.enqueue(SyncIntentQueue.Intent.STEER));
        Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.getPendingIntent());
        Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.complete());
        Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.getActiveIntent());
        Assert.assertNull(queue.getPendingIntent());
    }

    @Test
    public void pendingIntentsCoalesceByPriority() {
        SyncIntentQueue queue = new SyncIntentQueue();

        queue.enqueue(SyncIntentQueue.Intent.STATUS);
        queue.enqueue(SyncIntentQueue.Intent.STEER);
        queue.enqueue(SyncIntentQueue.Intent.STATUS);
        queue.enqueue(SyncIntentQueue.Intent.INTERRUPT);
        queue.enqueue(SyncIntentQueue.Intent.STEER);

        Assert.assertEquals(SyncIntentQueue.Intent.INTERRUPT, queue.getPendingIntent());
        Assert.assertEquals(SyncIntentQueue.Intent.INTERRUPT, queue.complete());
    }

    @Test
    public void duplicateClicksCoalesceIntoOnePendingIntent() {
        SyncIntentQueue queue = new SyncIntentQueue();

        queue.enqueue(SyncIntentQueue.Intent.STATUS);
        queue.enqueue(SyncIntentQueue.Intent.STEER);
        queue.enqueue(SyncIntentQueue.Intent.STEER);
        queue.enqueue(SyncIntentQueue.Intent.STEER);

        Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.complete());
        Assert.assertNull(queue.complete());
        Assert.assertFalse(queue.isInFlight());
    }

    @Test
    public void completionClearsConsumedState() {
        SyncIntentQueue queue = new SyncIntentQueue();

        queue.enqueue(SyncIntentQueue.Intent.INTERRUPT);

        Assert.assertNull(queue.complete());
        Assert.assertFalse(queue.isInFlight());
        Assert.assertNull(queue.getActiveIntent());
        Assert.assertNull(queue.getPendingIntent());
        Assert.assertNull(queue.complete());
    }

    @Test
    public void clearDropsActiveAndPendingIntents() {
        SyncIntentQueue queue = new SyncIntentQueue();
        queue.enqueue(SyncIntentQueue.Intent.STATUS);
        queue.enqueue(SyncIntentQueue.Intent.INTERRUPT);

        queue.clear();

        Assert.assertFalse(queue.isInFlight());
        Assert.assertNull(queue.getActiveIntent());
        Assert.assertNull(queue.getPendingIntent());
    }

    @Test
    public void failureAdvancesOnceWithoutLeakingInterrupt() {
        SyncIntentQueue queue = new SyncIntentQueue();

        queue.enqueue(SyncIntentQueue.Intent.STATUS);
        queue.enqueue(SyncIntentQueue.Intent.INTERRUPT);

        Assert.assertEquals(SyncIntentQueue.Intent.INTERRUPT, queue.fail());
        Assert.assertNull(queue.fail());
        Assert.assertFalse(queue.isInFlight());
        Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.enqueue(SyncIntentQueue.Intent.STEER));
        Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.getActiveIntent());
    }

    @Test
    public void concurrentClicksCoalesceToInterrupt() throws Exception {
        SyncIntentQueue queue = new SyncIntentQueue();
        queue.enqueue(SyncIntentQueue.Intent.STATUS);

        int clickCount = 48;
        ExecutorService executor = Executors.newFixedThreadPool(clickCount);
        CountDownLatch ready = new CountDownLatch(clickCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SyncIntentQueue.Intent>> results = new ArrayList<>();

        try {
            for (int index = 0; index < clickCount; index++) {
                final SyncIntentQueue.Intent intent = SyncIntentQueue.Intent.values()[index % 3];
                results.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return queue.enqueue(intent);
                }));
            }

            Assert.assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            for (Future<SyncIntentQueue.Intent> result : results) {
                Assert.assertNull(result.get(5, TimeUnit.SECONDS));
            }

            Assert.assertEquals(SyncIntentQueue.Intent.INTERRUPT, queue.complete());
            Assert.assertNull(queue.complete());
            Assert.assertFalse(queue.isInFlight());
        } finally {
            start.countDown();
            executor.shutdownNow();
            Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void concurrentCompletionAndClickNeverLoseIntent() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            for (int iteration = 0; iteration < 100; iteration++) {
                SyncIntentQueue queue = new SyncIntentQueue();
                queue.enqueue(SyncIntentQueue.Intent.STATUS);
                CyclicBarrier start = new CyclicBarrier(3);

                Future<SyncIntentQueue.Intent> click = executor.submit(() -> {
                    start.await();
                    return queue.enqueue(SyncIntentQueue.Intent.STEER);
                });
                Future<SyncIntentQueue.Intent> completion = executor.submit(() -> {
                    start.await();
                    return queue.complete();
                });

                start.await(5, TimeUnit.SECONDS);
                SyncIntentQueue.Intent clickResult = click.get(5, TimeUnit.SECONDS);
                SyncIntentQueue.Intent completionResult = completion.get(5, TimeUnit.SECONDS);

                Assert.assertTrue(
                    (clickResult == SyncIntentQueue.Intent.STEER && completionResult == null)
                        || (clickResult == null && completionResult == SyncIntentQueue.Intent.STEER)
                );
                Assert.assertEquals(SyncIntentQueue.Intent.STEER, queue.getActiveIntent());
                Assert.assertNull(queue.getPendingIntent());
                Assert.assertNull(queue.complete());
            }
        } finally {
            executor.shutdownNow();
            Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test(expected = NullPointerException.class)
    public void nullIntentIsRejected() {
        new SyncIntentQueue().enqueue(null);
    }
}
