package app.pforge.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import app.pforge.BuildConfig;
import app.pforge.R;
import app.pforge.app.codex.config.ApiEndpoint;
import app.pforge.app.codex.config.CodexRuntimeConfiguration;
import app.pforge.app.codex.protocol.AutoResolutionRetry;
import app.pforge.app.codex.protocol.AutoResolutionTimer;
import app.pforge.app.codex.protocol.PendingInteractionQueue;
import app.pforge.app.codex.protocol.ServerInteractionCodec;
import app.pforge.app.codex.security.ApiCredentialProxy;
import app.pforge.app.codex.security.ApiKeyStore;
import app.pforge.app.codex.security.SensitiveDataRedactor;
import app.pforge.shared.termux.TermuxConstants;
import app.pforge.shared.termux.shell.command.environment.TermuxShellEnvironment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class CodexAppServerService extends Service {
    public static final int STATE_STOPPED = 0;
    public static final int STATE_STARTING = 1;
    public static final int STATE_READY = 2;
    public static final int STATE_RECONNECTING = 3;
    public static final int STATE_FAILED = 4;

    private static final String API_PREFS = "palmforge_api";
    private static final String CHAT_PREFS = "palmforge_chat";
    private static final String WORKSPACE = TermuxConstants.TERMUX_HOME_DIR_PATH + "/workspace";
    private static final String CHANNEL_BACKGROUND = "palmforge_agent_background";
    private static final String CHANNEL_ATTENTION = "palmforge_agent_attention";
    private static final String ACTION_AUTO_RESOLVE_INTERACTION =
        BuildConfig.APPLICATION_ID + ".action.AUTO_RESOLVE_INTERACTION";
    private static final String EXTRA_AUTO_RESOLUTION_KEY = "auto_resolution_key";
    private static final String EXTRA_AUTO_RESOLUTION_GENERATION = "auto_resolution_generation";
    private static final String EXTRA_AUTO_RESOLUTION_TOKEN = "auto_resolution_token";
    private static final String EXTRA_AUTO_RESOLUTION_INSTANCE = "auto_resolution_instance";
    private static final int FOREGROUND_NOTIFICATION_ID = 7340;
    private static final int COMPLETION_NOTIFICATION_ID = 7341;
    private static final int APPROVAL_NOTIFICATION_ID = 7342;
    private static final int INITIALIZE_REQUEST_ID = 1;
    private static final int MAX_PENDING_SERVER_REQUESTS = 32;
    private static final int MAX_PENDING_CLIENT_RESPONSES = 64;
    private static final int MAX_PENDING_WRITES = 256;
    private static final long WAKE_LOCK_TIMEOUT_MILLIS = 15 * 60 * 1000L;
    private static final long WAKE_LOCK_RENEW_INTERVAL_MILLIS = 5 * 60 * 1000L;
    private static final long STABLE_RUNTIME_MILLIS = 30_000L;
    private static final int MAX_CONSECUTIVE_START_FAILURES = 8;

    public interface Listener {
        void onServerStateChanged(int state, int generation, long configRevision, String detail);
        void onServerMessage(int generation, String message);
    }

    public final class LocalBinder extends Binder {
        public CodexAppServerService getService() {
            return CodexAppServerService.this;
        }
    }

    private final LocalBinder binder = new LocalBinder();
    private final String autoResolutionInstanceId = UUID.randomUUID().toString();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger nextRequestId = new AtomicInteger(INITIALIZE_REQUEST_ID + 1);
    private final AtomicInteger nextAlarmRequestCode = new AtomicInteger(1);
    private final List<Listener> listeners = new ArrayList<>();
    private final PendingInteractionQueue pendingInteractions =
        new PendingInteractionQueue(MAX_PENDING_SERVER_REQUESTS);
    private final LinkedHashMap<String, String> pendingClientResponses = new LinkedHashMap<>();
    private final Map<String, PendingAutoResolution> pendingAutoResolutions = new LinkedHashMap<>();
    private final Set<String> activeThreadIds = new HashSet<>();
    private final Map<String, Long> activeThreadStartedAt = new LinkedHashMap<>();
    private final ThreadPoolExecutor writerExecutor = new ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(MAX_PENDING_WRITES),
        runnable -> new Thread(runnable, "palmforge-app-server-writer"),
        new ThreadPoolExecutor.AbortPolicy());
    private final Runnable wakeLockRenewal = new Runnable() {
        @Override
        public void run() {
            boolean shouldRelease;
            synchronized (CodexAppServerService.this) {
                shouldRelease = !hasRunnableTurnLocked() || shuttingDown;
            }
            if (shouldRelease) {
                releaseWakeLock();
                return;
            }
            renewWakeLock(true);
            mainHandler.postDelayed(this, WAKE_LOCK_RENEW_INTERVAL_MILLIS);
        }
    };

    private static final class ProtocolObservation {
        final boolean dispatchCurrent;
        final String followUpMessage;

        ProtocolObservation(boolean dispatchCurrent, String followUpMessage) {
            this.dispatchCurrent = dispatchCurrent;
            this.followUpMessage = followUpMessage;
        }
    }

    private interface WriteObserver {
        void onSuccess();
        void onFailure();
    }

    private static final class PendingAutoResolution {
        final String key;
        final int sourceGeneration;
        final Object requestId;
        final JSONObject params;
        final int alarmRequestCode;
        AutoResolutionRetry.State retryState;
        Runnable scheduledWake;
        PendingIntent alarmIntent;

        PendingAutoResolution(
            String key,
            int sourceGeneration,
            Object requestId,
            JSONObject params,
            int alarmRequestCode,
            AutoResolutionRetry.State retryState
        ) {
            this.key = key;
            this.sourceGeneration = sourceGeneration;
            this.requestId = requestId;
            this.params = params;
            this.alarmRequestCode = alarmRequestCode;
            this.retryState = retryState;
        }
    }

    private static final class ConfigurationException extends Exception {
        ConfigurationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private Process serverProcess;
    private boolean serverProcessOwnsGroup;
    private BufferedWriter serverInput;
    private ApiCredentialProxy credentialProxy;
    private PowerManager.WakeLock wakeLock;
    private long wakeLockRenewedAtElapsedRealtime;
    private boolean processStarting;
    private boolean initialized;
    private boolean desiredRunning;
    private boolean shuttingDown;
    private volatile boolean turnRunning;
    private long turnStartedAtElapsedRealtime;
    private int state = STATE_STOPPED;
    private int generation;
    private int consecutiveFailures;
    private long readyAtElapsedRealtime;
    private long activeConfigRevision = Long.MIN_VALUE;
    private long desiredConfigRevision = Long.MIN_VALUE;
    private String stateDetail = "本地 Agent 尚未启动";

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_AUTO_RESOLVE_INTERACTION.equals(intent.getAction())) {
            if (handleAutoResolutionIntent(intent)) return START_STICKY;
            synchronized (this) {
                if (serverProcess != null || processStarting || desiredRunning) return START_STICKY;
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        startForeground(FOREGROUND_NOTIFICATION_ID, buildForegroundNotification("正在准备本地 Agent…"));
        File executable = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "codex");
        SharedPreferences apiPreferences = getSharedPreferences(API_PREFS, MODE_PRIVATE);
        boolean endpointAllowed = ApiEndpoint.isAllowed(
            ApiEndpoint.normalize(apiPreferences.getString("base_url", "")),
            apiPreferences.getBoolean("allow_insecure_http", false));
        String model = apiPreferences.getString("model", "");
        int authMode = apiPreferences.getInt("auth_mode", ApiCredentialProxy.AUTH_BEARER);
        String header = apiPreferences.getString("header_name", "x-api-key");
        boolean authenticationAllowed = authMode == ApiCredentialProxy.AUTH_BEARER
            || authMode == ApiCredentialProxy.AUTH_NONE
            || authMode == ApiCredentialProxy.AUTH_CUSTOM_HEADER
                && ApiEndpoint.isSafeCredentialHeaderName(header);
        if (executable.isFile() && endpointAllowed && model != null && !model.trim().isEmpty()
            && authenticationAllowed) {
            startOrRestart(readConfigRevision());
        } else {
            stopForeground(true);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        Process process;
        boolean processOwnsGroup;
        ApiCredentialProxy proxy;
        BufferedWriter input;
        mainHandler.removeCallbacks(wakeLockRenewal);
        synchronized (this) {
            shuttingDown = true;
            desiredRunning = false;
            process = serverProcess;
            processOwnsGroup = serverProcessOwnsGroup;
            proxy = credentialProxy;
            input = serverInput;
            serverProcess = null;
            serverProcessOwnsGroup = false;
            serverInput = null;
            credentialProxy = null;
            clearPendingInteractionsLocked();
            writerExecutor.getQueue().clear();
        }
        if (proxy != null) proxy.close();
        closeWriter(input);
        terminateProcessGroup(process, processOwnsGroup);
        writerExecutor.shutdownNow();
        releaseWakeLock();
        cancelNotification(APPROVAL_NOTIFICATION_ID);
        super.onDestroy();
    }

    public synchronized void registerListener(Listener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
        listener.onServerStateChanged(state, generation, activeConfigRevision, stateDetail);
        if (!pendingClientResponses.isEmpty()) {
            List<String> pending = new ArrayList<>(pendingClientResponses.values());
            pendingClientResponses.clear();
            for (String message : pending) listener.onServerMessage(generation, message);
        }
        String pendingInteraction = pendingInteractions.firstMessage();
        if (pendingInteraction != null) listener.onServerMessage(generation, pendingInteraction);
    }

    public synchronized void unregisterListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized boolean isRunningOrStarting() {
        return serverProcess != null || processStarting;
    }

    public synchronized boolean isReady() {
        return initialized && serverProcess != null;
    }

    public synchronized long getActiveConfigRevision() {
        return activeConfigRevision;
    }

    public synchronized long getTurnStartedAtElapsedRealtime() {
        return turnRunning ? turnStartedAtElapsedRealtime : 0L;
    }

    public synchronized long getTurnStartedAtElapsedRealtime(String threadId) {
        Long startedAt = activeThreadStartedAt.get(threadId);
        return startedAt == null ? 0L : startedAt;
    }

    public synchronized Set<String> getWaitingThreadIds() {
        return pendingInteractions.waitingThreadIds();
    }

    public synchronized String getPendingInteractionThreadId(String requestKey) {
        return pendingInteractions.threadIdForKey(requestKey);
    }

    public void replayPendingInteractionForThread(String threadId) {
        final int sourceGeneration;
        final String message;
        synchronized (this) {
            if (serverProcess == null) return;
            message = pendingInteractions.firstMessageForThread(threadId);
            if (message == null) return;
            sourceGeneration = generation;
        }
        dispatchMessage(sourceGeneration, message);
    }

    public int allocateRequestId() {
        return nextRequestId.getAndIncrement();
    }

    public void startOrRestart(long configRevision) {
        Process processToStop = null;
        boolean processToStopOwnsGroup = false;
        ApiCredentialProxy proxyToClose = null;
        BufferedWriter inputToClose = null;
        synchronized (this) {
            if (shuttingDown) return;
            desiredRunning = true;
            desiredConfigRevision = configRevision;
            if ((serverProcess != null || processStarting) && activeConfigRevision != configRevision) {
                processToStop = serverProcess;
                processToStopOwnsGroup = serverProcessOwnsGroup;
                proxyToClose = credentialProxy;
                inputToClose = serverInput;
                credentialProxy = null;
                serverInput = null;
                initialized = false;
                updateStateLocked(STATE_RECONNECTING, "正在应用新的 API 配置…");
            } else if (serverProcess != null || processStarting) {
                if (initialized) notifyStateSnapshot();
                return;
            }
        }
        if (proxyToClose != null) proxyToClose.close();
        closeWriter(inputToClose);
        if (processToStop != null) {
            terminateProcessGroup(processToStop, processToStopOwnsGroup);
            return;
        }
        if (proxyToClose != null || inputToClose != null) return;
        launchIfNeeded(0);
    }

    public void sendJson(JSONObject message) throws Exception {
        final int expectedGeneration;
        String responseKey = null;
        synchronized (this) {
            if (serverInput == null || serverProcess == null) {
                throw new IllegalStateException("本地 Agent 尚未连接");
            }
            expectedGeneration = generation;
            if (!message.has("method") && message.has("id")) {
                responseKey = ServerInteractionCodec.requestKey(expectedGeneration, message.opt("id"));
                if (!pendingInteractions.claim(responseKey)) return;
            }
        }
        try {
            enqueueWrite(expectedGeneration, message.toString(), responseKey);
        } catch (RuntimeException error) {
            if (responseKey != null) pendingInteractions.unclaim(responseKey);
            throw error;
        }
    }

    private void launchIfNeeded(long delayMillis) {
        mainHandler.postDelayed(() -> {
            final int processGeneration;
            final long configRevision;
            synchronized (CodexAppServerService.this) {
                if (shuttingDown || !desiredRunning || serverProcess != null || processStarting) return;
                processStarting = true;
                initialized = false;
                turnRunning = false;
                turnStartedAtElapsedRealtime = 0L;
                activeThreadIds.clear();
                activeThreadStartedAt.clear();
                clearPendingInteractionsLocked();
                pendingClientResponses.clear();
                writerExecutor.getQueue().clear();
                processGeneration = ++generation;
                configRevision = desiredConfigRevision == Long.MIN_VALUE ? readConfigRevision() : desiredConfigRevision;
                activeConfigRevision = configRevision;
                updateStateLocked(consecutiveFailures == 0 ? STATE_STARTING : STATE_RECONNECTING,
                    consecutiveFailures == 0 ? "正在启动本地 Agent…" : "本地 Agent 正在自动恢复…");
            }
            cancelNotification(APPROVAL_NOTIFICATION_ID);
            new Thread(() -> runServer(processGeneration, configRevision), "palmforge-app-server").start();
        }, delayMillis);
    }

    private void runServer(int processGeneration, long configRevision) {
        Process process = null;
        boolean processOwnsGroup = false;
        ApiCredentialProxy proxy = null;
        boolean reachedReady = false;
        boolean fatalConfiguration = false;
        long readyDurationMillis = 0L;
        String launchError = "";
        try {
            File workspace = new File(WORKSPACE);
            workspace.mkdirs();
            proxy = prepareCredentialProxy();
            synchronized (this) {
                if (shuttingDown || !desiredRunning || configRevision != desiredConfigRevision) {
                    processStarting = false;
                    if (!shuttingDown && desiredRunning) launchIfNeeded(0);
                    return;
                }
                credentialProxy = proxy;
            }
            File setsid = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "setsid");
            List<String> command = new ArrayList<>();
            processOwnsGroup = setsid.isFile() && setsid.canExecute();
            if (processOwnsGroup) command.add(setsid.getAbsolutePath());
            command.add(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/codex");
            command.add("app-server");
            command.add("--stdio");
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(workspace);
            configureTermuxEnvironment(builder, proxy.getSessionToken());
            process = builder.start();
            synchronized (this) {
                if (shuttingDown || !desiredRunning || configRevision != desiredConfigRevision) {
                    processStarting = false;
                    terminateProcessGroup(process, processOwnsGroup);
                    if (!shuttingDown && desiredRunning) launchIfNeeded(0);
                    return;
                }
                serverProcess = process;
                serverProcessOwnsGroup = processOwnsGroup;
                serverInput = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
                processStarting = false;
            }
            startStdoutReader(process, processGeneration);
            startStderrReader(process);
            sendInitialize(processGeneration);
            int exitCode = process.waitFor();
            synchronized (this) {
                reachedReady = initialized;
                if (reachedReady && readyAtElapsedRealtime > 0L) {
                    readyDurationMillis = SystemClock.elapsedRealtime() - readyAtElapsedRealtime;
                }
                if (serverProcess == process) {
                    serverProcess = null;
                    serverProcessOwnsGroup = false;
                    serverInput = null;
                    initialized = false;
                    turnRunning = false;
                    turnStartedAtElapsedRealtime = 0L;
                    activeThreadIds.clear();
                    activeThreadStartedAt.clear();
                    clearPendingInteractionsLocked();
                    pendingClientResponses.clear();
                    readyAtElapsedRealtime = 0L;
                }
                processStarting = false;
            }
            launchError = "本地 Agent 已停止（" + exitCode + "）";
        } catch (ConfigurationException error) {
            fatalConfiguration = true;
            launchError = safeMessage(error);
            synchronized (this) {
                processStarting = false;
                initialized = false;
            }
        } catch (Exception error) {
            launchError = safeMessage(error);
            synchronized (this) {
                reachedReady = initialized;
                if (reachedReady && readyAtElapsedRealtime > 0L) {
                    readyDurationMillis = SystemClock.elapsedRealtime() - readyAtElapsedRealtime;
                }
                if (serverProcess == process) {
                    serverProcess = null;
                    serverProcessOwnsGroup = false;
                    serverInput = null;
                    initialized = false;
                    turnRunning = false;
                    turnStartedAtElapsedRealtime = 0L;
                    activeThreadIds.clear();
                    activeThreadStartedAt.clear();
                    clearPendingInteractionsLocked();
                    pendingClientResponses.clear();
                    readyAtElapsedRealtime = 0L;
                }
                processStarting = false;
            }
        } finally {
            if (proxy != null) {
                synchronized (this) {
                    if (credentialProxy == proxy) credentialProxy = null;
                }
                proxy.close();
            }
            releaseWakeLock();
            cancelNotification(APPROVAL_NOTIFICATION_ID);
        }

        boolean restart;
        boolean stopFailedService;
        long retryDelay;
        synchronized (this) {
            if (shuttingDown) return;
            if (fatalConfiguration) desiredRunning = false;
            if (reachedReady && readyDurationMillis >= STABLE_RUNTIME_MILLIS) consecutiveFailures = 0;
            else consecutiveFailures++;
            boolean failureBudgetExhausted = !reachedReady
                && consecutiveFailures >= MAX_CONSECUTIVE_START_FAILURES;
            if (failureBudgetExhausted) desiredRunning = false;
            restart = desiredRunning;
            stopFailedService = fatalConfiguration || failureBudgetExhausted;
            retryDelay = Math.min(15000L, 700L * (1L << Math.min(consecutiveFailures, 4)));
            updateStateLocked(stopFailedService ? STATE_FAILED : restart ? STATE_RECONNECTING : STATE_STOPPED,
                fatalConfiguration ? launchError : failureBudgetExhausted
                    ? "本地 Agent 多次启动失败，请检查配置后重试"
                    : restart ? "本地 Agent 连接中断，正在恢复…" : launchError);
        }
        if (restart) launchIfNeeded(retryDelay);
        else if (stopFailedService) mainHandler.post(() -> {
            stopForeground(true);
            stopSelf();
        });
    }

    private void terminateProcessGroup(Process process, boolean ownsProcessGroup) {
        if (process == null) return;
        if (ownsProcessGroup && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            long pid = processPid(process);
            if (pid > 0L && pid <= Integer.MAX_VALUE) {
                try {
                    Os.kill(-(int) pid, OsConstants.SIGTERM);
                } catch (Exception ignored) {
                }
            }
        }
        process.destroy();
        mainHandler.postDelayed(() -> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !process.isAlive()) return;
            long pid = processPid(process);
            if (ownsProcessGroup && pid > 0L && pid <= Integer.MAX_VALUE) {
                try {
                    Os.kill(-(int) pid, OsConstants.SIGKILL);
                } catch (Exception ignored) {
                }
            }
            process.destroyForcibly();
        }, 2000L);
    }

    private static long processPid(Process process) {
        try {
            Object value = Process.class.getMethod("pid").invoke(process);
            return value instanceof Number ? ((Number) value).longValue() : -1L;
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static void closeWriter(BufferedWriter writer) {
        if (writer == null) return;
        try {
            writer.close();
        } catch (Exception ignored) {
        }
    }

    private ApiCredentialProxy prepareCredentialProxy() throws ConfigurationException {
        try {
            SharedPreferences preferences = getSharedPreferences(API_PREFS, MODE_PRIVATE);
            String endpoint = ApiEndpoint.normalize(preferences.getString("base_url", ""));
            boolean allowInsecureRemote = preferences.getBoolean("allow_insecure_http", false);
            String model = preferences.getString("model", "");
            int authMode = preferences.getInt("auth_mode", ApiCredentialProxy.AUTH_BEARER);
            String header = preferences.getString("header_name", "x-api-key");
            String credential = ApiKeyStore.loadOrThrow(this);
            if (model == null || model.trim().isEmpty()) {
                throw new IllegalArgumentException("Model is missing");
            }
            ApiCredentialProxy proxy = ApiCredentialProxy.start(
                endpoint,
                allowInsecureRemote,
                authMode,
                header,
                credential);
            try {
                CodexRuntimeConfiguration.writeForProxy(model, proxy.getLocalBaseUrl());
                return proxy;
            } catch (Exception error) {
                proxy.close();
                throw error;
            }
        } catch (Exception error) {
            throw new ConfigurationException("API 配置或加密密钥不可用，请重新保存配置", error);
        }
    }

    private void configureTermuxEnvironment(ProcessBuilder builder, String proxyToken) {
        Map<String, String> environment = builder.environment();
        environment.clear();
        environment.putAll(new TermuxShellEnvironment().getEnvironment(getApplicationContext(), false));
        environment.remove("LD_PRELOAD");
        environment.remove("LD_LIBRARY_PATH");
        environment.put(ApiCredentialProxy.TOKEN_ENVIRONMENT_VARIABLE, proxyToken);
    }

    private void sendInitialize(int processGeneration) throws Exception {
        JSONObject clientInfo = new JSONObject();
        clientInfo.put("name", "palmforge_android");
        clientInfo.put("title", "PalmForge");
        clientInfo.put("version", BuildConfig.VERSION_NAME);
        JSONObject params = new JSONObject();
        params.put("clientInfo", clientInfo);
        JSONObject capabilities = new JSONObject();
        capabilities.put("experimentalApi", true);
        capabilities.put("requestAttestation", false);
        capabilities.put("mcpServerOpenaiFormElicitation", false);
        capabilities.put("optOutNotificationMethods", new JSONArray());
        params.put("capabilities", capabilities);
        JSONObject request = new JSONObject();
        request.put("method", "initialize");
        request.put("id", INITIALIZE_REQUEST_ID);
        request.put("params", params);
        enqueueWrite(processGeneration, request.toString(), null);
    }

    private void enqueueWrite(int expectedGeneration, String payload, String responseKey) {
        enqueueWrite(expectedGeneration, payload, responseKey, null);
    }

    private void enqueueWrite(
        int expectedGeneration,
        String payload,
        String responseKey,
        WriteObserver observer
    ) {
        try {
            writerExecutor.execute(() -> writeMessage(expectedGeneration, payload, responseKey, observer));
        } catch (RejectedExecutionException error) {
            if (responseKey != null) pendingInteractions.unclaim(responseKey);
            notifyWriteFailure(observer);
            throw new IllegalStateException("本地 Agent 写入队列已满，请稍后重试", error);
        }
    }

    private void writeMessage(
        int expectedGeneration,
        String payload,
        String responseKey,
        WriteObserver observer
    ) {
        BufferedWriter writer;
        Process process;
        synchronized (this) {
            if (generation != expectedGeneration || serverInput == null || serverProcess == null) {
                if (responseKey != null) pendingInteractions.unclaim(responseKey);
                writer = null;
                process = null;
            } else {
                writer = serverInput;
                process = serverProcess;
            }
        }
        if (writer == null) {
            notifyWriteFailure(observer);
            return;
        }
        try {
            writer.write(payload);
            writer.newLine();
            writer.flush();
            if (responseKey != null) {
                boolean noPendingRequests;
                boolean resumeWakeLock;
                String nextPendingRequest;
                PendingAutoResolution autoResolution;
                synchronized (this) {
                    PendingInteractionQueue.Removal removal = pendingInteractions.remove(responseKey);
                    autoResolution = pendingAutoResolutions.remove(responseKey);
                    noPendingRequests = removal.isEmpty();
                    resumeWakeLock = hasRunnableTurnLocked();
                    nextPendingRequest = removal.wasHeadRemoved() ? removal.getNextMessage() : null;
                }
                notifyWriteSuccess(observer);
                cancelAutoResolution(autoResolution);
                if (resumeWakeLock) acquireWakeLock();
                else releaseWakeLock();
                if (noPendingRequests) {
                    cancelNotification(APPROVAL_NOTIFICATION_ID);
                    if (turnRunning) updateForegroundNotification("任务正在运行");
                } else if (nextPendingRequest != null) {
                    dispatchMessage(expectedGeneration, nextPendingRequest);
                }
            } else notifyWriteSuccess(observer);
        } catch (Exception error) {
            boolean currentProcess;
            synchronized (this) {
                if (responseKey != null) pendingInteractions.unclaim(responseKey);
                currentProcess = generation == expectedGeneration && serverProcess == process;
                if (currentProcess) {
                    updateStateLocked(STATE_RECONNECTING, "本地 Agent 写入失败，正在恢复…");
                }
            }
            notifyWriteFailure(observer);
            if (currentProcess) process.destroy();
        }
    }

    private static void notifyWriteSuccess(WriteObserver observer) {
        if (observer == null) return;
        try {
            observer.onSuccess();
        } catch (Exception ignored) {
        }
    }

    private static void notifyWriteFailure(WriteObserver observer) {
        if (observer == null) return;
        try {
            observer.onFailure();
        } catch (Exception ignored) {
        }
    }

    private void startStdoutReader(Process process, int processGeneration) {
        new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.trim().isEmpty()) handleIncomingLine(process, processGeneration, line);
                }
            } catch (Exception ignored) {
            }
        }, "palmforge-app-server-stdout").start();
    }

    private void handleIncomingLine(Process process, int processGeneration, String line) {
        synchronized (this) {
            if (serverProcess != process || generation != processGeneration) return;
        }
        JSONObject message;
        try {
            message = new JSONObject(line);
        } catch (Exception ignored) {
            return;
        }
        if (message.optInt("id", Integer.MIN_VALUE) == INITIALIZE_REQUEST_ID && !message.has("method")) {
            if (message.has("error")) {
                synchronized (this) {
                    updateStateLocked(STATE_FAILED, "本地 Agent 初始化失败");
                }
                process.destroy();
                return;
            }
            try {
                JSONObject initializedNotification = new JSONObject();
                initializedNotification.put("method", "initialized");
                synchronized (this) {
                    if (serverProcess != process || generation != processGeneration) return;
                    enqueueWrite(processGeneration, initializedNotification.toString(), null);
                    initialized = true;
                    readyAtElapsedRealtime = SystemClock.elapsedRealtime();
                    deleteErrorLog();
                    updateStateLocked(STATE_READY, "本地 Agent 已连接");
                }
            } catch (Exception error) {
                process.destroy();
            }
            return;
        }

        if (!isCurrentProcess(process, processGeneration)) return;
        ProtocolObservation observation = observeProtocolMessage(processGeneration, message, line);
        if (!isCurrentProcess(process, processGeneration)) return;
        if (observation.dispatchCurrent) dispatchMessage(processGeneration, line);
        if (observation.followUpMessage != null) {
            mainHandler.post(() -> dispatchMessage(processGeneration, observation.followUpMessage));
        }
    }

    private ProtocolObservation observeProtocolMessage(int sourceGeneration, JSONObject message, String rawLine) {
        String method = message.optString("method", "");
        if (method.isEmpty()) return new ProtocolObservation(true, null);
        if (message.has("id")) {
            Object requestId = message.opt("id");
            JSONObject params = message.optJSONObject("params");
            String key = ServerInteractionCodec.requestKey(sourceGeneration, requestId);
            PendingInteractionQueue.AddResult addResult;
            boolean releaseForInteraction;
            synchronized (this) {
                if (generation != sourceGeneration) return new ProtocolObservation(false, null);
                addResult = pendingInteractions.add(key, rawLine, requestThreadIdLocked(params));
                releaseForInteraction = !hasRunnableTurnLocked();
            }
            if (addResult == PendingInteractionQueue.AddResult.FULL) {
                sendServerRequestError(sourceGeneration, requestId, -32000, "Too many pending client interactions");
                return new ProtocolObservation(false, null);
            }
            if (addResult == PendingInteractionQueue.AddResult.DUPLICATE) {
                return new ProtocolObservation(false, null);
            }
            if (releaseForInteraction) releaseWakeLock();
            if (isApprovalMethod(method)) {
                updateForegroundNotification("任务等待你的授权");
                postAttentionNotification(APPROVAL_NOTIFICATION_ID, "任务需要授权", "点击查看并决定是否允许操作");
            } else if (isUserInputMethod(method)) {
                updateForegroundNotification("任务等待你的回答");
                postAttentionNotification(APPROVAL_NOTIFICATION_ID, "任务需要回答", "点击查看并回答 Agent 的问题");
                scheduleUserInputAutoResolution(sourceGeneration, requestId, params, key);
            } else {
                updateForegroundNotification("任务等待你的操作");
                postAttentionNotification(APPROVAL_NOTIFICATION_ID, "任务需要操作", "点击返回 PalmForge 继续");
            }
            return new ProtocolObservation(addResult == PendingInteractionQueue.AddResult.HEAD, null);
        }
        if ("serverRequest/resolved".equals(method)) {
            JSONObject params = message.optJSONObject("params");
            String nextPendingRequest = null;
            if (params != null && params.has("requestId")) {
                boolean noPendingRequests;
                boolean resumeWakeLock;
                PendingAutoResolution autoResolution;
                synchronized (this) {
                    String key = ServerInteractionCodec.requestKey(sourceGeneration, params.opt("requestId"));
                    PendingInteractionQueue.Removal removal = pendingInteractions.remove(key);
                    autoResolution = pendingAutoResolutions.remove(key);
                    noPendingRequests = removal.isEmpty();
                    nextPendingRequest = removal.wasHeadRemoved() ? removal.getNextMessage() : null;
                    resumeWakeLock = hasRunnableTurnLocked();
                }
                cancelAutoResolution(autoResolution);
                if (resumeWakeLock) acquireWakeLock();
                else releaseWakeLock();
                if (noPendingRequests) {
                    cancelNotification(APPROVAL_NOTIFICATION_ID);
                    updateForegroundNotification(turnRunning ? "任务正在运行" : "本地 Agent 已连接");
                }
            }
            return new ProtocolObservation(true, nextPendingRequest);
        }
        if ("thread/started".equals(method)) {
            JSONObject params = message.optJSONObject("params");
            JSONObject thread = params == null ? null : params.optJSONObject("thread");
            String startedThreadId = thread == null ? "" : thread.optString("id", "");
            if (!startedThreadId.isEmpty()) {
                getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit()
                    .putString("thread_id", startedThreadId).apply();
            }
            return new ProtocolObservation(true, null);
        }
        if ("turn/started".equals(method)) {
            JSONObject params = message.optJSONObject("params");
            String activeThreadId = params == null ? "" : params.optString("threadId", "");
            if (activeThreadId.isEmpty()) activeThreadId = "default";
            boolean shouldAcquireWakeLock;
            synchronized (this) {
                boolean firstActiveThread = activeThreadIds.isEmpty();
                long startedAt = SystemClock.elapsedRealtime();
                if (activeThreadIds.add(activeThreadId)) activeThreadStartedAt.put(activeThreadId, startedAt);
                if (firstActiveThread) turnStartedAtElapsedRealtime = startedAt;
                turnRunning = true;
                shouldAcquireWakeLock = hasRunnableTurnLocked();
            }
            if (shouldAcquireWakeLock) acquireWakeLock();
            updateForegroundNotification("任务正在运行");
        } else if ("turn/completed".equals(method)) {
            JSONObject params = message.optJSONObject("params");
            String completedThreadId = params == null ? "" : params.optString("threadId", "");
            if (completedThreadId.isEmpty()) completedThreadId = "default";
            boolean allTasksCompleted;
            boolean hasPendingInteractions;
            boolean hasRunnableTurns;
            List<PendingAutoResolution> cancelledAutoResolutions;
            String nextPendingRequest;
            synchronized (this) {
                activeThreadIds.remove(completedThreadId);
                activeThreadStartedAt.remove(completedThreadId);
                PendingInteractionQueue.Removal removal = pendingInteractions.removeThread(completedThreadId);
                cancelledAutoResolutions = removeAutoResolutionsLocked(removal.getRemovedKeys());
                nextPendingRequest = removal.wasHeadRemoved() ? removal.getNextMessage() : null;
                allTasksCompleted = activeThreadIds.isEmpty();
                hasPendingInteractions = !pendingInteractions.isEmpty();
                turnRunning = !allTasksCompleted;
                hasRunnableTurns = hasRunnableTurnLocked();
                if (allTasksCompleted) turnStartedAtElapsedRealtime = 0L;
            }
            for (PendingAutoResolution autoResolution : cancelledAutoResolutions) {
                cancelAutoResolution(autoResolution);
            }
            if (nextPendingRequest != null) dispatchMessage(sourceGeneration, nextPendingRequest);
            if (!hasPendingInteractions) cancelNotification(APPROVAL_NOTIFICATION_ID);
            if (!hasRunnableTurns) releaseWakeLock();
            else acquireWakeLock();
            if (allTasksCompleted) {
                synchronized (this) {
                    consecutiveFailures = 0;
                }
                updateForegroundNotification("本地 Agent 已连接");
            } else if (hasPendingInteractions) {
                updateForegroundNotification("任务等待你的操作");
            } else {
                updateForegroundNotification("仍有任务正在运行");
            }
            postAttentionNotification(COMPLETION_NOTIFICATION_ID, "任务已完成", "点击查看 PalmForge 的结果");
        }
        if (turnRunning) renewWakeLock();
        return new ProtocolObservation(true, null);
    }

    private void dispatchMessage(int sourceGeneration, String message) {
        List<Listener> snapshot;
        synchronized (this) {
            if (generation != sourceGeneration || serverProcess == null) return;
            try {
                JSONObject parsed = new JSONObject(message);
                if (!parsed.has("method") && parsed.has("id")) {
                    pendingClientResponses.put(
                        ServerInteractionCodec.requestKey(sourceGeneration, parsed.opt("id")), message);
                    while (pendingClientResponses.size() > MAX_PENDING_CLIENT_RESPONSES) {
                        String oldest = pendingClientResponses.keySet().iterator().next();
                        pendingClientResponses.remove(oldest);
                    }
                }
            } catch (Exception ignored) {
            }
            snapshot = new ArrayList<>(listeners);
        }
        for (Listener listener : snapshot) {
            try {
                listener.onServerMessage(sourceGeneration, message);
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized boolean isCurrentProcess(Process process, int sourceGeneration) {
        return serverProcess == process && generation == sourceGeneration;
    }

    private boolean isApprovalMethod(String method) {
        return "item/commandExecution/requestApproval".equals(method)
            || "item/fileChange/requestApproval".equals(method)
            || "item/permissions/requestApproval".equals(method)
            || "applyPatchApproval".equals(method)
            || "execCommandApproval".equals(method);
    }

    private boolean isUserInputMethod(String method) {
        return "item/tool/requestUserInput".equals(method);
    }

    private boolean hasRunnableTurnLocked() {
        if (!turnRunning || activeThreadIds.isEmpty()) return false;
        Set<String> waitingThreadIds = pendingInteractions.waitingThreadIds();
        for (String activeThreadId : activeThreadIds) {
            if (!waitingThreadIds.contains(activeThreadId)) return true;
        }
        return false;
    }

    private String requestThreadIdLocked(JSONObject params) {
        String requestThreadId = params == null ? "" : params.optString("threadId", "");
        if (!requestThreadId.isEmpty()) return requestThreadId;
        if (activeThreadIds.size() == 1) return activeThreadIds.iterator().next();
        return "default";
    }

    private void clearPendingInteractionsLocked() {
        for (PendingAutoResolution autoResolution : pendingAutoResolutions.values()) {
            cancelAutoResolution(autoResolution);
        }
        pendingAutoResolutions.clear();
        pendingInteractions.clear();
    }

    private List<PendingAutoResolution> removeAutoResolutionsLocked(List<String> keys) {
        List<PendingAutoResolution> cancelled = new ArrayList<>();
        for (String key : keys) {
            PendingAutoResolution autoResolution = pendingAutoResolutions.remove(key);
            if (autoResolution != null) cancelled.add(autoResolution);
        }
        return cancelled;
    }

    private boolean handleAutoResolutionIntent(Intent intent) {
        if (!autoResolutionInstanceId.equals(
            intent.getStringExtra(EXTRA_AUTO_RESOLUTION_INSTANCE))) return false;
        String key = intent.getStringExtra(EXTRA_AUTO_RESOLUTION_KEY);
        int sourceGeneration = intent.getIntExtra(EXTRA_AUTO_RESOLUTION_GENERATION, Integer.MIN_VALUE);
        long scheduleToken = intent.getLongExtra(EXTRA_AUTO_RESOLUTION_TOKEN, Long.MIN_VALUE);
        return handleAutoResolutionWake(key, sourceGeneration, scheduleToken);
    }

    private boolean handleAutoResolutionWake(String key, int sourceGeneration, long scheduleToken) {
        PendingAutoResolution autoResolution;
        AutoResolutionRetry.Transition transition;
        synchronized (this) {
            if (key == null || generation != sourceGeneration || serverProcess == null) return false;
            autoResolution = pendingAutoResolutions.get(key);
            if (autoResolution == null) return false;
            if (pendingInteractions.isClaimed(key)) return true;
            transition = AutoResolutionRetry.onWake(
                autoResolution.retryState, scheduleToken, SystemClock.elapsedRealtime());
            autoResolution.retryState = transition.getState();
        }
        if (transition.getAction() == AutoResolutionRetry.Action.SCHEDULE) {
            scheduleAutoResolutionWake(autoResolution, transition);
        } else if (transition.getAction() == AutoResolutionRetry.Action.ATTEMPT) {
            cancelAutoResolutionSchedule(autoResolution);
            attemptAutoResolution(autoResolution);
        }
        return true;
    }

    private void cancelAutoResolution(PendingAutoResolution autoResolution) {
        if (autoResolution == null) return;
        synchronized (this) {
            autoResolution.retryState = AutoResolutionRetry.cancel(autoResolution.retryState);
        }
        cancelAutoResolutionSchedule(autoResolution);
    }

    private void cancelAutoResolutionSchedule(PendingAutoResolution autoResolution) {
        Runnable scheduledWake;
        PendingIntent alarmIntent;
        synchronized (this) {
            scheduledWake = autoResolution.scheduledWake;
            alarmIntent = autoResolution.alarmIntent;
            autoResolution.scheduledWake = null;
            autoResolution.alarmIntent = null;
        }
        if (scheduledWake != null) mainHandler.removeCallbacks(scheduledWake);
        AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarmManager != null && alarmIntent != null) alarmManager.cancel(alarmIntent);
        if (alarmIntent != null) alarmIntent.cancel();
    }

    private void scheduleUserInputAutoResolution(
        int sourceGeneration,
        Object requestId,
        JSONObject params,
        String key
    ) {
        if (params == null || !params.has("autoResolutionMs") || params.isNull("autoResolutionMs")) return;
        long requestedDelayMillis = params.optLong("autoResolutionMs", 0L);
        if (requestedDelayMillis <= 0L) return;
        long now = SystemClock.elapsedRealtime();
        AutoResolutionTimer.Schedule timerSchedule = AutoResolutionTimer.schedule(now, requestedDelayMillis);
        AutoResolutionRetry.Transition transition = AutoResolutionRetry.start(
            timerSchedule.getTriggerAtElapsedRealtime(), now);
        PendingAutoResolution autoResolution = new PendingAutoResolution(
            key, sourceGeneration, requestId, params,
            nextAlarmRequestCode.getAndIncrement(), transition.getState());
        PendingAutoResolution previous;
        synchronized (this) {
            if (generation != sourceGeneration || !pendingInteractions.contains(key)) {
                return;
            }
            previous = pendingAutoResolutions.put(key, autoResolution);
        }
        cancelAutoResolution(previous);
        scheduleAutoResolutionWake(autoResolution, transition);
    }

    private void scheduleAutoResolutionWake(
        PendingAutoResolution autoResolution,
        AutoResolutionRetry.Transition transition
    ) {
        if (transition.getAction() != AutoResolutionRetry.Action.SCHEDULE
            || transition.getSchedule() == null) return;
        AutoResolutionRetry.Schedule schedule = transition.getSchedule();
        long scheduleToken = schedule.getToken();
        Runnable scheduledWake = () -> handleAutoResolutionWake(
            autoResolution.key, autoResolution.sourceGeneration, scheduleToken);
        Intent alarmIntent = new Intent(this, CodexAppServerService.class)
            .setAction(ACTION_AUTO_RESOLVE_INTERACTION)
            .putExtra(EXTRA_AUTO_RESOLUTION_KEY, autoResolution.key)
            .putExtra(EXTRA_AUTO_RESOLUTION_GENERATION, autoResolution.sourceGeneration)
            .putExtra(EXTRA_AUTO_RESOLUTION_TOKEN, scheduleToken)
            .putExtra(EXTRA_AUTO_RESOLUTION_INSTANCE, autoResolutionInstanceId);
        PendingIntent pendingAlarm = PendingIntent.getService(
            this,
            autoResolution.alarmRequestCode,
            alarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Runnable previousWake;
        PendingIntent previousAlarm;
        synchronized (this) {
            if (pendingAutoResolutions.get(autoResolution.key) != autoResolution
                || autoResolution.retryState.getPhase() != AutoResolutionRetry.Phase.WAITING
                || autoResolution.retryState.getScheduleToken() != scheduleToken) {
                pendingAlarm.cancel();
                return;
            }
            previousWake = autoResolution.scheduledWake;
            previousAlarm = autoResolution.alarmIntent;
            autoResolution.scheduledWake = scheduledWake;
            autoResolution.alarmIntent = pendingAlarm;
        }
        if (previousWake != null) mainHandler.removeCallbacks(previousWake);
        AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarmManager != null && previousAlarm != null) alarmManager.cancel(previousAlarm);
        mainHandler.postDelayed(scheduledWake, schedule.getHandlerDelayMillis());
        if (alarmManager == null) return;
        try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                schedule.getTriggerAtElapsedRealtime(),
                pendingAlarm);
        } catch (SecurityException error) {
            try {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    schedule.getTriggerAtElapsedRealtime(),
                    pendingAlarm);
            } catch (RuntimeException ignored) {
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void attemptAutoResolution(PendingAutoResolution autoResolution) {
        JSONObject response;
        try {
            response = new JSONObject();
            response.put("id", autoResolution.requestId);
            JSONObject result = new JSONObject();
            result.put("answers", ServerInteractionCodec.defaultUserInputAnswers(autoResolution.params));
            response.put("result", result);
        } catch (Exception error) {
            handleAutoResolutionWriteFailure(autoResolution, false);
            return;
        }
        boolean claimed;
        synchronized (this) {
            boolean valid = pendingAutoResolutions.get(autoResolution.key) == autoResolution
                && generation == autoResolution.sourceGeneration
                && autoResolution.retryState.getPhase() == AutoResolutionRetry.Phase.ATTEMPTING;
            if (!valid) return;
            claimed = pendingInteractions.claim(autoResolution.key);
        }
        if (!claimed) {
            handleAutoResolutionWriteFailure(autoResolution, false);
            return;
        }
        try {
            enqueueWrite(
                autoResolution.sourceGeneration,
                response.toString(),
                autoResolution.key,
                new WriteObserver() {
                    @Override
                    public void onSuccess() {
                        handleAutoResolutionWriteSuccess(autoResolution);
                    }

                    @Override
                    public void onFailure() {
                        handleAutoResolutionWriteFailure(autoResolution, true);
                    }
                });
        } catch (Exception ignored) {
        }
    }

    private void handleAutoResolutionWriteSuccess(PendingAutoResolution autoResolution) {
        synchronized (this) {
            if (autoResolution.retryState.getPhase() == AutoResolutionRetry.Phase.ATTEMPTING) {
                autoResolution.retryState = AutoResolutionRetry.onSuccess(autoResolution.retryState);
            }
        }
        cancelAutoResolutionSchedule(autoResolution);
    }

    private void handleAutoResolutionWriteFailure(
        PendingAutoResolution autoResolution,
        boolean releaseClaim
    ) {
        AutoResolutionRetry.Transition transition;
        synchronized (this) {
            if (releaseClaim) pendingInteractions.unclaim(autoResolution.key);
            if (pendingAutoResolutions.get(autoResolution.key) != autoResolution
                || generation != autoResolution.sourceGeneration
                || !pendingInteractions.contains(autoResolution.key)
                || autoResolution.retryState.getPhase() != AutoResolutionRetry.Phase.ATTEMPTING) return;
            transition = AutoResolutionRetry.onFailure(
                autoResolution.retryState,
                SystemClock.elapsedRealtime(),
                AutoResolutionRetry.DEFAULT_POLICY);
            autoResolution.retryState = transition.getState();
            if (transition.getAction() == AutoResolutionRetry.Action.GIVE_UP) {
                pendingAutoResolutions.remove(autoResolution.key);
            }
        }
        if (transition.getAction() == AutoResolutionRetry.Action.SCHEDULE) {
            scheduleAutoResolutionWake(autoResolution, transition);
        } else if (transition.getAction() == AutoResolutionRetry.Action.GIVE_UP) {
            cancelAutoResolutionSchedule(autoResolution);
            updateForegroundNotification("自动回答失败，等待你的操作");
            postAttentionNotification(
                APPROVAL_NOTIFICATION_ID,
                "自动回答未能送达",
                "点击返回 PalmForge 手动回答 Agent 的问题");
        }
    }

    private void sendServerRequestError(int sourceGeneration, Object requestId, int code, String message) {
        try {
            JSONObject response = new JSONObject();
            response.put("id", requestId);
            JSONObject error = new JSONObject();
            error.put("code", code);
            error.put("message", message);
            response.put("error", error);
            enqueueWrite(sourceGeneration, response.toString(), null);
        } catch (Exception ignored) {
        }
    }

    private void startStderrReader(Process process) {
        new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                StringBuilder recent = new StringBuilder();
                while ((line = reader.readLine()) != null) {
                    if (recent.length() > 4000) recent.delete(0, recent.length() - 2000);
                    recent.append(line).append('\n');
                }
                if (!processHasExited(process) || recent.length() == 0) return;
                SharedPreferences preferences = getSharedPreferences(API_PREFS, MODE_PRIVATE);
                String redacted = SensitiveDataRedactor.redact(
                    recent.toString().trim(),
                    ApiKeyStore.load(this),
                    preferences.getString("base_url", ""));
                try (FileOutputStream output = new FileOutputStream(new File(getCacheDir(), "codex-app-server-error.log"))) {
                    output.write(redacted.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        }, "palmforge-app-server-stderr").start();
    }

    private void deleteErrorLog() {
        File errorLog = new File(getCacheDir(), "codex-app-server-error.log");
        if (errorLog.isFile()) errorLog.delete();
    }

    private static boolean processHasExited(Process process) {
        try {
            process.exitValue();
            return true;
        } catch (IllegalThreadStateException ignored) {
            return false;
        }
    }

    private synchronized void updateStateLocked(int newState, String detail) {
        state = newState;
        stateDetail = detail;
        updateForegroundNotification(detail);
        notifyStateSnapshot();
    }

    private synchronized void notifyStateSnapshot() {
        int currentState = state;
        int currentGeneration = generation;
        long currentRevision = activeConfigRevision;
        String currentDetail = stateDetail;
        List<Listener> snapshot = new ArrayList<>(listeners);
        mainHandler.post(() -> {
            for (Listener listener : snapshot) {
                try {
                    listener.onServerStateChanged(currentState, currentGeneration, currentRevision, currentDetail);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void acquireWakeLock() {
        mainHandler.removeCallbacks(wakeLockRenewal);
        renewWakeLock(true);
        mainHandler.postDelayed(wakeLockRenewal, WAKE_LOCK_RENEW_INTERVAL_MILLIS);
    }

    private void renewWakeLock() {
        renewWakeLock(false);
    }

    private void renewWakeLock(boolean force) {
        synchronized (this) {
            if (!hasRunnableTurnLocked()) {
                if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
                wakeLock = null;
                wakeLockRenewedAtElapsedRealtime = 0L;
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (!force && wakeLock != null && wakeLock.isHeld()
                && now - wakeLockRenewedAtElapsedRealtime < WAKE_LOCK_RENEW_INTERVAL_MILLIS) return;
            PowerManager manager = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (manager == null) return;
            if (wakeLock == null) {
                wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PalmForge:agent-task");
                wakeLock.setReferenceCounted(false);
            } else if (wakeLock.isHeld()) {
                wakeLock.release();
            }
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MILLIS);
            wakeLockRenewedAtElapsedRealtime = now;
        }
    }

    private void releaseWakeLock() {
        mainHandler.removeCallbacks(wakeLockRenewal);
        synchronized (this) {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            wakeLock = null;
            wakeLockRenewedAtElapsedRealtime = 0L;
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel background = new NotificationChannel(
            CHANNEL_BACKGROUND, "PalmForge 后台任务", NotificationManager.IMPORTANCE_LOW);
        background.setDescription("保持本地 Agent 和正在执行的任务持续运行");
        NotificationChannel attention = new NotificationChannel(
            CHANNEL_ATTENTION, "PalmForge 任务提醒", NotificationManager.IMPORTANCE_DEFAULT);
        attention.setDescription("任务完成和需要授权时提醒");
        manager.createNotificationChannel(background);
        manager.createNotificationChannel(attention);
    }

    private Notification buildForegroundNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_BACKGROUND)
            .setSmallIcon(R.drawable.ic_service_notification)
            .setContentTitle("PalmForge")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build();
    }

    private void updateForegroundNotification(String text) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(FOREGROUND_NOTIFICATION_ID, buildForegroundNotification(text));
    }

    private void postAttentionNotification(int notificationId, String title, String text) {
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_service_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build();
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(notificationId, notification);
    }

    private void cancelNotification(int notificationId) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.cancel(notificationId);
    }

    private PendingIntent openAppIntent() {
        Intent intent = new Intent(this, CodexChatActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, intent, flags);
    }

    private long readConfigRevision() {
        return getSharedPreferences(API_PREFS, MODE_PRIVATE).getLong("config_revision", 0L);
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }
}
