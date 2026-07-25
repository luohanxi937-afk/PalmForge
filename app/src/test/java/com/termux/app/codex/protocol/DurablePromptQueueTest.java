package app.pforge.app.codex.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class DurablePromptQueueTest {
    @Test
    public void processRecreationReusesEnqueueTimeMessageId() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        DurablePromptQueue original = queue(storage, "android-fixed-id");
        original.enqueue(null, 7L, "inspect this", Collections.singletonList(
            new DurablePromptQueue.AttachmentMetadata("notes.txt", "7-notes.txt", false)));

        DurablePromptQueue.Entry firstAttempt = original.beginSubmission(null, 7L);
        assertNotNull(firstAttempt);
        assertNull(original.beginSubmission(null, 7L));

        DurablePromptQueue restored = queue(storage, "android-unused-id");
        DurablePromptQueue.Entry retry = restored.beginSubmission(null, 7L);

        assertNotNull(retry);
        assertEquals("android-fixed-id", retry.getClientUserMessageId());
        assertEquals("inspect this", retry.getPrompt());
        assertEquals("7-notes.txt", retry.getAttachments().get(0).getRelativePath());
    }

    @Test
    public void failureReleasesClaimWithoutChangingStableId() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        DurablePromptQueue queue = queue(storage, "android-retry-id");
        queue.enqueue("thread-a", 3L, "retry me", Collections.emptyList());

        DurablePromptQueue.Entry firstAttempt = queue.beginSubmission("thread-a", 9L);
        queue.submissionFailed(firstAttempt.getClientUserMessageId());
        DurablePromptQueue.Entry secondAttempt = queue.beginSubmission("thread-a", 10L);

        assertEquals(firstAttempt.getClientUserMessageId(), secondAttempt.getClientUserMessageId());
    }

    @Test
    public void acceptedResponseIsTheDurableRemovalPoint() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        SequenceIdGenerator ids = new SequenceIdGenerator("android-first-id", "android-second-id");
        DurablePromptQueue queue = new DurablePromptQueue(storage, ids);
        DurablePromptQueue.Entry first = queue.enqueue(
            "thread-a", 1L, "first", Collections.emptyList());
        queue.enqueue("thread-a", 1L, "second", Collections.emptyList());
        queue.beginSubmission("thread-a", 1L);

        assertEquals(2, new DurablePromptQueue(storage).snapshot("thread-a", 1L).size());

        assertTrue(queue.submissionAccepted(first.getClientUserMessageId()));
        DurablePromptQueue restored = new DurablePromptQueue(storage);

        assertEquals(1, restored.snapshot("thread-a", 20L).size());
        assertEquals("android-second-id",
            restored.beginSubmission("thread-a", 20L).getClientUserMessageId());
    }

    @Test
    public void failedAcknowledgementKeepsEntryAndClaim() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        DurablePromptQueue queue = queue(storage, "android-accepted-id");
        DurablePromptQueue.Entry entry = queue.enqueue(
            "thread-a", 1L, "accepted", Collections.emptyList());
        queue.beginSubmission("thread-a", 1L);
        storage.failWrites = true;

        assertThrows(DurablePromptQueue.PersistenceException.class,
            () -> queue.submissionAccepted(entry.getClientUserMessageId()));
        assertNull(queue.beginSubmission("thread-a", 1L));

        storage.failWrites = false;
        queue.resetInFlight();
        assertEquals(entry.getClientUserMessageId(),
            queue.beginSubmission("thread-a", 1L).getClientUserMessageId());
    }

    @Test
    public void selectionBindingSurvivesRecreationWithoutCrossingEpochs() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        SequenceIdGenerator ids = new SequenceIdGenerator("android-epoch-four", "android-epoch-five");
        DurablePromptQueue queue = new DurablePromptQueue(storage, ids);
        queue.enqueue(null, 4L, "four", Collections.emptyList());
        queue.enqueue(null, 5L, "five", Collections.emptyList());

        queue.bindSelection(4L, "thread-four");
        DurablePromptQueue restored = new DurablePromptQueue(storage);

        assertEquals("four", restored.snapshot("thread-four", 99L).get(0).getPrompt());
        assertEquals("five", restored.snapshot(null, 5L).get(0).getPrompt());
        assertNull(restored.beginSubmission("thread-five", 5L));
    }

    @Test
    public void unsafePersistedAttachmentPathsAreIgnored() {
        MemoryStorage storage = new MemoryStorage();
        storage.encoded = "{\"version\":1,\"entries\":[{"
            + "\"clientUserMessageId\":\"android-safe-id\","
            + "\"threadId\":\"thread-a\",\"selectionEpoch\":1,\"prompt\":\"safe\","
            + "\"attachments\":["
            + "{\"displayName\":\"outside\",\"relativePath\":\"../../outside\",\"image\":false},"
            + "{\"displayName\":\"inside\",\"relativePath\":\"folder/inside.txt\",\"image\":false}"
            + "]}]}";

        DurablePromptQueue queue = new DurablePromptQueue(storage);
        DurablePromptQueue.Entry entry = queue.snapshot("thread-a", 1L).get(0);

        assertEquals(1, entry.getAttachments().size());
        assertEquals("folder/inside.txt", entry.getAttachments().get(0).getRelativePath());
        assertThrows(IllegalArgumentException.class,
            () -> new DurablePromptQueue.AttachmentMetadata("bad", "/absolute/path", false));
    }

    @Test
    public void failedEnqueueWriteDoesNotEnterMemoryOrStorage() {
        MemoryStorage storage = new MemoryStorage();
        storage.failWrites = true;
        DurablePromptQueue queue = queue(storage, "android-never-stored");

        assertThrows(DurablePromptQueue.PersistenceException.class,
            () -> queue.enqueue("thread-a", 1L, "prompt", Collections.emptyList()));

        assertTrue(queue.snapshotAll().isEmpty());
        assertTrue(new DurablePromptQueue(storage).snapshotAll().isEmpty());
    }

    private static DurablePromptQueue queue(MemoryStorage storage, String id) {
        return new DurablePromptQueue(storage, () -> id);
    }

    private static final class MemoryStorage implements DurablePromptQueue.Storage {
        String encoded = "";
        boolean failWrites;

        @Override
        public String read() {
            return encoded;
        }

        @Override
        public boolean write(String value) {
            if (failWrites) return false;
            encoded = value;
            return true;
        }
    }

    private static final class SequenceIdGenerator
        implements DurablePromptQueue.ClientMessageIdGenerator {
        private final java.util.Iterator<String> ids;

        SequenceIdGenerator(String... ids) {
            this.ids = Arrays.asList(ids).iterator();
        }

        @Override
        public String create() {
            return ids.next();
        }
    }
}
