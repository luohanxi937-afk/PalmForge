package app.pforge.app.codex.protocol;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keeps pending input attached to the task selection that created it. */
public final class ThreadBoundPromptQueue<T> {
    public static final class Entry<T> {
        private String threadId;
        private final long selectionEpoch;
        private final T payload;

        private Entry(String threadId, long selectionEpoch, T payload) {
            this.threadId = normalizeThreadId(threadId);
            this.selectionEpoch = selectionEpoch;
            this.payload = payload;
        }

        public String getThreadId() {
            return threadId;
        }

        public long getSelectionEpoch() {
            return selectionEpoch;
        }

        public T getPayload() {
            return payload;
        }
    }

    private final Map<String, Deque<Entry<T>>> entries = new LinkedHashMap<>();

    public synchronized void enqueue(String threadId, long selectionEpoch, T payload) {
        Entry<T> entry = new Entry<>(threadId, selectionEpoch, payload);
        entries.computeIfAbsent(key(entry.threadId, selectionEpoch), ignored -> new ArrayDeque<>())
            .addLast(entry);
    }

    public synchronized Entry<T> peek(String threadId, long selectionEpoch) {
        Deque<Entry<T>> queue = entries.get(key(threadId, selectionEpoch));
        return queue == null ? null : queue.peekFirst();
    }

    public synchronized List<Entry<T>> snapshot(String threadId, long selectionEpoch) {
        Deque<Entry<T>> queue = entries.get(key(threadId, selectionEpoch));
        return queue == null ? new ArrayList<>() : new ArrayList<>(queue);
    }

    public synchronized Entry<T> poll(String threadId, long selectionEpoch) {
        String key = key(threadId, selectionEpoch);
        Deque<Entry<T>> queue = entries.get(key);
        if (queue == null) return null;
        Entry<T> entry = queue.pollFirst();
        if (queue.isEmpty()) entries.remove(key);
        return entry;
    }

    public synchronized void requeueFirst(Entry<T> entry) {
        if (entry == null) return;
        entries.computeIfAbsent(key(entry.threadId, entry.selectionEpoch), ignored -> new ArrayDeque<>())
            .addFirst(entry);
    }

    public synchronized void bindSelection(long selectionEpoch, String threadId) {
        String normalizedThreadId = normalizeThreadId(threadId);
        if (normalizedThreadId == null) return;
        Deque<Entry<T>> unbound = entries.remove(key(null, selectionEpoch));
        if (unbound == null || unbound.isEmpty()) return;
        for (Entry<T> entry : unbound) entry.threadId = normalizedThreadId;
        Deque<Entry<T>> target = entries.computeIfAbsent(
            key(normalizedThreadId, selectionEpoch), ignored -> new ArrayDeque<>());
        target.addAll(unbound);
    }

    public synchronized void discardSelection(long selectionEpoch) {
        entries.remove(key(null, selectionEpoch));
    }

    public synchronized int size(String threadId, long selectionEpoch) {
        Deque<Entry<T>> queue = entries.get(key(threadId, selectionEpoch));
        return queue == null ? 0 : queue.size();
    }

    public synchronized void clear() {
        entries.clear();
    }

    private static String key(String threadId, long selectionEpoch) {
        String normalizedThreadId = normalizeThreadId(threadId);
        return normalizedThreadId == null ? "selection:" + selectionEpoch : "thread:" + normalizedThreadId;
    }

    private static String normalizeThreadId(String threadId) {
        return threadId == null || threadId.isEmpty() ? null : threadId;
    }
}
