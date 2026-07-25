package app.pforge.app.codex.protocol;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Persists pending user prompts while preserving thread-selection queue semantics. */
public final class DurablePromptQueue {
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_ENTRIES = 128;
    private static final int MAX_ATTACHMENTS = 20;
    private static final int MAX_PROMPT_CHARS = 512 * 1024;
    private static final int MAX_DISPLAY_NAME_CHARS = 512;
    private static final int MAX_RELATIVE_PATH_CHARS = 1024;
    private static final int MAX_THREAD_ID_CHARS = 1024;
    private static final int MAX_CLIENT_MESSAGE_ID_CHARS = 128;
    private static final int MAX_ENCODED_CHARS = 4 * 1024 * 1024;
    private static final Object STORAGE_LOCK = new Object();

    public interface Storage {
        String read();

        boolean write(String encoded);
    }

    public interface ClientMessageIdGenerator {
        String create();
    }

    public static final class PersistenceException extends Exception {
        public PersistenceException(String message) {
            super(message);
        }

        public PersistenceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class AttachmentMetadata {
        private final String displayName;
        private final String relativePath;
        private final boolean image;

        public AttachmentMetadata(String displayName, String relativePath, boolean image) {
            this.relativePath = requireSafeRelativePath(relativePath);
            this.displayName = normalizeDisplayName(displayName, this.relativePath);
            this.image = image;
        }

        public String getDisplayName() {
            return displayName;
        }

        public String getRelativePath() {
            return relativePath;
        }

        public boolean isImage() {
            return image;
        }
    }

    public static final class Entry {
        private final String clientUserMessageId;
        private final String threadId;
        private final long selectionEpoch;
        private final String prompt;
        private final List<AttachmentMetadata> attachments;

        private Entry(
            String clientUserMessageId,
            String threadId,
            long selectionEpoch,
            String prompt,
            List<AttachmentMetadata> attachments
        ) {
            this.clientUserMessageId = requireClientMessageId(clientUserMessageId);
            this.threadId = normalizeThreadId(threadId);
            if (selectionEpoch < 0L) throw new IllegalArgumentException("selectionEpoch must be non-negative");
            this.selectionEpoch = selectionEpoch;
            this.prompt = requirePrompt(prompt);
            this.attachments = immutableAttachments(attachments);
        }

        public String getClientUserMessageId() {
            return clientUserMessageId;
        }

        public String getThreadId() {
            return threadId;
        }

        public long getSelectionEpoch() {
            return selectionEpoch;
        }

        public String getPrompt() {
            return prompt;
        }

        public List<AttachmentMetadata> getAttachments() {
            return attachments;
        }

        private Entry bindToThread(String targetThreadId) {
            return new Entry(clientUserMessageId, targetThreadId, selectionEpoch, prompt, attachments);
        }
    }

    private final Storage storage;
    private final ClientMessageIdGenerator idGenerator;
    private final ThreadBoundPromptQueue<Entry> queue = new ThreadBoundPromptQueue<>();
    private final Set<String> inFlightClientMessageIds = new HashSet<>();
    private List<Entry> entries = new ArrayList<>();

    public DurablePromptQueue(Storage storage) {
        this(storage, () -> "android-" + UUID.randomUUID());
    }

    public DurablePromptQueue(Storage storage, ClientMessageIdGenerator idGenerator) {
        if (storage == null) throw new NullPointerException("storage");
        if (idGenerator == null) throw new NullPointerException("idGenerator");
        this.storage = storage;
        this.idGenerator = idGenerator;
        synchronized (STORAGE_LOCK) {
            replaceEntries(decode(storage.read()));
        }
    }

    public synchronized Entry enqueue(
        String threadId,
        long selectionEpoch,
        String prompt,
        List<AttachmentMetadata> attachments
    ) throws PersistenceException {
        synchronized (STORAGE_LOCK) {
            refreshFromStorage();
            if (entries.size() >= MAX_ENTRIES) {
                throw new PersistenceException("Too many pending prompts");
            }
            String clientMessageId = createUniqueClientMessageId();
            Entry entry;
            try {
                entry = new Entry(clientMessageId, threadId, selectionEpoch, prompt, attachments);
            } catch (IllegalArgumentException error) {
                throw new PersistenceException("Invalid pending prompt", error);
            }
            List<Entry> updated = new ArrayList<>(entries);
            updated.add(entry);
            persistAndReplace(updated);
            return entry;
        }
    }

    public synchronized void bindSelection(long selectionEpoch, String threadId)
        throws PersistenceException {
        String normalizedThreadId;
        try {
            normalizedThreadId = normalizeThreadId(threadId);
        } catch (IllegalArgumentException error) {
            throw new PersistenceException("Invalid thread id", error);
        }
        if (normalizedThreadId == null) return;
        synchronized (STORAGE_LOCK) {
            refreshFromStorage();
            boolean changed = false;
            List<Entry> updated = new ArrayList<>(entries.size());
            for (Entry entry : entries) {
                if (entry.threadId == null && entry.selectionEpoch == selectionEpoch) {
                    updated.add(entry.bindToThread(normalizedThreadId));
                    changed = true;
                } else {
                    updated.add(entry);
                }
            }
            if (changed) persistAndReplace(updated);
        }
    }

    public synchronized void discardSelection(long selectionEpoch) throws PersistenceException {
        synchronized (STORAGE_LOCK) {
            refreshFromStorage();
            List<Entry> updated = new ArrayList<>(entries.size());
            for (Entry entry : entries) {
                if (entry.threadId != null || entry.selectionEpoch != selectionEpoch) updated.add(entry);
            }
            if (updated.size() != entries.size()) persistAndReplace(updated);
        }
    }

    public synchronized Entry beginSubmission(String threadId, long selectionEpoch) {
        ThreadBoundPromptQueue.Entry<Entry> queued = queue.peek(threadId, selectionEpoch);
        if (queued == null) return null;
        Entry entry = queued.getPayload();
        return inFlightClientMessageIds.add(entry.clientUserMessageId) ? entry : null;
    }

    public synchronized void submissionFailed(String clientUserMessageId) {
        if (clientUserMessageId != null) inFlightClientMessageIds.remove(clientUserMessageId);
    }

    public synchronized boolean submissionAccepted(String clientUserMessageId)
        throws PersistenceException {
        if (clientUserMessageId == null || clientUserMessageId.isEmpty()) return false;
        synchronized (STORAGE_LOCK) {
            refreshFromStorage();
            List<Entry> updated = new ArrayList<>(entries.size());
            boolean found = false;
            for (Entry entry : entries) {
                if (clientUserMessageId.equals(entry.clientUserMessageId)) {
                    found = true;
                } else {
                    updated.add(entry);
                }
            }
            if (found) persistAndReplace(updated);
            inFlightClientMessageIds.remove(clientUserMessageId);
            return true;
        }
    }

    public synchronized List<Entry> snapshot(String threadId, long selectionEpoch) {
        List<ThreadBoundPromptQueue.Entry<Entry>> queued = queue.snapshot(threadId, selectionEpoch);
        List<Entry> snapshot = new ArrayList<>(queued.size());
        for (ThreadBoundPromptQueue.Entry<Entry> entry : queued) snapshot.add(entry.getPayload());
        return snapshot;
    }

    public synchronized List<Entry> snapshotAll() {
        return new ArrayList<>(entries);
    }

    public synchronized long highestSelectionEpoch() {
        long highest = 0L;
        for (Entry entry : entries) highest = Math.max(highest, entry.selectionEpoch);
        return highest;
    }

    public synchronized Long latestUnboundSelectionEpoch() {
        Long latest = null;
        for (Entry entry : entries) {
            if (entry.threadId == null && (latest == null || entry.selectionEpoch > latest)) {
                latest = entry.selectionEpoch;
            }
        }
        return latest;
    }

    public synchronized void resetInFlight() {
        inFlightClientMessageIds.clear();
    }

    private void refreshFromStorage() {
        replaceEntries(decode(storage.read()));
    }

    private void persistAndReplace(List<Entry> updated) throws PersistenceException {
        String encoded = encode(updated);
        if (!storage.write(encoded)) throw new PersistenceException("Failed to persist pending prompts");
        replaceEntries(updated);
    }

    private void replaceEntries(List<Entry> replacement) {
        entries = new ArrayList<>(replacement);
        queue.clear();
        for (Entry entry : entries) {
            queue.enqueue(entry.threadId, entry.selectionEpoch, entry);
        }
    }

    private String createUniqueClientMessageId() throws PersistenceException {
        for (int attempt = 0; attempt < 8; attempt++) {
            String candidate;
            try {
                candidate = requireClientMessageId(idGenerator.create());
            } catch (RuntimeException error) {
                throw new PersistenceException("Failed to create client message id", error);
            }
            boolean duplicate = false;
            for (Entry entry : entries) {
                if (candidate.equals(entry.clientUserMessageId)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) return candidate;
        }
        throw new PersistenceException("Could not create a unique client message id");
    }

    private static String encode(List<Entry> entries) throws PersistenceException {
        try {
            JSONObject root = new JSONObject();
            root.put("version", FORMAT_VERSION);
            JSONArray encodedEntries = new JSONArray();
            for (Entry entry : entries) {
                JSONObject encodedEntry = new JSONObject();
                encodedEntry.put("clientUserMessageId", entry.clientUserMessageId);
                encodedEntry.put("threadId", entry.threadId == null ? JSONObject.NULL : entry.threadId);
                encodedEntry.put("selectionEpoch", entry.selectionEpoch);
                encodedEntry.put("prompt", entry.prompt);
                JSONArray encodedAttachments = new JSONArray();
                for (AttachmentMetadata attachment : entry.attachments) {
                    JSONObject encodedAttachment = new JSONObject();
                    encodedAttachment.put("displayName", attachment.displayName);
                    encodedAttachment.put("relativePath", attachment.relativePath);
                    encodedAttachment.put("image", attachment.image);
                    encodedAttachments.put(encodedAttachment);
                }
                encodedEntry.put("attachments", encodedAttachments);
                encodedEntries.put(encodedEntry);
            }
            root.put("entries", encodedEntries);
            String encoded = root.toString();
            if (encoded.length() > MAX_ENCODED_CHARS) {
                throw new PersistenceException("Pending prompts exceed storage limit");
            }
            return encoded;
        } catch (PersistenceException error) {
            throw error;
        } catch (Exception error) {
            throw new PersistenceException("Failed to encode pending prompts", error);
        }
    }

    private static List<Entry> decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_CHARS) {
            return new ArrayList<>();
        }
        List<Entry> decoded = new ArrayList<>();
        Set<String> clientMessageIds = new HashSet<>();
        try {
            JSONObject root = new JSONObject(encoded);
            if (root.optInt("version", -1) != FORMAT_VERSION) return decoded;
            JSONArray encodedEntries = root.optJSONArray("entries");
            if (encodedEntries == null) return decoded;
            for (int index = 0; index < encodedEntries.length() && decoded.size() < MAX_ENTRIES; index++) {
                JSONObject encodedEntry = encodedEntries.optJSONObject(index);
                if (encodedEntry == null) continue;
                try {
                    String clientMessageId = requireClientMessageId(
                        encodedEntry.optString("clientUserMessageId", ""));
                    if (!clientMessageIds.add(clientMessageId)) continue;
                    String threadId = encodedEntry.isNull("threadId")
                        ? null : encodedEntry.optString("threadId", null);
                    long selectionEpoch = encodedEntry.optLong("selectionEpoch", -1L);
                    String prompt = encodedEntry.optString("prompt", null);
                    List<AttachmentMetadata> attachments = new ArrayList<>();
                    JSONArray encodedAttachments = encodedEntry.optJSONArray("attachments");
                    if (encodedAttachments != null) {
                        for (int attachmentIndex = 0;
                             attachmentIndex < encodedAttachments.length()
                                 && attachments.size() < MAX_ATTACHMENTS;
                             attachmentIndex++) {
                            JSONObject encodedAttachment = encodedAttachments.optJSONObject(attachmentIndex);
                            if (encodedAttachment == null) continue;
                            try {
                                attachments.add(new AttachmentMetadata(
                                    encodedAttachment.optString("displayName", ""),
                                    encodedAttachment.optString("relativePath", ""),
                                    encodedAttachment.optBoolean("image", false)));
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                    decoded.add(new Entry(
                        clientMessageId, threadId, selectionEpoch, prompt, attachments));
                } catch (IllegalArgumentException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return decoded;
    }

    private static List<AttachmentMetadata> immutableAttachments(
        List<AttachmentMetadata> attachments
    ) {
        if (attachments == null || attachments.isEmpty()) return Collections.emptyList();
        if (attachments.size() > MAX_ATTACHMENTS) {
            throw new IllegalArgumentException("Too many attachments");
        }
        List<AttachmentMetadata> copy = new ArrayList<>(attachments.size());
        for (AttachmentMetadata attachment : attachments) {
            if (attachment == null) throw new IllegalArgumentException("Attachment metadata is null");
            copy.add(attachment);
        }
        return Collections.unmodifiableList(copy);
    }

    private static String requirePrompt(String prompt) {
        if (prompt == null || prompt.isEmpty() || prompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("Invalid prompt");
        }
        return prompt;
    }

    private static String requireClientMessageId(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.length() < 9
            || clientMessageId.length() > MAX_CLIENT_MESSAGE_ID_CHARS
            || !clientMessageId.startsWith("android-")) {
            throw new IllegalArgumentException("Invalid client message id");
        }
        for (int index = "android-".length(); index < clientMessageId.length(); index++) {
            char value = clientMessageId.charAt(index);
            if (!Character.isLetterOrDigit(value) && value != '-' && value != '_') {
                throw new IllegalArgumentException("Invalid client message id");
            }
        }
        return clientMessageId;
    }

    private static String normalizeThreadId(String threadId) {
        if (threadId == null || threadId.isEmpty()) return null;
        if (threadId.length() > MAX_THREAD_ID_CHARS) throw new IllegalArgumentException("Thread id is too long");
        for (int index = 0; index < threadId.length(); index++) {
            if (Character.isISOControl(threadId.charAt(index))) {
                throw new IllegalArgumentException("Thread id contains control characters");
            }
        }
        return threadId;
    }

    private static String normalizeDisplayName(String displayName, String relativePath) {
        String value = displayName == null ? "" : displayName.trim();
        StringBuilder sanitized = new StringBuilder(Math.min(value.length(), MAX_DISPLAY_NAME_CHARS));
        for (int index = 0; index < value.length() && sanitized.length() < MAX_DISPLAY_NAME_CHARS; index++) {
            char character = value.charAt(index);
            sanitized.append(Character.isISOControl(character) ? '_' : character);
        }
        if (sanitized.length() > 0) return sanitized.toString();
        int separator = relativePath.lastIndexOf('/');
        return separator < 0 ? relativePath : relativePath.substring(separator + 1);
    }

    private static String requireSafeRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isEmpty()
            || relativePath.length() > MAX_RELATIVE_PATH_CHARS
            || relativePath.startsWith("/") || relativePath.startsWith("\\")
            || relativePath.indexOf('\\') >= 0 || relativePath.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid attachment path");
        }
        String[] segments = relativePath.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("Invalid attachment path");
            }
        }
        return relativePath;
    }
}
