package app.pforge.app.codex.protocol;

import java.util.Objects;

public final class SyncIntentQueue {

    public enum Intent {
        STATUS(0),
        STEER(1),
        INTERRUPT(2);

        private final int priority;

        Intent(int priority) {
            this.priority = priority;
        }
    }

    private Intent activeIntent;
    private Intent pendingIntent;

    public synchronized Intent enqueue(Intent intent) {
        Objects.requireNonNull(intent, "intent");

        if (activeIntent == null) {
            activeIntent = intent;
            return intent;
        }

        pendingIntent = higherPriority(pendingIntent, intent);
        return null;
    }

    public synchronized Intent complete() {
        return advance();
    }

    public synchronized Intent fail() {
        return advance();
    }

    public synchronized boolean isInFlight() {
        return activeIntent != null;
    }

    public synchronized Intent getActiveIntent() {
        return activeIntent;
    }

    public synchronized Intent getPendingIntent() {
        return pendingIntent;
    }

    public synchronized void clear() {
        activeIntent = null;
        pendingIntent = null;
    }

    private Intent advance() {
        if (activeIntent == null) return null;

        activeIntent = pendingIntent;
        pendingIntent = null;
        return activeIntent;
    }

    private static Intent higherPriority(Intent current, Intent incoming) {
        if (current == null || incoming.priority > current.priority) return incoming;
        return current;
    }
}
