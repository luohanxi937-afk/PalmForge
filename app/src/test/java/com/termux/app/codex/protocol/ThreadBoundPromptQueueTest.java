package app.pforge.app.codex.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;

import org.junit.Test;

public class ThreadBoundPromptQueueTest {
    @Test
    public void switchingTasksCannotConsumeAnotherTasksPrompt() {
        ThreadBoundPromptQueue<String> queue = new ThreadBoundPromptQueue<>();
        queue.enqueue("thread-a", 1L, "prompt-a");

        assertNull(queue.poll("thread-b", 2L));
        assertEquals("prompt-a", queue.poll("thread-a", 3L).getPayload());
    }

    @Test
    public void bindsPromptQueuedBeforeThreadCreation() {
        ThreadBoundPromptQueue<String> queue = new ThreadBoundPromptQueue<>();
        queue.enqueue(null, 5L, "new-thread-prompt");

        queue.bindSelection(5L, "thread-new");

        assertNull(queue.peek(null, 5L));
        ThreadBoundPromptQueue.Entry<String> entry = queue.poll("thread-new", 5L);
        assertEquals("thread-new", entry.getThreadId());
        assertEquals(5L, entry.getSelectionEpoch());
        assertEquals("new-thread-prompt", entry.getPayload());
    }

    @Test
    public void preservesOrderForMultiplePromptsInOneTask() {
        ThreadBoundPromptQueue<String> queue = new ThreadBoundPromptQueue<>();
        queue.enqueue("thread-a", 1L, "first");
        queue.enqueue("thread-a", 1L, "second");

        List<ThreadBoundPromptQueue.Entry<String>> snapshot = queue.snapshot("thread-a", 9L);

        assertEquals(2, snapshot.size());
        assertEquals("first", snapshot.get(0).getPayload());
        assertEquals("second", snapshot.get(1).getPayload());
    }

    @Test
    public void failedPromptReturnsToFrontOfItsOriginalTask() {
        ThreadBoundPromptQueue<String> queue = new ThreadBoundPromptQueue<>();
        queue.enqueue("thread-a", 1L, "first");
        queue.enqueue("thread-a", 1L, "second");
        ThreadBoundPromptQueue.Entry<String> first = queue.poll("thread-a", 1L);

        queue.requeueFirst(first);

        assertEquals("first", queue.poll("thread-a", 7L).getPayload());
        assertEquals("second", queue.poll("thread-a", 7L).getPayload());
    }

    @Test
    public void discardingUnboundSelectionDoesNotTouchOtherTasks() {
        ThreadBoundPromptQueue<String> queue = new ThreadBoundPromptQueue<>();
        queue.enqueue(null, 4L, "abandoned");
        queue.enqueue("thread-a", 4L, "retained");

        queue.discardSelection(4L);

        assertNull(queue.peek(null, 4L));
        assertEquals("retained", queue.peek("thread-a", 99L).getPayload());
    }
}
