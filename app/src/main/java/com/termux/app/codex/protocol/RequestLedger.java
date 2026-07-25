package app.pforge.app.codex.protocol;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Tracks request context so stale app-server responses cannot mutate current state. */
public final class RequestLedger {
    public enum Status {
        ACCEPTED,
        UNKNOWN,
        STALE_GENERATION,
        STALE_SELECTION
    }

    public static final class Request {
        private final int id;
        private final String action;
        private final int serverGeneration;
        private final long selectionEpoch;
        private final boolean selectionScoped;

        private Request(int id, String action, int serverGeneration, long selectionEpoch, boolean selectionScoped) {
            this.id = id;
            this.action = action;
            this.serverGeneration = serverGeneration;
            this.selectionEpoch = selectionEpoch;
            this.selectionScoped = selectionScoped;
        }

        public int getId() {
            return id;
        }

        public String getAction() {
            return action;
        }

        public int getServerGeneration() {
            return serverGeneration;
        }

        public long getSelectionEpoch() {
            return selectionEpoch;
        }

        public boolean isSelectionScoped() {
            return selectionScoped;
        }
    }

    public static final class TakeResult {
        private final Status status;
        private final Request request;

        private TakeResult(Status status, Request request) {
            this.status = status;
            this.request = request;
        }

        public Status getStatus() {
            return status;
        }

        public Request getRequest() {
            return request;
        }

        public boolean isAccepted() {
            return status == Status.ACCEPTED;
        }
    }

    private final Map<Integer, Request> requests = new LinkedHashMap<>();

    public synchronized void register(int id, String action, int serverGeneration, long selectionEpoch) {
        register(id, action, serverGeneration, selectionEpoch, false);
    }

    public synchronized void register(
        int id,
        String action,
        int serverGeneration,
        long selectionEpoch,
        boolean selectionScoped
    ) {
        Objects.requireNonNull(action, "action");
        if (requests.containsKey(id)) {
            throw new IllegalStateException("Request id is already registered: " + id);
        }
        requests.put(id, new Request(id, action, serverGeneration, selectionEpoch, selectionScoped));
    }

    public synchronized TakeResult take(int id, int currentGeneration, long currentSelectionEpoch) {
        Request request = requests.remove(id);
        if (request == null) return new TakeResult(Status.UNKNOWN, null);
        if (request.serverGeneration != currentGeneration) {
            return new TakeResult(Status.STALE_GENERATION, request);
        }
        if (request.selectionScoped && request.selectionEpoch != currentSelectionEpoch) {
            return new TakeResult(Status.STALE_SELECTION, request);
        }
        return new TakeResult(Status.ACCEPTED, request);
    }

    public synchronized TakeResult take(
        int id,
        int currentGeneration,
        long currentSelectionEpoch,
        boolean selectionScoped
    ) {
        Request request = requests.remove(id);
        if (request == null) {
            return new TakeResult(Status.UNKNOWN, null);
        }
        if (request.serverGeneration != currentGeneration) {
            return new TakeResult(Status.STALE_GENERATION, request);
        }
        if (selectionScoped && request.selectionEpoch != currentSelectionEpoch) {
            return new TakeResult(Status.STALE_SELECTION, request);
        }
        return new TakeResult(Status.ACCEPTED, request);
    }

    public synchronized boolean cancel(int id) {
        return requests.remove(id) != null;
    }

    public synchronized boolean hasAction(String action, int serverGeneration) {
        for (Request request : requests.values()) {
            if (request.serverGeneration == serverGeneration && request.action.equals(action)) return true;
        }
        return false;
    }

    public synchronized boolean hasAction(String action, int serverGeneration, long selectionEpoch) {
        for (Request request : requests.values()) {
            if (request.serverGeneration == serverGeneration
                && request.selectionEpoch == selectionEpoch
                && request.action.equals(action)) return true;
        }
        return false;
    }

    public synchronized boolean hasActionPrefix(String prefix, int serverGeneration, long selectionEpoch) {
        for (Request request : requests.values()) {
            if (request.serverGeneration == serverGeneration
                && request.selectionEpoch == selectionEpoch
                && request.action.startsWith(prefix)) return true;
        }
        return false;
    }

    public synchronized int invalidateGeneration(int serverGeneration) {
        int invalidated = 0;
        Iterator<Request> iterator = requests.values().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().serverGeneration == serverGeneration) {
                iterator.remove();
                invalidated++;
            }
        }
        return invalidated;
    }

    public synchronized int invalidateGeneration() {
        int invalidated = requests.size();
        requests.clear();
        return invalidated;
    }
}
