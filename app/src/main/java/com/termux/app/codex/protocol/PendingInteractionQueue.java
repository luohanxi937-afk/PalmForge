package app.pforge.app.codex.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keeps app-server interactions ordered and guarantees each response is claimed once. */
public final class PendingInteractionQueue {
    public enum AddResult {
        HEAD,
        QUEUED,
        DUPLICATE,
        FULL
    }

    public static final class Removal {
        private final List<String> removedKeys;
        private final boolean headRemoved;
        private final String nextMessage;
        private final boolean empty;

        private Removal(List<String> removedKeys, boolean headRemoved, String nextMessage, boolean empty) {
            this.removedKeys = removedKeys;
            this.headRemoved = headRemoved;
            this.nextMessage = nextMessage;
            this.empty = empty;
        }

        public List<String> getRemovedKeys() {
            return removedKeys;
        }

        public boolean wasHeadRemoved() {
            return headRemoved;
        }

        public String getNextMessage() {
            return nextMessage;
        }

        public boolean isEmpty() {
            return empty;
        }
    }

    private static final class Entry {
        final String message;
        final String threadId;

        Entry(String message, String threadId) {
            this.message = message;
            this.threadId = threadId;
        }
    }

    private final int maxSize;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final Set<String> claimed = new HashSet<>();

    public PendingInteractionQueue(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize must be positive");
        this.maxSize = maxSize;
    }

    public synchronized AddResult add(String key, String message, String threadId) {
        if (entries.containsKey(key)) return AddResult.DUPLICATE;
        if (entries.size() >= maxSize) return AddResult.FULL;
        boolean first = entries.isEmpty();
        entries.put(key, new Entry(message, threadId));
        return first ? AddResult.HEAD : AddResult.QUEUED;
    }

    public synchronized boolean contains(String key) {
        return entries.containsKey(key);
    }

    public synchronized boolean claim(String key) {
        return entries.containsKey(key) && claimed.add(key);
    }

    public synchronized boolean isClaimed(String key) {
        return claimed.contains(key);
    }

    public synchronized String threadIdForKey(String key) {
        Entry entry = entries.get(key);
        return entry == null ? null : entry.threadId;
    }

    public synchronized void unclaim(String key) {
        claimed.remove(key);
    }

    public synchronized String firstMessage() {
        return entries.isEmpty() ? null : entries.values().iterator().next().message;
    }

    public synchronized String firstMessageForThread(String threadId) {
        if (entries.isEmpty() || threadId == null || threadId.isEmpty()) return null;
        Entry first = entries.values().iterator().next();
        return threadId.equals(first.threadId) ? first.message : null;
    }

    public synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    public synchronized Set<String> waitingThreadIds() {
        Set<String> threadIds = new HashSet<>();
        for (Entry entry : entries.values()) threadIds.add(entry.threadId);
        return threadIds;
    }

    public synchronized Removal remove(String key) {
        String firstKey = firstKey();
        Entry removed = entries.remove(key);
        claimed.remove(key);
        if (removed == null) return new Removal(Collections.emptyList(), false, null, entries.isEmpty());
        boolean headRemoved = key.equals(firstKey);
        return new Removal(
            Collections.singletonList(key),
            headRemoved,
            headRemoved ? firstMessage() : null,
            entries.isEmpty());
    }

    public synchronized Removal removeThread(String threadId) {
        String firstKey = firstKey();
        List<String> removedKeys = new ArrayList<>();
        for (Map.Entry<String, Entry> entry : new ArrayList<>(entries.entrySet())) {
            if (threadId.equals(entry.getValue().threadId)) {
                removedKeys.add(entry.getKey());
                entries.remove(entry.getKey());
                claimed.remove(entry.getKey());
            }
        }
        boolean headRemoved = firstKey != null && removedKeys.contains(firstKey);
        return new Removal(
            Collections.unmodifiableList(removedKeys),
            headRemoved,
            headRemoved ? firstMessage() : null,
            entries.isEmpty());
    }

    public synchronized void clear() {
        entries.clear();
        claimed.clear();
    }

    private String firstKey() {
        return entries.isEmpty() ? null : entries.keySet().iterator().next();
    }
}
