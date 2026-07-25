package app.pforge.app.codex.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PendingInteractionQueueTest {
    @Test
    public void dispatchesOnlyHeadAndAdvancesInOrder() {
        PendingInteractionQueue queue = new PendingInteractionQueue(3);

        assertEquals(PendingInteractionQueue.AddResult.HEAD, queue.add("one", "message-one", "thread-a"));
        assertEquals(PendingInteractionQueue.AddResult.QUEUED, queue.add("two", "message-two", "thread-b"));
        assertEquals("message-one", queue.firstMessage());

        PendingInteractionQueue.Removal removal = queue.remove("one");
        assertTrue(removal.wasHeadRemoved());
        assertEquals("message-two", removal.getNextMessage());
        assertFalse(removal.isEmpty());
    }

    @Test
    public void claimsEachResponseOnlyOnce() {
        PendingInteractionQueue queue = new PendingInteractionQueue(2);
        queue.add("request", "message", "thread");

        assertEquals("thread", queue.threadIdForKey("request"));
        assertTrue(queue.claim("request"));
        assertFalse(queue.claim("request"));
        queue.unclaim("request");
        assertTrue(queue.claim("request"));
        queue.remove("request");
        assertFalse(queue.claim("request"));
        assertNull(queue.threadIdForKey("request"));
    }

    @Test
    public void resolvingQueuedRequestDoesNotRedispatchHead() {
        PendingInteractionQueue queue = new PendingInteractionQueue(3);
        queue.add("one", "message-one", "thread-a");
        queue.add("two", "message-two", "thread-b");

        PendingInteractionQueue.Removal removal = queue.remove("two");
        assertFalse(removal.wasHeadRemoved());
        assertNull(removal.getNextMessage());
        assertEquals("message-one", queue.firstMessage());
    }

    @Test
    public void replaysHeadOnlyForItsOwningThread() {
        PendingInteractionQueue queue = new PendingInteractionQueue(3);
        queue.add("one", "message-one", "thread-a");
        queue.add("two", "message-two", "thread-b");

        assertNull(queue.firstMessageForThread("thread-b"));
        assertEquals("message-one", queue.firstMessageForThread("thread-a"));
    }

    @Test
    public void removingWaitingThreadAdvancesWhenItOwnedHead() {
        PendingInteractionQueue queue = new PendingInteractionQueue(4);
        queue.add("one", "message-one", "thread-a");
        queue.add("two", "message-two", "thread-a");
        queue.add("three", "message-three", "thread-b");

        PendingInteractionQueue.Removal removal = queue.removeThread("thread-a");
        assertEquals(2, removal.getRemovedKeys().size());
        assertTrue(removal.wasHeadRemoved());
        assertEquals("message-three", removal.getNextMessage());
        assertTrue(queue.waitingThreadIds().contains("thread-b"));
    }

    @Test
    public void rejectsDuplicatesAndOverflow() {
        PendingInteractionQueue queue = new PendingInteractionQueue(1);

        assertEquals(PendingInteractionQueue.AddResult.HEAD, queue.add("one", "message", "thread"));
        assertEquals(PendingInteractionQueue.AddResult.DUPLICATE, queue.add("one", "changed", "thread"));
        assertEquals(PendingInteractionQueue.AddResult.FULL, queue.add("two", "message-two", "thread"));
    }
}
