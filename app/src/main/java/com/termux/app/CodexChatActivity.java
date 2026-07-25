package app.pforge.app;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.content.Context;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import io.noties.markwon.Markwon;

import app.pforge.R;
import app.pforge.app.activities.CodexConfigActivity;
import app.pforge.app.codex.config.ApiEndpoint;
import app.pforge.app.codex.config.ModelCatalogParser;
import app.pforge.app.codex.protocol.AppServerEventClassifier;
import app.pforge.app.codex.protocol.DurablePromptQueue;
import app.pforge.app.codex.protocol.RequestLedger;
import app.pforge.app.codex.protocol.ServerInteractionCodec;
import app.pforge.app.codex.protocol.SyncIntentQueue;
import app.pforge.app.codex.security.ApiCredentialProxy;
import app.pforge.app.codex.security.ApiKeyStore;
import app.pforge.shared.termux.TermuxConstants;
import app.pforge.shared.termux.shell.command.environment.TermuxShellEnvironment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public class CodexChatActivity extends AppCompatActivity {
    private static final String CHAT_PREFS = "palmforge_chat";
    private static final String CONTROL_PREFS = "palmforge_controls";
    private static final String API_PREFS = "palmforge_api";
    private static final String OUTPUT_PREFS = "palmforge_output_history";
    private static final String PENDING_OUTPUT_PREFIX = "pending:";
    private static final String TURN_OUTPUT_PREFIX = "turn:";
    private static final String OUTPUT_HISTORY_INDEX = "history_index";
    private static final String DRAFT_ATTACHMENTS_KEY = "draft_attachments";
    private static final String PENDING_DOWNLOAD_KEY = "pending_download_path";
    private static final String PENDING_PROMPTS_KEY = "pending_prompts_v1";
    private static final int MAX_RECORDED_OUTPUT_TURNS = 200;
    private static final int MAX_TOOL_DETAIL_CHARS = 16 * 1024;
    private static final int MAX_OPERATION_DETAIL_CHARS = 96 * 1024;
    private static final int MAX_WORKSPACE_SCAN_ENTRIES = 5000;
    private static final AtomicBoolean TOOL_INSTALL_RUNNING = new AtomicBoolean(false);
    private static final AtomicLong PROCESS_SELECTION_EPOCH = new AtomicLong();
    private static final RequestLedger REQUEST_LEDGER = new RequestLedger();
    private static final SyncIntentQueue SYNC_INTENT_QUEUE = new SyncIntentQueue();
    private static final ExecutorService WORKSPACE_EXECUTOR = Executors.newSingleThreadExecutor(
        runnable -> new Thread(runnable, "palmforge-workspace-scan"));
    private static final Set<String> TURN_PREPARATIONS = new HashSet<>();
    private static int requestLedgerGeneration = -1;
    private static final int PICK_FILES_REQUEST = 4301;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4302;
    private static final int STORAGE_PERMISSION_REQUEST = 4303;
    private static final int MAX_ATTACHMENTS = 20;
    private static final long MAX_ATTACHMENT_BYTES = 64L * 1024L * 1024L;
    private static final String WORKSPACE = TermuxConstants.TERMUX_HOME_DIR_PATH + "/workspace";
    private DrawerLayout drawer;
    private ScrollView messageScroll;
    private LinearLayout messageList;
    private View emptyState;
    private EditText promptInput;
    private TextView sendButton;
    private TextView stopButton;
    private TextView runStatus;
    private TextView activityIndicator;
    private TextView addFileButton;
    private TextView permissionButton;
    private TextView modeButton;
    private TextView modelButton;
    private TextView filesButton;
    private View attachmentScroll;
    private LinearLayout attachmentContainer;
    private LinearLayout taskList;
    private EditText taskSearchInput;
    private Markwon markwon;

    private final RequestLedger requestLedger = REQUEST_LEDGER;
    private final Map<String, TextView> agentItems = new HashMap<>();
    private final Map<String, TextView> toolItems = new HashMap<>();
    private final Map<String, ToolCardState> toolCardStates = new HashMap<>();
    private final Map<String, String> operationTitles = new LinkedHashMap<>();
    private final Map<String, String> operationDetails = new LinkedHashMap<>();
    private final Set<String> announcedOutputPaths = new HashSet<>();
    private final Set<String> outputScansInFlight = new HashSet<>();
    private final Set<String> displayedPendingPromptIds = new HashSet<>();
    private volatile Map<String, FileStamp> turnFileSnapshot = new HashMap<>();

    private CodexAppServerService appServerService;
    private File pendingDownloadFile;
    private boolean appServerBound;
    private boolean appServerBinding;
    private volatile boolean serverStarting;
    private volatile boolean serverReady;
    private volatile boolean threadReady;
    private volatile boolean threadStartInFlight;
    private volatile boolean bootstrapReady;
    private volatile boolean toolsInstalling;
    private static volatile boolean attachmentsLoading;
    private volatile boolean configNoticeShown;
    private volatile boolean running;
    private volatile boolean closing;
    private volatile boolean transportErrorShown;
    private long serverConfigRevision = Long.MIN_VALUE;
    private int attachedServerGeneration = -1;
    private long threadSelectionEpoch = PROCESS_SELECTION_EPOCH.get();
    private int latestThreadListRequestId = -1;
    private int latestModelListRequestId = -1;
    private final SyncIntentQueue syncIntentQueue = SYNC_INTENT_QUEUE;
    private final Handler activityHandler = new Handler(Looper.getMainLooper());
    private final Runnable taskSearchRequest = () -> {
        knownThreads = new JSONArray();
        threadListCursor = null;
        threadListLoading = false;
        updateTaskList();
        requestThreadList();
    };
    private final Runnable toolInstallWatcher = new Runnable() {
        @Override
        public void run() {
            if (closing) return;
            if (TOOL_INSTALL_RUNNING.get()) {
                activityHandler.postDelayed(this, 2000L);
                return;
            }
            toolsInstalling = false;
            if (hasDeveloperTools()) continueRuntimeStartup();
            else prepareRuntime();
        }
    };
    private long turnStartedAt;
    private int activityFrame;
    private String activityPhase = "正在思考";
    private TextView operationCard;
    private ToolCardState operationCardState;
    private JSONArray knownThreads = new JSONArray();
    private String threadListCursor;
    private boolean threadListLoading;
    private boolean showingArchivedThreads;
    private String threadSearchQuery = "";
    private boolean restoringHistory;
    private boolean userReviewingHistory;
    private String threadId;
    private static volatile String currentTurnId;
    private static volatile boolean pendingInterrupt;
    private static PendingSteer pendingSteer;
    private DurablePromptQueue queuedPrompts;
    private static final List<Attachment> selectedAttachments = new ArrayList<>();
    private final List<String> modelOptions = new ArrayList<>();
    private final Map<String, List<String>> modelEffortOptions = new HashMap<>();
    private final Map<String, String> modelDefaultEfforts = new HashMap<>();
    private String selectedModel = "";
    private String reasoningEffort = "high";
    private String permissionMode = "full-ask";
    private String collaborationMode = "default";
    private AlertDialog activeApprovalDialog;
    private String activeApprovalRequestKey;
    private final Set<String> deferredInteractionRequestKeys = new HashSet<>();

    private static final class Attachment {
        final String name;
        final String path;
        final boolean image;

        Attachment(String name, String path, boolean image) {
            this.name = name;
            this.path = path;
            this.image = image;
        }
    }

    private static final class PendingSteer {
        final String threadId;
        final String turnId;
        final long selectionEpoch;
        final String prompt;
        final List<Attachment> attachments;
        boolean recoveryAttempted;

        PendingSteer(
            String threadId,
            String turnId,
            long selectionEpoch,
            String prompt,
            List<Attachment> attachments
        ) {
            this.threadId = threadId;
            this.turnId = turnId;
            this.selectionEpoch = selectionEpoch;
            this.prompt = prompt;
            this.attachments = new ArrayList<>(attachments);
        }

        boolean matches(String candidateThreadId, String candidateTurnId, long candidateSelectionEpoch) {
            if (!threadId.equals(candidateThreadId) || selectionEpoch != candidateSelectionEpoch) return false;
            return candidateTurnId == null || candidateTurnId.isEmpty() || turnId.equals(candidateTurnId);
        }
    }

    private static final class ToolCardState {
        String title = "";
        String detail = "";
        boolean completed;
        boolean expanded;
        boolean aggregate;
        int count;
    }

    private static final class UserInputField {
        final String questionId;
        final RadioGroup optionGroup;
        final Map<Integer, String> optionValues;
        final int otherOptionId;
        final EditText freeText;

        UserInputField(
            String questionId,
            RadioGroup optionGroup,
            Map<Integer, String> optionValues,
            int otherOptionId,
            EditText freeText
        ) {
            this.questionId = questionId;
            this.optionGroup = optionGroup;
            this.optionValues = optionValues;
            this.otherOptionId = otherOptionId;
            this.freeText = freeText;
        }
    }

    private static final class FileStamp {
        final long modified;
        final long length;

        FileStamp(File file) {
            modified = file.lastModified();
            length = file.length();
        }

        FileStamp(long modified, long length) {
            this.modified = modified;
            this.length = length;
        }

        boolean matches(File file) {
            return modified == file.lastModified() && length == file.length();
        }
    }

    private static final class ScanBudget {
        int remaining = MAX_WORKSPACE_SCAN_ENTRIES;
        final Set<String> visitedDirectories = new HashSet<>();
        final String workspacePath;

        ScanBudget() {
            String canonicalPath;
            try {
                canonicalPath = new File(WORKSPACE).getCanonicalPath();
            } catch (Exception ignored) {
                canonicalPath = new File(WORKSPACE).getAbsolutePath();
            }
            workspacePath = canonicalPath;
        }
    }

    private final CodexAppServerService.Listener appServerListener = new CodexAppServerService.Listener() {
        @Override
        public void onServerStateChanged(int state, int generation, long configRevision, String detail) {
            handleServerStateChanged(state, generation, configRevision, detail);
        }

        @Override
        public void onServerMessage(int sourceGeneration, String message) {
            Runnable delivery = () -> {
                if (!appServerBound || appServerService == null || closing
                    || sourceGeneration != attachedServerGeneration) return;
                try {
                    handleServerMessage(new JSONObject(message), sourceGeneration);
                } catch (Exception ignored) {
                    addSystemCard("收到无法识别的 PalmForge 后端消息。", true);
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) delivery.run();
            else activityHandler.post(delivery);
        }
    };

    private final ServiceConnection appServerConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            CodexAppServerService.LocalBinder localBinder = (CodexAppServerService.LocalBinder) binder;
            appServerService = localBinder.getService();
            appServerBound = true;
            appServerBinding = false;
            appServerService.registerListener(appServerListener);
            if (bootstrapReady && hasApiConfig()) startServer();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            appServerBound = false;
            appServerBinding = false;
            appServerService = null;
            serverReady = false;
            serverStarting = false;
            runOnUiThread(() -> setStatus("本地 Agent 服务连接中断"));
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        disableLegacyFileReceivers();
        cleanupStaleSharedCopies(
            new File(getCacheDir(), "codex-shared"),
            System.currentTimeMillis() - 6L * 60L * 60L * 1000L);
        setContentView(R.layout.activity_codex_chat);
        markwon = Markwon.create(this);
        requestNotificationPermissionIfNeeded();
        boolean storedConfigMigrated = CodexConfigActivity.migrateStoredConfig(this);
        bindViews();
        threadId = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).getString("thread_id", null);
        initializeQueuedPrompts();
        restoreDraftAttachments();
        restorePendingDownload();
        loadControlSettings();
        bindActions();
        renderAttachmentChips();
        if (attachmentsLoading) {
            addFileButton.setEnabled(false);
            addFileButton.setAlpha(0.45f);
        }
        updateTaskList();
        if (storedConfigMigrated) addSystemCard("已自动修复旧版 API 鉴权与接口地址，可直接继续使用。", false);
        setStatus("正在准备本地运行环境…");
        TermuxInstaller.setupBootstrapIfNeeded(this, () -> {
            bootstrapReady = true;
            new File(WORKSPACE).mkdirs();
            prepareRuntime();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (threadId == null || threadId.isEmpty()) {
            threadId = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).getString("thread_id", null);
        }
        if (running) {
            activityHandler.removeCallbacks(activityTicker);
            activityHandler.post(activityTicker);
        }
        bindAppServerService();
    }

    @Override
    protected void onStop() {
        activityHandler.removeCallbacks(activityTicker);
        dismissActiveApproval();
        if (queuedPrompts != null) queuedPrompts.resetInFlight();
        if (appServerService != null) appServerService.unregisterListener(appServerListener);
        if (appServerBound || appServerBinding) {
            try {
                unbindService(appServerConnection);
            } catch (Exception ignored) {
            }
        }
        appServerBound = false;
        appServerBinding = false;
        appServerService = null;
        serverReady = false;
        threadReady = false;
        threadListLoading = false;
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadControlSettings();
        long revision = currentConfigRevision();
        if (isServerActive()
            && serverConfigRevision != Long.MIN_VALUE
            && revision != serverConfigRevision) {
            restartServerForConfiguration();
        } else {
            prepareRuntime();
        }
    }

    private void bindViews() {
        drawer = findViewById(R.id.codex_chat_drawer);
        messageScroll = findViewById(R.id.codex_message_scroll);
        messageList = findViewById(R.id.codex_message_list);
        emptyState = findViewById(R.id.codex_empty_state);
        promptInput = findViewById(R.id.codex_prompt_input);
        sendButton = findViewById(R.id.codex_send_button);
        stopButton = findViewById(R.id.codex_stop_button);
        runStatus = findViewById(R.id.codex_run_status);
        activityIndicator = findViewById(R.id.codex_activity_indicator);
        addFileButton = findViewById(R.id.codex_add_file_button);
        permissionButton = findViewById(R.id.codex_permission_button);
        modeButton = findViewById(R.id.codex_mode_button);
        modelButton = findViewById(R.id.codex_model_button);
        filesButton = findViewById(R.id.codex_files_button);
        attachmentScroll = findViewById(R.id.codex_attachment_scroll);
        attachmentContainer = findViewById(R.id.codex_attachment_container);
        taskList = findViewById(R.id.codex_task_list);
        taskSearchInput = findViewById(R.id.codex_task_search_input);
        messageScroll.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                || event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                userReviewingHistory = true;
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                userReviewingHistory = !isMessageScrollNearBottom();
            }
            return false;
        });
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != STORAGE_PERMISSION_REQUEST) return;
        File file = pendingDownloadFile;
        pendingDownloadFile = null;
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().remove(PENDING_DOWNLOAD_KEY).apply();
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED && file != null) {
            saveGeneratedFileToDownloads(file);
        } else {
            Toast.makeText(this, "保存到下载目录需要存储权限", Toast.LENGTH_LONG).show();
        }
    }

    private void bindActions() {
        findViewById(R.id.codex_menu_button).setOnClickListener(v -> drawer.openDrawer(GravityCompat.START));
        findViewById(R.id.codex_config_button).setOnClickListener(v -> startActivity(new Intent(this, CodexConfigActivity.class)));
        findViewById(R.id.codex_settings_button).setOnClickListener(v -> startActivity(new Intent(this, CodexConfigActivity.class)));
        filesButton.setOnClickListener(v -> showWorkspaceFilesDialog());
        findViewById(R.id.codex_new_task_button).setOnClickListener(v -> newTask());
        taskSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                threadSearchQuery = text == null ? "" : text.toString().trim();
                activityHandler.removeCallbacks(taskSearchRequest);
                activityHandler.postDelayed(taskSearchRequest, 320);
            }
        });
        addFileButton.setOnClickListener(v -> openFilePicker());
        permissionButton.setOnClickListener(v -> showPermissionPicker());
        modeButton.setOnClickListener(v -> showCollaborationModePicker());
        modelButton.setOnClickListener(v -> showModelSettings());
        stopButton.setOnClickListener(v -> interruptTurn());
        sendButton.setOnClickListener(v -> {
            if (running) steerPrompt();
            else sendPrompt();
        });
    }

    private void disableLegacyFileReceivers() {
        String[] classNames = {
            getPackageName() + ".app.api.file.FileShareReceiverActivity",
            getPackageName() + ".app.api.file.FileViewReceiverActivity"
        };
        for (String className : classNames) {
            try {
                getPackageManager().setComponentEnabledSetting(
                    new ComponentName(getPackageName(), className),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
            } catch (Exception ignored) {
            }
        }
    }

    private void loadControlSettings() {
        SharedPreferences controls = getSharedPreferences(CONTROL_PREFS, MODE_PRIVATE);
        String configuredModel = getSharedPreferences(API_PREFS, MODE_PRIVATE).getString("model", "");
        loadCachedModelCatalog();
        selectedModel = controls.getString("selected_model", configuredModel == null ? "" : configuredModel);
        reasoningEffort = controls.getString("reasoning_effort", "high");
        permissionMode = controls.getString("permission_mode", "full-ask");
        collaborationMode = controls.getString("collaboration_mode", "default");
        if (!"plan".equals(collaborationMode)) collaborationMode = "default";
        if (!selectedModel.isEmpty() && !modelOptions.contains(selectedModel)) modelOptions.add(selectedModel);
        updateControlLabels();
    }

    private void loadCachedModelCatalog() {
        SharedPreferences apiPreferences = getSharedPreferences(API_PREFS, MODE_PRIVATE);
        String serialized = apiPreferences.getString("model_catalog", "");
        if (serialized == null || serialized.trim().isEmpty()) return;
        String cachedBaseUrl = apiPreferences.getString("model_catalog_base_url", "");
        String currentBaseUrl = ApiEndpoint.normalize(apiPreferences.getString("base_url", ""));
        if (cachedBaseUrl.isEmpty() || !cachedBaseUrl.equals(currentBaseUrl)) return;
        try {
            ModelCatalogParser.ModelCatalog catalog = ModelCatalogParser.parse(serialized);
            for (ModelCatalogParser.ModelDescriptor descriptor : catalog.getModels()) {
                String id = descriptor.getId();
                if (!modelOptions.contains(id)) modelOptions.add(id);
                modelEffortOptions.put(id, new ArrayList<>(descriptor.getReasoningEfforts()));
                String defaultEffort = descriptor.getDefaultReasoningEffort();
                if (defaultEffort != null && !defaultEffort.isEmpty()) {
                    modelDefaultEfforts.put(id, defaultEffort);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void updateControlLabels() {
        if (permissionButton != null) permissionButton.setText(permissionLabel(permissionMode));
        if (modeButton != null) modeButton.setText("plan".equals(collaborationMode) ? "规划" : "执行");
        if (modelButton != null) {
            String modelLabel = selectedModel.isEmpty() ? "模型" : shortModelName(selectedModel);
            modelButton.setText(modelLabel + " · " + compactEffortLabel(reasoningEffort));
        }
    }

    private String shortModelName(String model) {
        if (model.length() <= 15) return model;
        return model.substring(0, 12) + "…";
    }

    private String effortLabel(String effort) {
        if ("none".equals(effort)) return "关闭";
        if ("minimal".equals(effort)) return "最低";
        if ("low".equals(effort)) return "低";
        if ("medium".equals(effort)) return "中";
        if ("high".equals(effort)) return "高";
        if ("xhigh".equals(effort)) return "极高";
        if ("max".equals(effort)) return "Max（更强）";
        if ("ultra".equals(effort)) return "Ultra（最强）";
        return effort == null || effort.isEmpty() ? "默认" : effort;
    }

    private String compactEffortLabel(String effort) {
        if ("max".equals(effort)) return "Max";
        if ("ultra".equals(effort)) return "Ultra";
        return effortLabel(effort);
    }

    private String permissionLabel(String mode) {
        if ("read-only".equals(mode)) return "只读";
        if ("workspace".equals(mode)) return "工作区";
        if ("full-auto".equals(mode)) return "自动执行";
        return "完全访问";
    }

    private void saveControlSettings() {
        getSharedPreferences(CONTROL_PREFS, MODE_PRIVATE).edit()
            .putString("selected_model", selectedModel)
            .putString("reasoning_effort", reasoningEffort)
            .putString("permission_mode", permissionMode)
            .putString("collaboration_mode", collaborationMode)
            .apply();
        updateControlLabels();
    }

    private void showPermissionPicker() {
        String[] labels = {
            "只读 · 操作需确认",
            "工作区写入 · 操作需确认",
            "完全访问 · 操作需确认",
            "完全访问 · 自动执行"
        };
        String[] values = {"read-only", "workspace", "full-ask", "full-auto"};
        int selectedIndex = 2;
        for (int index = 0; index < values.length; index++) {
            if (values[index].equals(permissionMode)) selectedIndex = index;
        }
        new AlertDialog.Builder(this)
            .setTitle("权限等级")
            .setSingleChoiceItems(labels, selectedIndex, (dialog, which) -> {
                permissionMode = values[which];
                saveControlSettings();
                dialog.dismiss();
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showCollaborationModePicker() {
        String[] labels = {
            "执行模式 · 直接完成任务",
            "规划模式 · 可在执行前主动提问"
        };
        String[] values = {"default", "plan"};
        int selectedIndex = "plan".equals(collaborationMode) ? 1 : 0;
        new AlertDialog.Builder(this)
            .setTitle("工作模式")
            .setSingleChoiceItems(labels, selectedIndex, (dialog, which) -> {
                collaborationMode = values[which];
                saveControlSettings();
                dialog.dismiss();
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showModelSettings() {
        String[] options = {
            "模型：" + (selectedModel.isEmpty() ? "未选择" : selectedModel),
            "推理强度：" + effortLabel(reasoningEffort)
        };
        new AlertDialog.Builder(this)
            .setTitle("模型与推理")
            .setItems(options, (dialog, which) -> {
                if (which == 0) showModelPicker();
                else showEffortPicker();
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private void showModelPicker() {
        List<String> choices = new ArrayList<>(modelOptions);
        String configuredModel = getSharedPreferences(API_PREFS, MODE_PRIVATE).getString("model", "");
        if (configuredModel != null && !configuredModel.isEmpty() && !choices.contains(configuredModel)) choices.add(configuredModel);
        if (!selectedModel.isEmpty() && !choices.contains(selectedModel)) choices.add(selectedModel);
        choices.add("手动输入模型 ID…");
        new AlertDialog.Builder(this)
            .setTitle("选择模型")
            .setItems(choices.toArray(new String[0]), (dialog, which) -> {
                if (which == choices.size() - 1) showManualModelInput();
                else {
                    selectedModel = choices.get(which);
                    ensureReasoningEffortForSelectedModel();
                    saveControlSettings();
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showManualModelInput() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(selectedModel);
        input.setHint("模型 ID");
        input.setPadding(dp(20), dp(12), dp(20), dp(12));
        new AlertDialog.Builder(this)
            .setTitle("输入模型 ID")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", (dialog, which) -> {
                String value = input.getText().toString().trim();
                if (!value.isEmpty()) {
                    selectedModel = value;
                    if (!modelOptions.contains(value)) modelOptions.add(value);
                    saveControlSettings();
                }
            })
            .show();
    }

    private void showEffortPicker() {
        List<String> values = availableEffortsForSelectedModel();
        String[] labels = new String[values.size()];
        int selectedIndex = 0;
        for (int index = 0; index < values.size(); index++) {
            labels[index] = effortLabel(values.get(index));
            if (values.get(index).equals(reasoningEffort)) selectedIndex = index;
        }
        List<String> availableValues = values;
        new AlertDialog.Builder(this)
            .setTitle("推理强度")
            .setSingleChoiceItems(labels, selectedIndex, (dialog, which) -> {
                reasoningEffort = availableValues.get(which);
                saveControlSettings();
                dialog.dismiss();
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private List<String> availableEffortsForSelectedModel() {
        List<String> supported = modelEffortOptions.get(selectedModel);
        List<String> values = supported == null ? new ArrayList<>() : new ArrayList<>(supported);
        if (values.isEmpty()) {
            values.add("low");
            values.add("medium");
            values.add("high");
            values.add("xhigh");
        }
        if (selectedModel.toLowerCase(Locale.ROOT).startsWith("gpt-5.6")) {
            if (!values.contains("max")) values.add("max");
            if (!values.contains("ultra")) values.add("ultra");
        }
        String[] canonicalOrder = {"none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"};
        List<String> ordered = new ArrayList<>();
        for (String effort : canonicalOrder) if (values.contains(effort)) ordered.add(effort);
        for (String effort : values) if (!ordered.contains(effort)) ordered.add(effort);
        return ordered;
    }


    private void ensureReasoningEffortForSelectedModel() {
        List<String> supported = modelEffortOptions.get(selectedModel);
        if (selectedModel.toLowerCase(Locale.ROOT).startsWith("gpt-5.6")
            && ("max".equals(reasoningEffort) || "ultra".equals(reasoningEffort))) return;
        if (supported == null || supported.isEmpty() || supported.contains(reasoningEffort)) return;
        String defaultEffort = modelDefaultEfforts.get(selectedModel);
        reasoningEffort = defaultEffort != null && supported.contains(defaultEffort) ? defaultEffort : supported.get(0);
    }

    private void openFilePicker() {
        if (attachmentsLoading) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, PICK_FILES_REQUEST);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_FILES_REQUEST || resultCode != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            for (int index = 0; index < clipData.getItemCount(); index++) {
                if (selectedAttachments.size() + uris.size() >= MAX_ATTACHMENTS) break;
                uris.add(clipData.getItemAt(index).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        attachmentsLoading = true;
        addFileButton.setEnabled(false);
        addFileButton.setAlpha(0.45f);
        setStatus("正在导入附件…");
        new Thread(() -> importAttachments(uris), "codex-attachment-import").start();
    }

    private void importAttachments(List<Uri> uris) {
        List<Attachment> imported = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Uri uri : uris) {
            if (uri == null) continue;
            try {
                imported.add(copyAttachment(uri));
            } catch (Exception error) {
                failures.add(safeMessage(error));
            }
        }
        runOnUiThread(() -> {
            attachmentsLoading = false;
            selectedAttachments.addAll(imported);
            persistDraftAttachments();
            if (closing) return;
            addFileButton.setEnabled(true);
            addFileButton.setAlpha(1f);
            renderAttachmentChips();
            setStatus(running ? "PalmForge 正在工作…" : "就绪");
            if (!failures.isEmpty()) {
                Toast.makeText(this, "有 " + failures.size() + " 个文件导入失败：" + failures.get(0), Toast.LENGTH_LONG).show();
            }
        });
    }

    private Attachment copyAttachment(Uri uri) throws Exception {
        try {
            String displayName = queryDisplayName(uri);
            String safeName = sanitizeFileName(displayName);
            File directory = new File(WORKSPACE, ".palmforge/attachments");
            if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("无法创建附件目录");
            File destination = new File(directory, System.nanoTime() + "-" + safeName);
            try {
                try (InputStream input = getContentResolver().openInputStream(uri);
                     FileOutputStream output = new FileOutputStream(destination)) {
                    if (input == null) throw new IllegalStateException("无法读取文件");
                    byte[] buffer = new byte[65536];
                    long total = 0L;
                    int count;
                    while ((count = input.read(buffer)) >= 0) {
                        total += count;
                        if (total > MAX_ATTACHMENT_BYTES) throw new IllegalStateException("单个附件不能超过 64 MB");
                        output.write(buffer, 0, count);
                    }
                }
            } catch (Exception error) {
                destination.delete();
                throw error;
            }
            String mimeType = getContentResolver().getType(uri);
            return new Attachment(displayName, destination.getAbsolutePath(),
                mimeType != null && mimeType.startsWith("image/"));
        } catch (Exception error) {
            throw error;
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String value = cursor.getString(index);
                    if (value != null && !value.trim().isEmpty()) return value;
                }
            }
        } catch (Exception ignored) {
        }
        String segment = uri.getLastPathSegment();
        return segment == null || segment.isEmpty() ? "attachment" : segment;
    }

    private String sanitizeFileName(String name) {
        String value = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return value.isEmpty() ? "attachment" : value;
    }

    private void renderAttachmentChips() {
        attachmentContainer.removeAllViews();
        for (int index = 0; index < selectedAttachments.size(); index++) {
            Attachment attachment = selectedAttachments.get(index);
            TextView chip = new TextView(this);
            chip.setText((attachment.image ? "图片 " : "文件 ") + attachment.name + "  ×");
            chip.setTextColor(Color.rgb(62, 62, 58));
            chip.setTextSize(12);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(11), dp(6), dp(11), dp(6));
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.rgb(237, 236, 231));
            background.setStroke(dp(1), Color.rgb(216, 215, 209));
            background.setCornerRadius(dp(15));
            chip.setBackground(background);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, 0, dp(7), 0);
            chip.setLayoutParams(params);
            final int attachmentIndex = index;
            chip.setOnClickListener(view -> {
                Attachment removed = selectedAttachments.remove(attachmentIndex);
                new File(removed.path).delete();
                persistDraftAttachments();
                renderAttachmentChips();
            });
            attachmentContainer.addView(chip);
        }
        attachmentScroll.setVisibility(selectedAttachments.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private List<Attachment> consumeSelectedAttachments() {
        List<Attachment> attachments = new ArrayList<>(selectedAttachments);
        selectedAttachments.clear();
        persistDraftAttachments();
        renderAttachmentChips();
        return attachments;
    }

    private void persistDraftAttachments() {
        JSONArray encoded = new JSONArray();
        for (Attachment attachment : selectedAttachments) {
            try {
                JSONObject value = new JSONObject();
                value.put("name", attachment.name);
                value.put("path", attachment.path);
                value.put("image", attachment.image);
                encoded.put(value);
            } catch (Exception ignored) {
            }
        }
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit()
            .putString(DRAFT_ATTACHMENTS_KEY, encoded.toString()).apply();
    }

    private void restoreDraftAttachments() {
        String raw = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE)
            .getString(DRAFT_ATTACHMENTS_KEY, "[]");
        try {
            JSONArray encoded = new JSONArray(raw);
            for (int index = 0; index < encoded.length() && selectedAttachments.size() < MAX_ATTACHMENTS; index++) {
                JSONObject value = encoded.optJSONObject(index);
                if (value == null) continue;
                File file = validDraftAttachment(value.optString("path", ""));
                if (file == null) continue;
                if (isQueuedAttachment(file)) continue;
                boolean duplicate = false;
                for (Attachment existing : selectedAttachments) {
                    if (existing.path.equals(file.getAbsolutePath())) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) selectedAttachments.add(new Attachment(
                    value.optString("name", file.getName()),
                    file.getAbsolutePath(),
                    value.optBoolean("image", false)));
            }
        } catch (Exception ignored) {
        }
        persistDraftAttachments();
    }

    private File validDraftAttachment(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            File attachmentRoot = new File(WORKSPACE, ".palmforge/attachments").getCanonicalFile();
            File candidate = new File(path).getCanonicalFile();
            return candidate.isFile() && isInsideWorkspacePath(
                attachmentRoot.getPath(), candidate.getPath()) ? candidate : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void restorePendingDownload() {
        SharedPreferences preferences = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE);
        String path = preferences.getString(PENDING_DOWNLOAD_KEY, "");
        if (path == null || path.isEmpty()) return;
        try {
            pendingDownloadFile = requireWorkspaceFile(new File(path));
        } catch (Exception ignored) {
            preferences.edit().remove(PENDING_DOWNLOAD_KEY).apply();
        }
    }

    private JSONArray buildUserInput(String prompt, List<Attachment> attachments) throws Exception {
        JSONArray input = new JSONArray();
        JSONObject text = new JSONObject();
        text.put("type", "text");
        StringBuilder textValue = new StringBuilder(prompt);
        if (!attachments.isEmpty()) {
            textValue.append("\n\n已添加文件：");
            for (Attachment attachment : attachments) textValue.append("\n- ").append(attachment.path);
        }
        text.put("text", textValue.toString());
        text.put("text_elements", new JSONArray());
        input.put(text);
        for (Attachment attachment : attachments) {
            JSONObject item = new JSONObject();
            if (attachment.image) {
                item.put("type", "localImage");
                item.put("path", attachment.path);
            } else {
                item.put("type", "mention");
                item.put("name", attachment.name);
                item.put("path", attachment.path);
            }
            input.put(item);
        }
        return input;
    }

    private boolean hasApiConfig() {
        SharedPreferences preferences = getSharedPreferences(API_PREFS, MODE_PRIVATE);
        String model = preferences.getString("model", "");
        if (model == null || model.trim().isEmpty()
            || !ApiEndpoint.isAllowed(
                ApiEndpoint.normalize(preferences.getString("base_url", "")),
                preferences.getBoolean("allow_insecure_http", false))) return false;
        int authMode = preferences.getInt("auth_mode", ApiCredentialProxy.AUTH_BEARER);
        if (authMode == ApiCredentialProxy.AUTH_NONE) return true;
        if (authMode == ApiCredentialProxy.AUTH_CUSTOM_HEADER
            && !ApiEndpoint.isSafeCredentialHeaderName(
                preferences.getString("header_name", "x-api-key"))) return false;
        return (authMode == ApiCredentialProxy.AUTH_BEARER
            || authMode == ApiCredentialProxy.AUTH_CUSTOM_HEADER)
            && ApiKeyStore.hasUsableCredential(this);
    }

    private boolean hasDeveloperTools() {
        File binDirectory = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH);
        return new File(binDirectory, "python").isFile()
            && new File(binDirectory, "git").isFile()
            && new File(binDirectory, "rg").isFile();
    }

    private synchronized void prepareRuntime() {
        if (!bootstrapReady || closing || isServerActive() || serverStarting || toolsInstalling) return;
        if (hasDeveloperTools()) {
            continueRuntimeStartup();
            return;
        }
        if (!TOOL_INSTALL_RUNNING.compareAndSet(false, true)) {
            toolsInstalling = true;
            setStatus("正在等待开发工具安装完成…");
            activityHandler.removeCallbacks(toolInstallWatcher);
            activityHandler.postDelayed(toolInstallWatcher, 2000L);
            return;
        }
        toolsInstalling = true;
        setStatus("正在安装 Python、Git 和搜索工具…");
        addSystemCard("首次使用正在自动安装 Python、Git 和 ripgrep。此过程只需执行一次，请保持网络连接。", false);
        new Thread(() -> {
            File logFile = new File(getCacheDir(), "codex-developer-tools.log");
            boolean success = false;
            String failureDetail = "";
            try {
                ProcessBuilder builder = new ProcessBuilder(
                    TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash",
                    "--noprofile", "--norc", "-c",
                    "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install --reinstall -y python git ripgrep");
                builder.directory(new File(WORKSPACE));
                configureTermuxEnvironment(builder);
                builder.redirectErrorStream(true);
                builder.redirectOutput(logFile);
                Process process = builder.start();
                success = process.waitFor() == 0 && hasDeveloperTools();
                if (!success) failureDetail = readLogTail(logFile);
            } catch (Exception error) {
                failureDetail = safeMessage(error);
            }
            TOOL_INSTALL_RUNNING.set(false);
            toolsInstalling = false;
            final boolean toolsReady = success;
            final String detail = failureDetail;
            runOnUiThread(() -> {
                if (closing) return;
                if (toolsReady) {
                    addSystemCard("开发工具已就绪：Python、Git、pip 和 ripgrep 可由 Agent 直接调用。", false);
                } else {
                    String message = "开发工具自动安装失败。PalmForge 对话仍可使用，保持网络连接后重新打开应用会自动重试。";
                    if (!detail.isEmpty()) message += "\n\n" + detail;
                    addSystemCard(message, true);
                }
                continueRuntimeStartup();
            });
        }, "codex-developer-tools").start();
    }

    private void continueRuntimeStartup() {
        if (closing) return;
        if (hasApiConfig()) {
            startServer();
        } else {
            setStatus(hasDeveloperTools() ? "开发工具已就绪，请配置 API" : "请先配置 API");
            if (!configNoticeShown) {
                configNoticeShown = true;
                addSystemCard("PalmForge 已安装完成。点击右上角“API 配置”，填写服务地址、模型和密钥后即可直接对话。", false);
            }
        }
    }

    private void configureTermuxEnvironment(ProcessBuilder builder) {
        Map<String, String> environment = builder.environment();
        environment.clear();
        environment.putAll(new TermuxShellEnvironment().getEnvironment(getApplicationContext(), false));
        environment.remove("LD_PRELOAD");
        environment.remove("LD_LIBRARY_PATH");
    }

    private long currentConfigRevision() {
        return getSharedPreferences(API_PREFS, MODE_PRIVATE).getLong("config_revision", 0L);
    }

    private void restartServerForConfiguration() {
        if (closing) return;
        serverReady = false;
        serverStarting = true;
        threadReady = false;
        threadStartInFlight = false;
        currentTurnId = null;
        pendingInterrupt = false;
        syncIntentQueue.clear();
        clearCurrentPendingSteer();
        advanceThreadSelectionEpoch();
        attachedServerGeneration = -1;
        synchronized (REQUEST_LEDGER) {
            requestLedger.invalidateGeneration();
            requestLedgerGeneration = -1;
        }
        threadId = null;
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().remove("thread_id").apply();
        runOnUiThread(() -> {
            setRunning(false);
            clearConversationView(true);
            updateTaskList();
            setStatus("正在应用新的 API 配置…");
        });
        startServer();
    }

    private String readLogTail(File file) {
        if (!file.isFile()) return "";
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line).append('\n');
                if (text.length() > 5000) text.delete(0, text.length() - 3000);
            }
        } catch (Exception ignored) {
        }
        return text.toString().trim();
    }

    private boolean isServerActive() {
        CodexAppServerService service = appServerService;
        return service != null && service.isRunningOrStarting();
    }

    private void bindAppServerService() {
        if (appServerBound || appServerBinding || closing) return;
        Intent intent = new Intent(this, CodexAppServerService.class);
        appServerBinding = bindService(intent, appServerConnection, Context.BIND_AUTO_CREATE);
    }

    private synchronized void startServer() {
        if (closing) return;
        long revision = currentConfigRevision();
        if (appServerService != null && appServerService.isReady()
            && appServerService.getActiveConfigRevision() == revision) {
            serverStarting = false;
            return;
        }
        serverStarting = true;
        serverConfigRevision = revision;
        setStatus("正在启动 PalmForge…");
        try {
            Intent serviceIntent = new Intent(this, CodexAppServerService.class);
            ContextCompat.startForegroundService(this, serviceIntent);
            bindAppServerService();
            if (appServerService != null) appServerService.startOrRestart(revision);
        } catch (Exception error) {
            serverStarting = false;
            setStatus("启动失败");
            addSystemCard("无法启动 PalmForge：" + safeMessage(error), true);
        }
    }

    private void handleServerStateChanged(int state, int generation, long configRevision, String detail) {
        runOnUiThread(() -> {
            if (closing || !appServerBound || appServerService == null) return;
            serverConfigRevision = configRevision;
            if (state == CodexAppServerService.STATE_READY) {
                boolean generationChanged = attachedServerGeneration != generation;
                boolean needsAttach = generationChanged || !serverReady;
                serverReady = true;
                serverStarting = false;
                if (!needsAttach) return;
                dismissActiveApproval();
                attachedServerGeneration = generation;
                threadReady = false;
                boolean ledgerGenerationChanged = attachRequestLedgerGeneration(generation);
                threadStartInFlight = requestLedger.hasAction("thread/start", generation);
                boolean threadResumeInFlight = requestLedger.hasAction(
                    "thread/resume", generation, threadSelectionEpoch);
                if (ledgerGenerationChanged) {
                    syncIntentQueue.clear();
                    if (queuedPrompts != null) queuedPrompts.resetInFlight();
                }
                if (threadId == null || threadId.isEmpty()) {
                    threadId = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).getString("thread_id", null);
                }
                setStatus("正在恢复任务…");
                requestModelList();
                requestThreadList();
                if (threadId == null || threadId.isEmpty()) {
                    if (!threadStartInFlight) startThread();
                } else if (!threadResumeInFlight) {
                    resumeThread();
                }
                return;
            }
            serverReady = false;
            if (queuedPrompts != null) queuedPrompts.resetInFlight();
            dismissActiveApproval();
            serverStarting = state == CodexAppServerService.STATE_STARTING
                || state == CodexAppServerService.STATE_RECONNECTING;
            threadReady = false;
            threadStartInFlight = false;
            if (state == CodexAppServerService.STATE_FAILED || state == CodexAppServerService.STATE_STOPPED) {
                setRunning(false);
            }
            setStatus(detail == null || detail.isEmpty() ? "本地 Agent 正在连接…" : detail);
        });
    }

    private void handleServerMessage(JSONObject message, int sourceGeneration) throws Exception {
        if (message.has("method")) {
            String method = message.optString("method");
            if (message.has("id")) {
                handleServerRequest(message, method, sourceGeneration);
            } else {
                handleNotification(method, message.optJSONObject("params"));
            }
            return;
        }
        if (message.has("id")) handleResponse(message);
    }

    private void handleResponse(JSONObject message) throws Exception {
        int id = message.optInt("id", -1);
        RequestLedger.TakeResult takeResult = requestLedger.take(
            id, attachedServerGeneration, threadSelectionEpoch);
        if (!takeResult.isAccepted()) return;
        String action = takeResult.getRequest().getAction();
        if (action.startsWith("thread/list") && id != latestThreadListRequestId) return;
        if ("model/list".equals(action) && id != latestModelListRequestId) return;
        if (message.has("error")) {
            String rawError = message.toString();
            String text = friendlyErrorText(rawError);
            if (action != null && action.startsWith("thread/resume-sync")) {
                SyncIntentQueue.Intent failedIntent = syncIntentQueue.getActiveIntent();
                SyncIntentQueue.Intent nextIntent = syncIntentQueue.fail();
                if (failedIntent == SyncIntentQueue.Intent.STEER) restoreCurrentPendingSteerToComposer();
                if (failedIntent == SyncIntentQueue.Intent.INTERRUPT) pendingInterrupt = false;
                runOnUiThread(() -> {
                    setStatus("任务状态待确认");
                    addSystemCard("任务状态同步失败：" + text, true);
                });
                if (nextIntent != null) activityHandler.post(() -> sendStateSyncRequest(nextIntent));
                return;
            }
            if ("thread/resume".equals(action)) {
                threadReady = false;
                String lower = rawError.toLowerCase(Locale.ROOT);
                if (lower.contains("not found") || lower.contains("does not exist")) {
                    threadId = null;
                    getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().remove("thread_id").apply();
                    runOnUiThread(() -> setStatus("历史任务不存在，正在创建新任务…"));
                    startThread();
                } else {
                    runOnUiThread(() -> {
                        setStatus("历史任务载入失败");
                        addSystemCard("历史任务载入失败：" + text, true);
                    });
                }
                return;
            }
            if ("thread/start".equals(action)) threadStartInFlight = false;
            if (action.startsWith("thread/list")) {
                threadListLoading = false;
                runOnUiThread(this::updateTaskList);
                return;
            }
            if ("model/list".equals(action) || "thread/unsubscribe".equals(action)) return;
            if (action.startsWith("thread/name/set|") || action.startsWith("thread/archive|")
                || action.startsWith("thread/unarchive|") || action.startsWith("thread/fork|")) {
                runOnUiThread(() -> addSystemCard("任务操作失败：" + text, true));
                return;
            }
            if ("turn/steer".equals(action)) {
                if (isTurnStateError(rawError)) {
                    synchronizeThreadState("steer");
                    return;
                }
                restoreCurrentPendingSteerToComposer();
                runOnUiThread(() -> {
                    setStatus("追加引导失败");
                    addSystemCard("追加引导失败：" + text, true);
                });
                return;
            }
            if ("turn/interrupt".equals(action)) {
                if (isTurnStateError(rawError)) {
                    pendingInterrupt = true;
                    synchronizeThreadState("interrupt");
                    return;
                }
                pendingInterrupt = false;
                runOnUiThread(() -> {
                    setStatus("停止失败，任务仍在运行");
                    addSystemCard("停止失败：" + text, true);
                });
                return;
            }
            if ("thread/start".equals(action)) {
                runOnUiThread(() -> {
                    setStatus("创建任务失败");
                    addSystemCard("创建任务失败：" + text, true);
                });
                return;
            }
            if (!isTurnStartAction(action)) return;
            releaseQueuedPrompt(turnStartMessageId(action));
            currentTurnId = null;
            pendingInterrupt = false;
            clearPendingOutputSnapshot(threadId);
            runOnUiThread(() -> {
                setRunning(false);
                setStatus("请求失败");
                addSystemCard(text, true);
            });
            return;
        }
        JSONObject result = message.optJSONObject("result");
        if (action != null && action.startsWith("thread/resume-sync")) {
            SyncIntentQueue.Intent completedIntent = syncIntentQueue.getActiveIntent();
            SyncIntentQueue.Intent nextIntent = syncIntentQueue.complete();
            JSONObject thread = result == null ? null : result.optJSONObject("thread");
            reconcileQueuedPromptsFromHistory(thread);
            boolean active = applyThreadRuntimeState(thread, false);
            if (!active) queuedPrompts.resetInFlight();
            if (completedIntent == SyncIntentQueue.Intent.STEER) {
                PendingSteer steer = currentPendingSteer();
                if (active && steer != null && !steer.recoveryAttempted) {
                    steer.recoveryAttempted = true;
                    runOnUiThread(() -> setStatus("任务状态已同步，正在重新追加引导…"));
                    sendSteerRequest(steer);
                } else {
                    restoreCurrentPendingSteerToComposer();
                    runOnUiThread(() -> setStatus("任务状态已同步，请再次发送"));
                }
            } else if (completedIntent == SyncIntentQueue.Intent.INTERRUPT) {
                if (active) sendPendingInterruptIfReady();
                else {
                    pendingInterrupt = false;
                    runOnUiThread(() -> setStatus("任务已停止"));
                }
            }
            if (nextIntent != null) activityHandler.post(() -> sendStateSyncRequest(nextIntent));
            else if (!active && completedIntent == SyncIntentQueue.Intent.STATUS) {
                activityHandler.post(this::flushQueuedPrompt);
            }
            return;
        }
        if ("thread/start".equals(action) || "thread/resume".equals(action)) {
            if ("thread/start".equals(action)) threadStartInFlight = false;
            JSONObject thread = result == null ? null : result.optJSONObject("thread");
            if (thread != null) {
                saveThreadId(thread.optString("id", threadId));
                if ("thread/resume".equals(action)) {
                    reconcileQueuedPromptsFromHistory(thread);
                    List<DurablePromptQueue.Entry> pendingPrompts =
                        queuedPrompts.snapshot(threadId, threadSelectionEpoch);
                    runOnUiThread(() -> {
                        renderThreadHistory(thread);
                        for (DurablePromptQueue.Entry pending : pendingPrompts) {
                            renderPendingPrompt(pending);
                        }
                        if (!running && !syncIntentQueue.isInFlight()) flushQueuedPrompt();
                    });
                }
            }
            threadReady = true;
            runOnUiThread(() -> {
                if ("thread/start".equals(action)) {
                    renderQueuedPromptsForCurrentThread();
                    setStatus("就绪");
                }
                updateTaskList();
            });
            if ("thread/start".equals(action)) flushQueuedPrompt();
            if (appServerService != null) appServerService.replayPendingInteractionForThread(threadId);
            requestThreadList();
        } else if (action.startsWith("thread/list")) {
            handleThreadList(result, action.endsWith("|more"));
        } else if ("model/list".equals(action)) {
            handleModelList(result);
        } else if (action.startsWith("thread/name/set|")) {
            requestThreadList();
        } else if (action.startsWith("thread/archive|")) {
            handleThreadArchived(action.substring("thread/archive|".length()));
        } else if (action.startsWith("thread/unarchive|")) {
            handleThreadUnarchived(action.substring("thread/unarchive|".length()));
        } else if (action.startsWith("thread/fork|")) {
            handleThreadForked(result);
        } else if (isTurnStartAction(action)) {
            acknowledgeQueuedPrompt(turnStartMessageId(action));
            JSONObject turn = result == null ? null : result.optJSONObject("turn");
            if (turn != null) currentTurnId = turn.optString("id", currentTurnId);
            sendPendingInterruptIfReady();
        } else if ("turn/steer".equals(action)) {
            clearCurrentPendingSteer();
            runOnUiThread(() -> setStatus("已追加引导，PalmForge 正在工作…"));
        } else if ("turn/interrupt".equals(action)) {
            runOnUiThread(() -> setStatus("正在停止…"));
        }
    }

    private void handleNotification(String method, JSONObject params) {
        if (params == null) params = new JSONObject();
        if ("serverRequest/resolved".equals(method)) {
            String resolvedKey = serverRequestKey(attachedServerGeneration, params.opt("requestId"));
            deferredInteractionRequestKeys.remove(resolvedKey);
            if (resolvedKey.equals(activeApprovalRequestKey)) runOnUiThread(this::dismissActiveApproval);
            runOnUiThread(this::updateTaskList);
            return;
        }
        String notificationThreadId = params.optString("threadId", "");
        if (!notificationThreadId.isEmpty() && threadId != null && !notificationThreadId.equals(threadId)) {
            if ("turn/completed".equals(method)) {
                JSONObject completedTurn = params.optJSONObject("turn");
                clearPendingSteer(notificationThreadId,
                    completedTurn == null ? "" : completedTurn.optString("id", ""));
            }
            if ("turn/started".equals(method) || "turn/completed".equals(method)) requestThreadList();
            return;
        }
        if ("thread/started".equals(method)) {
            JSONObject thread = params.optJSONObject("thread");
            if (!threadStartInFlight) {
                requestThreadList();
                return;
            }
            threadStartInFlight = false;
            if (thread != null) saveThreadId(thread.optString("id", threadId));
            threadReady = true;
            renderQueuedPromptsForCurrentThread();
            flushQueuedPrompt();
            if (appServerService != null) appServerService.replayPendingInteractionForThread(threadId);
            return;
        }
        if ("thread/name/updated".equals(method) || "thread/archived".equals(method)
            || "thread/unarchived".equals(method)) {
            requestThreadList();
            return;
        }
        if ("turn/started".equals(method)) {
            JSONObject turn = params.optJSONObject("turn");
            if (turn != null) currentTurnId = turn.optString("id", currentTurnId);
            transportErrorShown = false;
            sendPendingInterruptIfReady();
            runOnUiThread(() -> {
                setRunning(true);
                setStatus("PalmForge 正在工作…");
            });
            return;
        }
        if ("item/agentMessage/delta".equals(method)) {
            String itemId = params.optString("itemId", "agent-current");
            String delta = params.optString("delta", "");
            runOnUiThread(() -> appendAgentDelta(itemId, delta));
            return;
        }
        if ("item/started".equals(method) || "item/completed".equals(method)) {
            JSONObject item = params.optJSONObject("item");
            boolean completed = "item/completed".equals(method);
            if (item != null) runOnUiThread(() -> renderItem(item, completed));
            return;
        }
        if ("turn/completed".equals(method)) {
            JSONObject turn = params.optJSONObject("turn");
            String completedTurnId = turn == null ? "" : turn.optString("id", "");
            if (currentTurnId != null && !completedTurnId.isEmpty() && !currentTurnId.equals(completedTurnId)) return;
            String status = turn == null ? "completed" : turn.optString("status", "completed");
            String finishedTurnId = completedTurnId.isEmpty() ? currentTurnId : completedTurnId;
            String finishedThreadId = threadId;
            currentTurnId = null;
            pendingInterrupt = false;
            clearPendingSteer(finishedThreadId, finishedTurnId);
            showGeneratedFilesForTurn(finishedThreadId, finishedTurnId);
            runOnUiThread(() -> {
                setRunning(false);
                setStatus("interrupted".equalsIgnoreCase(status) ? "已停止" : "就绪");
                flushQueuedPrompt();
            });
            requestThreadList();
            return;
        }
        if ("error".equals(method)) {
            String rawError = params.toString();
            AppServerEventClassifier.Classification classification = AppServerEventClassifier.classify(rawError);
            if (classification.willRetry()) {
                String progress = classification.getRetryAttempt() > 0 && classification.getRetryLimit() > 0
                    ? " " + classification.getRetryAttempt() + "/" + classification.getRetryLimit()
                    : "";
                runOnUiThread(() -> setStatus(classification.hasCategory(AppServerEventClassifier.Category.AUTH)
                    ? "API 鉴权失败，正在自动重试" + progress + "…"
                    : "API 流式连接中断，正在自动重试" + progress + "…"));
                return;
            }
            boolean authError = classification.hasCategory(AppServerEventClassifier.Category.AUTH);
            boolean transportError = classification.hasCategory(AppServerEventClassifier.Category.TRANSPORT);
            boolean turnMismatch = classification.hasCategory(AppServerEventClassifier.Category.TURN_STATE);
            if (turnMismatch) {
                synchronizeThreadState(currentPendingSteer() == null ? "status" : "steer");
                return;
            }
            if (authError || transportError || turnMismatch) {
                pendingInterrupt = false;
                restoreCurrentPendingSteerToComposer();
                runOnUiThread(() -> {
                    if (authError) setStatus("API 鉴权失败，正在确认任务状态…");
                    else setStatus("API 连接中断，正在确认任务状态…");
                    if (!transportErrorShown) {
                        transportErrorShown = true;
                        addSystemCard(friendlyErrorText(rawError), true);
                    }
                });
                if (threadId != null && !threadId.isEmpty()) synchronizeThreadState("status");
                else runOnUiThread(() -> setRunning(false));
                return;
            }
            String text = friendlyErrorText(rawError);
            runOnUiThread(() -> {
                setStatus(running ? "发生错误，正在确认任务状态…" : "发生错误");
                addSystemCard(text, true);
            });
            if (running && threadId != null && !threadId.isEmpty()) synchronizeThreadState("status");
        }
    }

    private boolean isAuthError(String text) {
        return AppServerEventClassifier.classify(text)
            .hasCategory(AppServerEventClassifier.Category.AUTH);
    }

    private boolean isTransportError(String text) {
        return AppServerEventClassifier.classify(text)
            .hasCategory(AppServerEventClassifier.Category.TRANSPORT);
    }

    private boolean isTurnStateError(String text) {
        return AppServerEventClassifier.classify(text)
            .hasCategory(AppServerEventClassifier.Category.TURN_STATE);
    }

    private String friendlyErrorText(String rawError) {
        if (isAuthError(rawError)) {
            return "API 鉴权失败：密钥没有发送或已经失效。请打开“API 配置”，选择 Bearer Token 后重新保存。";
        }
        if (isTurnStateError(rawError)) {
            return "任务状态不同步，已自动清理旧状态。请再次发送刚才的内容。";
        }
        if (isTransportError(rawError)) {
            return "API 流式连接中断，自动重试仍未恢复。请检查 VPN 或网络后再次发送。";
        }
        String message = AppServerEventClassifier.extractErrorMessage(rawError);
        if (message.isEmpty() || message.startsWith("{")
            || "The request failed without a safe error message.".equals(message)) {
            return "PalmForge 请求失败，请检查 API 配置、模型名称和网络连接。";
        }
        return message;
    }

    private void handleServerRequest(JSONObject message, String method, int requestGeneration) {
        Object requestId = message.opt("id");
        JSONObject params = message.optJSONObject("params");
        String requestKey = serverRequestKey(requestGeneration, requestId);
        String requestThreadId = params == null ? "" : params.optString("threadId", "");
        if (requestThreadId.isEmpty() && appServerService != null) {
            requestThreadId = appServerService.getPendingInteractionThreadId(requestKey);
            if (requestThreadId == null) requestThreadId = "";
        }
        if (!requestThreadId.isEmpty() && threadId != null && !requestThreadId.equals(threadId)) {
            if (deferredInteractionRequestKeys.add(requestKey)) {
                runOnUiThread(() -> {
                    updateTaskList();
                    Toast.makeText(this,
                        "另一个任务正在等待你的操作，请在任务列表中切换",
                        Toast.LENGTH_LONG).show();
                });
            }
            requestThreadList();
            return;
        }
        deferredInteractionRequestKeys.remove(requestKey);
        if (requestKey.equals(activeApprovalRequestKey)
            && activeApprovalDialog != null && activeApprovalDialog.isShowing()) return;
        if (activeApprovalDialog != null && activeApprovalDialog.isShowing()) return;
        if ("item/tool/requestUserInput".equals(method)) {
            showUserInputDialog(requestId, params, requestGeneration, requestKey);
        } else if ("item/permissions/requestApproval".equals(method)) {
            String detail = approvalDetail(params);
            runOnUiThread(() -> showApprovalDialog(new AlertDialog.Builder(this)
                .setTitle("PalmForge 请求额外权限")
                .setMessage(detail)
                .setNegativeButton("拒绝", (dialog, which) -> sendPermissionsApprovalResponse(
                    requestId, params, false, requestGeneration, requestKey))
                .setPositiveButton("允许本轮", (dialog, which) -> sendPermissionsApprovalResponse(
                    requestId, params, true, requestGeneration, requestKey))
                .setCancelable(false), requestKey));
        } else if ("item/commandExecution/requestApproval".equals(method)
            || "item/fileChange/requestApproval".equals(method)
            || "applyPatchApproval".equals(method)
            || "execCommandApproval".equals(method)) {
            String detail = approvalDetail(params);
            runOnUiThread(() -> showApprovalDialog(new AlertDialog.Builder(this)
                .setTitle("PalmForge 请求授权")
                .setMessage(detail)
                .setNegativeButton("拒绝", (dialog, which) -> sendApprovalResponse(
                    requestId, "decline", requestGeneration, requestKey))
                .setPositiveButton("允许", (dialog, which) -> sendApprovalResponse(
                    requestId, "accept", requestGeneration, requestKey))
                .setCancelable(false), requestKey));
        } else {
            sendErrorResponse(requestId, -32601, "Unsupported request: " + method);
        }
    }

    private String serverRequestKey(int requestGeneration, Object requestId) {
        return ServerInteractionCodec.requestKey(requestGeneration, requestId);
    }

    private void showUserInputDialog(
        Object requestId,
        JSONObject params,
        int requestGeneration,
        String requestKey
    ) {
        if (!isValidUserInputRequest(params)) {
            sendErrorResponse(requestId, -32602, "Invalid requestUserInput params");
            return;
        }
        JSONArray questions = params.optJSONArray("questions");
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(8), dp(18), dp(8));
        List<UserInputField> fields = new ArrayList<>();
        for (int index = 0; index < questions.length(); index++) {
            JSONObject question = questions.optJSONObject(index);
            String questionId = question.optString("id", "");
            String headerText = question.optString("header", "").trim();
            String questionText = question.optString("question", "").trim();

            if (!headerText.isEmpty()) {
                TextView header = new TextView(this);
                header.setText(headerText);
                header.setTextColor(Color.rgb(100, 100, 94));
                header.setTextSize(12);
                header.setTypeface(Typeface.DEFAULT_BOLD);
                header.setPadding(0, index == 0 ? 0 : dp(14), 0, dp(3));
                content.addView(header);
            }
            TextView prompt = new TextView(this);
            prompt.setText(questionText);
            prompt.setTextColor(Color.rgb(35, 35, 32));
            prompt.setTextSize(15);
            prompt.setPadding(0, 0, 0, dp(8));
            content.addView(prompt);

            JSONArray options = question.optJSONArray("options");
            RadioGroup optionGroup = null;
            Map<Integer, String> optionValues = new HashMap<>();
            int otherOptionId = View.NO_ID;
            EditText freeText = null;
            if (options != null && options.length() > 0) {
                optionGroup = new RadioGroup(this);
                optionGroup.setOrientation(RadioGroup.VERTICAL);
                for (int optionIndex = 0; optionIndex < options.length(); optionIndex++) {
                    JSONObject option = options.optJSONObject(optionIndex);
                    String label = option == null ? "" : option.optString("label", "").trim();
                    String description = option == null ? "" : option.optString("description", "").trim();
                    RadioButton button = new RadioButton(this);
                    int buttonId = View.generateViewId();
                    button.setId(buttonId);
                    button.setText(description.isEmpty() ? label : label + "\n" + description);
                    button.setTextColor(Color.rgb(48, 48, 44));
                    button.setTextSize(14);
                    button.setPadding(0, dp(3), 0, dp(3));
                    optionValues.put(buttonId, label);
                    optionGroup.addView(button);
                }
                if (question.optBoolean("isOther", false)) {
                    RadioButton other = new RadioButton(this);
                    otherOptionId = View.generateViewId();
                    other.setId(otherOptionId);
                    other.setText("其他");
                    other.setTextColor(Color.rgb(48, 48, 44));
                    other.setTextSize(14);
                    optionGroup.addView(other);
                    freeText = createUserInputTextField(question.optBoolean("isSecret", false), "输入其他答案");
                    freeText.setEnabled(false);
                    freeText.setAlpha(0.55f);
                    EditText otherText = freeText;
                    int selectedOtherId = otherOptionId;
                    optionGroup.setOnCheckedChangeListener((group, checkedId) -> {
                        boolean enabled = checkedId == selectedOtherId;
                        otherText.setEnabled(enabled);
                        otherText.setAlpha(enabled ? 1f : 0.55f);
                    });
                }
                content.addView(optionGroup);
                if (freeText != null) content.addView(freeText);
            } else {
                freeText = createUserInputTextField(question.optBoolean("isSecret", false), "输入答案");
                content.addView(freeText);
            }
            fields.add(new UserInputField(
                questionId, optionGroup, optionValues, otherOptionId, freeText));
        }
        scroll.addView(content);

        if (!appServerBound || !canShowDialogs()) return;
        dismissActiveApproval();
        activeApprovalRequestKey = requestKey;
        activeApprovalDialog = new AlertDialog.Builder(this)
            .setTitle("PalmForge 需要你的回答")
            .setView(scroll)
            .setNegativeButton("跳过", null)
            .setPositiveButton("提交", null)
            .setCancelable(false)
            .create();
        activeApprovalDialog.setOnShowListener(dialog -> {
            activeApprovalDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view ->
                sendUserInputResponse(requestId, new JSONObject(), requestGeneration, requestKey));
            activeApprovalDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                JSONObject answers = collectUserInputAnswers(fields);
                if (answers != null) sendUserInputResponse(requestId, answers, requestGeneration, requestKey);
            });
        });
        activeApprovalDialog.show();
    }

    private boolean isValidUserInputRequest(JSONObject params) {
        if (params == null || params.optString("threadId", "").isEmpty()
            || params.optString("turnId", "").isEmpty() || params.optString("itemId", "").isEmpty()) return false;
        JSONArray questions = params.optJSONArray("questions");
        if (questions == null || questions.length() == 0 || questions.length() > 3) return false;
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < questions.length(); index++) {
            JSONObject question = questions.optJSONObject(index);
            if (question == null) return false;
            String id = question.optString("id", "").trim();
            String text = question.optString("question", "").trim();
            if (id.isEmpty() || text.isEmpty() || !ids.add(id)) return false;
            JSONArray options = question.optJSONArray("options");
            if (options != null && options.length() > 10) return false;
            if (options != null) {
                for (int optionIndex = 0; optionIndex < options.length(); optionIndex++) {
                    JSONObject option = options.optJSONObject(optionIndex);
                    if (option == null || option.optString("label", "").trim().isEmpty()) return false;
                }
            }
        }
        return true;
    }

    private EditText createUserInputTextField(boolean secret, String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setTextColor(Color.rgb(40, 40, 37));
        input.setHintTextColor(Color.rgb(135, 135, 128));
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setPadding(dp(12), dp(9), dp(12), dp(9));
        input.setBackgroundResource(R.drawable.codex_chat_composer);
        input.setInputType(InputType.TYPE_CLASS_TEXT
            | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_NORMAL));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(5), 0, dp(5));
        input.setLayoutParams(params);
        return input;
    }

    private JSONObject collectUserInputAnswers(List<UserInputField> fields) {
        JSONObject answers = new JSONObject();
        try {
            for (UserInputField field : fields) {
                String value;
                if (field.optionGroup != null) {
                    int checkedId = field.optionGroup.getCheckedRadioButtonId();
                    if (checkedId == View.NO_ID) {
                        Toast.makeText(this, "请回答所有问题", Toast.LENGTH_SHORT).show();
                        return null;
                    }
                    if (checkedId == field.otherOptionId) {
                        value = field.freeText == null ? "" : field.freeText.getText().toString().trim();
                    } else {
                        value = field.optionValues.get(checkedId);
                    }
                } else {
                    value = field.freeText == null ? "" : field.freeText.getText().toString().trim();
                }
                if (value == null || value.isEmpty()) {
                    Toast.makeText(this, "请填写完整答案", Toast.LENGTH_SHORT).show();
                    return null;
                }
                JSONArray values = new JSONArray();
                values.put(value);
                JSONObject answer = new JSONObject();
                answer.put("answers", values);
                answers.put(field.questionId, answer);
            }
            return answers;
        } catch (Exception error) {
            Toast.makeText(this, "无法整理回答：" + safeMessage(error), Toast.LENGTH_LONG).show();
            return null;
        }
    }

    private void sendUserInputResponse(
        Object requestId,
        JSONObject answers,
        int requestGeneration,
        String requestKey
    ) {
        if (requestGeneration != attachedServerGeneration
            || requestKey == null || !requestKey.equals(activeApprovalRequestKey)) {
            Toast.makeText(this, "这条交互请求已经失效", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject response = ServerInteractionCodec.userInputResponse(requestId, answers);
            sendJson(response);
            dismissActiveApproval();
        } catch (Exception error) {
            Toast.makeText(this, "发送回答失败：" + safeMessage(error), Toast.LENGTH_LONG).show();
        }
    }

    private String approvalDetail(JSONObject params) {
        if (params == null) return "Agent 请求执行受保护操作。";
        String command = params.optString("command", "");
        String cwd = params.optString("cwd", "");
        String reason = params.optString("reason", "");
        if (!command.isEmpty()) return "是否允许执行：\n\n" + command + (cwd.isEmpty() ? "" : "\n\n目录：" + cwd);
        if (!reason.isEmpty()) return reason + (cwd.isEmpty() ? "" : "\n\n目录：" + cwd);
        return "是否允许 Agent 执行此操作？\n\n" + params.toString();
    }

    private void showApprovalDialog(AlertDialog.Builder builder, String requestKey) {
        if (!appServerBound || !canShowDialogs()) return;
        dismissActiveApproval();
        activeApprovalRequestKey = requestKey;
        activeApprovalDialog = builder.create();
        activeApprovalDialog.show();
    }

    private void dismissActiveApproval() {
        if (activeApprovalDialog != null) activeApprovalDialog.dismiss();
        activeApprovalDialog = null;
        activeApprovalRequestKey = null;
    }

    private boolean consumeApprovalRequest(int requestGeneration, String requestKey) {
        if (requestGeneration != attachedServerGeneration
            || requestKey == null || !requestKey.equals(activeApprovalRequestKey)) {
            Toast.makeText(this, "这条交互请求已经失效", Toast.LENGTH_SHORT).show();
            return false;
        }
        dismissActiveApproval();
        return true;
    }

    private void sendApprovalResponse(Object id, String decision, int requestGeneration, String requestKey) {
        if (!consumeApprovalRequest(requestGeneration, requestKey)) return;
        try {
            JSONObject response = new JSONObject();
            response.put("id", id);
            JSONObject result = new JSONObject();
            result.put("decision", decision);
            response.put("result", result);
            sendJson(response);
        } catch (Exception error) {
            addSystemCard("发送审批结果失败：" + safeMessage(error), true);
        }
    }

    private void sendPermissionsApprovalResponse(
        Object id, JSONObject params, boolean allow, int requestGeneration, String requestKey
    ) {
        if (!consumeApprovalRequest(requestGeneration, requestKey)) return;
        try {
            JSONObject response = new JSONObject();
            response.put("id", id);
            JSONObject result = new JSONObject();
            JSONObject granted = new JSONObject();
            JSONObject requested = params == null ? null : params.optJSONObject("permissions");
            if (allow && requested != null) {
                JSONObject network = requested.optJSONObject("network");
                JSONObject fileSystem = requested.optJSONObject("fileSystem");
                if (network != null) granted.put("network", network);
                if (fileSystem != null) granted.put("fileSystem", fileSystem);
            }
            result.put("permissions", granted);
            result.put("scope", "turn");
            response.put("result", result);
            sendJson(response);
        } catch (Exception error) {
            addSystemCard("发送权限结果失败：" + safeMessage(error), true);
        }
    }

    private void sendErrorResponse(Object id, int code, String text) {
        try {
            JSONObject response = new JSONObject();
            response.put("id", id);
            JSONObject error = new JSONObject();
            error.put("code", code);
            error.put("message", text);
            response.put("error", error);
            sendJson(response);
        } catch (Exception ignored) {
        }
    }

    private void requestModelList() {
        try {
            JSONObject params = new JSONObject();
            params.put("limit", 100);
            params.put("includeHidden", false);
            sendRequest("model/list", params, "model/list");
        } catch (Exception ignored) {
        }
    }

    private void requestThreadList() {
        threadListCursor = null;
        requestThreadListPage(null, false);
    }

    private void requestMoreThreads() {
        if (threadListCursor == null || threadListCursor.isEmpty()) return;
        requestThreadListPage(threadListCursor, true);
    }

    private void requestThreadListPage(String cursor, boolean append) {
        if (!serverReady || threadListLoading) return;
        threadListLoading = true;
        runOnUiThread(this::updateTaskList);
        try {
            JSONObject params = new JSONObject();
            params.put("limit", append ? 100 : 50);
            params.put("sortKey", "updated_at");
            params.put("sortDirection", "desc");
            params.put("cwd", WORKSPACE);
            params.put("archived", showingArchivedThreads);
            if (!threadSearchQuery.isEmpty()) params.put("searchTerm", threadSearchQuery);
            if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
            String mode = showingArchivedThreads ? "archived" : "active";
            sendRequest("thread/list", params, "thread/list|" + mode + (append ? "|more" : "|refresh"));
        } catch (Exception ignored) {
            threadListLoading = false;
            runOnUiThread(this::updateTaskList);
        }
    }

    private void handleThreadList(JSONObject result, boolean append) {
        threadListLoading = false;
        JSONArray data = result == null ? null : result.optJSONArray("data");
        if (data == null) data = new JSONArray();
        threadListCursor = result == null || result.isNull("nextCursor")
            ? null : result.optString("nextCursor", null);
        if (!append) {
            knownThreads = data;
        } else {
            JSONArray merged = new JSONArray();
            Set<String> ids = new HashSet<>();
            for (int index = 0; index < knownThreads.length(); index++) {
                JSONObject thread = knownThreads.optJSONObject(index);
                if (thread == null) continue;
                merged.put(thread);
                ids.add(thread.optString("id", ""));
            }
            for (int index = 0; index < data.length(); index++) {
                JSONObject thread = data.optJSONObject(index);
                if (thread == null) continue;
                String id = thread.optString("id", "");
                if (id.isEmpty() || ids.add(id)) merged.put(thread);
            }
            knownThreads = merged;
        }
        runOnUiThread(this::updateTaskList);
    }

    private void selectThread(String selectedThreadId) {
        if (selectedThreadId == null || selectedThreadId.isEmpty() || selectedThreadId.equals(threadId)) {
            drawer.closeDrawer(GravityCompat.START);
            return;
        }
        if (threadStartInFlight) {
            Toast.makeText(this, "正在创建新任务，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean previousThreadRunning = running;
        if (!previousThreadRunning) unsubscribeThread(threadId);
        clearCurrentPendingSteer();
        setRunning(false);
        advanceThreadSelectionEpoch();
        threadStartInFlight = false;
        threadId = selectedThreadId;
        threadReady = false;
        currentTurnId = null;
        pendingInterrupt = false;
        syncIntentQueue.clear();
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().putString("thread_id", threadId).apply();
        clearConversationView(true);
        updateTaskList();
        drawer.closeDrawer(GravityCompat.START);
        setStatus("正在载入历史任务…");
        resumeThread();
    }

    private void showThreadActions(JSONObject thread) {
        if (thread == null) return;
        String id = thread.optString("id", "");
        if (id.isEmpty()) return;
        String title = threadDisplayTitle(thread);
        String currentTitle = title;
        String[] actions = showingArchivedThreads
            ? new String[]{"恢复任务"}
            : new String[]{"重命名", "创建分支", "归档"};
        new AlertDialog.Builder(this)
            .setTitle(currentTitle)
            .setItems(actions, (dialog, which) -> {
                if (showingArchivedThreads) {
                    unarchiveThread(id);
                    return;
                }
                if (which == 0) showRenameThreadDialog(id, currentTitle);
                else if (which == 1) forkThread(id);
                else archiveThread(id);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showRenameThreadDialog(String id, String currentTitle) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText("未命名任务".equals(currentTitle) ? "" : currentTitle);
        input.setSelection(input.getText().length());
        int padding = dp(20);
        LinearLayout container = new LinearLayout(this);
        container.setPadding(padding, dp(4), padding, 0);
        container.addView(input, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
            .setTitle("重命名任务")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", (dialog, which) -> renameThread(id, input.getText().toString().trim()))
            .show();
    }

    private void renameThread(String id, String name) {
        if (name.isEmpty()) {
            Toast.makeText(this, "任务名称不能为空", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", id);
            params.put("name", name);
            sendRequest("thread/name/set", params, "thread/name/set|" + id);
            setStatus("正在重命名任务…");
        } catch (Exception error) {
            addSystemCard("重命名失败：" + friendlyErrorText(safeMessage(error)), true);
        }
    }

    private void archiveThread(String id) {
        if (id.equals(threadId) && running) {
            Toast.makeText(this, "请先停止当前任务，再归档", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", id);
            sendRequest("thread/archive", params, "thread/archive|" + id);
            setStatus("正在归档任务…");
        } catch (Exception error) {
            addSystemCard("归档失败：" + friendlyErrorText(safeMessage(error)), true);
        }
    }

    private void unarchiveThread(String id) {
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", id);
            sendRequest("thread/unarchive", params, "thread/unarchive|" + id);
            setStatus("正在恢复任务…");
        } catch (Exception error) {
            addSystemCard("恢复任务失败：" + friendlyErrorText(safeMessage(error)), true);
        }
    }

    private void forkThread(String id) {
        if (running) {
            Toast.makeText(this, "请先停止当前任务，再创建分支", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", id);
            applyThreadOverrides(params);
            sendRequest("thread/fork", params, "thread/fork|" + id);
            setStatus("正在创建任务分支…");
        } catch (Exception error) {
            addSystemCard("创建分支失败：" + friendlyErrorText(safeMessage(error)), true);
        }
    }

    private void handleThreadArchived(String archivedThreadId) {
        if (archivedThreadId.equals(threadId)) {
            clearCurrentPendingSteer();
            advanceThreadSelectionEpoch();
            threadId = null;
            threadReady = false;
            currentTurnId = null;
            pendingInterrupt = false;
            getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().remove("thread_id").apply();
            runOnUiThread(() -> {
                clearConversationView(true);
                setStatus("任务已归档，正在创建新任务…");
            });
            startThread();
        }
        requestThreadList();
    }

    private void handleThreadUnarchived(String restoredThreadId) {
        showingArchivedThreads = false;
        knownThreads = new JSONArray();
        threadListCursor = null;
        requestThreadList();
        runOnUiThread(() -> selectThread(restoredThreadId));
    }

    private void handleThreadForked(JSONObject result) {
        JSONObject forkedThread = result == null ? null : result.optJSONObject("thread");
        if (forkedThread == null) {
            runOnUiThread(() -> addSystemCard("创建分支失败：后端没有返回新任务。", true));
            return;
        }
        String forkedThreadId = forkedThread.optString("id", "");
        if (forkedThreadId.isEmpty()) return;
        unsubscribeThread(threadId);
        clearCurrentPendingSteer();
        advanceThreadSelectionEpoch();
        threadId = forkedThreadId;
        threadReady = true;
        currentTurnId = null;
        pendingInterrupt = false;
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().putString("thread_id", threadId).apply();
        runOnUiThread(() -> {
            renderThreadHistory(forkedThread);
            drawer.closeDrawer(GravityCompat.START);
            setStatus("已创建任务分支");
        });
        requestThreadList();
    }

    private void renderThreadHistory(JSONObject thread) {
        JSONArray turns = thread == null ? null : thread.optJSONArray("turns");
        clearConversationView(false);
        if (turns == null || turns.length() == 0) {
            showEmptyState();
            applyThreadRuntimeState(thread, true);
            return;
        }
        String latestFinishedTurnId = null;
        restoringHistory = true;
        try {
            for (int turnIndex = 0; turnIndex < turns.length(); turnIndex++) {
                JSONObject turn = turns.optJSONObject(turnIndex);
                if (turn == null) continue;
                resetOperationGroup();
                JSONArray items = turn.optJSONArray("items");
                boolean turnCompleted = !"inProgress".equals(turn.optString("status", ""));
                if (items != null) {
                    for (int itemIndex = 0; itemIndex < items.length(); itemIndex++) {
                        JSONObject item = items.optJSONObject(itemIndex);
                        if (item != null) renderItem(item, turnCompleted || isItemCompleted(item));
                    }
                }
                String historyTurnId = turn.optString("id", "");
                if (turnCompleted && !historyTurnId.isEmpty()) latestFinishedTurnId = historyTurnId;
                renderRecordedGeneratedFiles(threadId, historyTurnId);
            }
        } finally {
            restoringHistory = false;
        }
        resetOperationGroup();
        boolean active = applyThreadRuntimeState(thread, true);
        if (!active && latestFinishedTurnId != null && hasPendingOutputSnapshot(threadId)) {
            showGeneratedFilesForTurn(threadId, latestFinishedTurnId);
        }
        scrollToBottom();
    }

    private boolean applyThreadRuntimeState(JSONObject thread, boolean allowResync) {
        JSONObject status = thread == null ? null : thread.optJSONObject("status");
        boolean active = status != null && "active".equals(status.optString("type", ""));
        JSONArray turns = thread == null ? null : thread.optJSONArray("turns");
        String inProgressTurnId = null;
        if (turns != null) {
            for (int turnIndex = turns.length() - 1; turnIndex >= 0; turnIndex--) {
                JSONObject turn = turns.optJSONObject(turnIndex);
                if (turn == null || !"inProgress".equals(turn.optString("status", ""))) continue;
                inProgressTurnId = turn.optString("id", null);
                break;
            }
        }
        if (active && inProgressTurnId != null && !inProgressTurnId.isEmpty()) {
            currentTurnId = inProgressTurnId;
            runOnUiThread(() -> {
                setRunning(true);
                setStatus("已恢复运行中的任务");
            });
            return true;
        }
        currentTurnId = null;
        boolean needsSync = active || inProgressTurnId != null;
        runOnUiThread(() -> {
            setRunning(false);
            setStatus(needsSync ? "正在同步任务状态…" : "就绪");
        });
        if (allowResync && needsSync) {
            activityHandler.postDelayed(() -> synchronizeThreadState("status"), 700);
        }
        return false;
    }

    private void synchronizeThreadState(String purpose) {
        if (threadId == null || threadId.isEmpty()) return;
        SyncIntentQueue.Intent requestedIntent = syncIntentFromPurpose(purpose);
        SyncIntentQueue.Intent startedIntent = syncIntentQueue.enqueue(requestedIntent);
        if (startedIntent != null) sendStateSyncRequest(startedIntent);
    }

    private void sendStateSyncRequest(SyncIntentQueue.Intent intent) {
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", threadId);
            applyThreadOverrides(params);
            sendRequest("thread/resume", params, "thread/resume-sync");
            setStatus("正在同步任务状态…");
        } catch (Exception error) {
            SyncIntentQueue.Intent failedIntent = syncIntentQueue.getActiveIntent();
            SyncIntentQueue.Intent nextIntent = syncIntentQueue.fail();
            if (failedIntent == SyncIntentQueue.Intent.STEER) restoreCurrentPendingSteerToComposer();
            if (failedIntent == SyncIntentQueue.Intent.INTERRUPT) pendingInterrupt = false;
            runOnUiThread(() -> addSystemCard("任务状态同步失败：" + friendlyErrorText(safeMessage(error)), true));
            if (nextIntent != null) activityHandler.post(() -> sendStateSyncRequest(nextIntent));
        }
    }

    private SyncIntentQueue.Intent syncIntentFromPurpose(String purpose) {
        if ("interrupt".equals(purpose)) return SyncIntentQueue.Intent.INTERRUPT;
        if ("steer".equals(purpose)) return SyncIntentQueue.Intent.STEER;
        return SyncIntentQueue.Intent.STATUS;
    }

    private void clearConversationView(boolean showEmpty) {
        agentItems.clear();
        toolItems.clear();
        toolCardStates.clear();
        announcedOutputPaths.clear();
        displayedPendingPromptIds.clear();
        userReviewingHistory = false;
        resetOperationGroup();
        messageList.removeAllViews();
        if (showEmpty) showEmptyState();
    }

    private void showEmptyState() {
        if (emptyState.getParent() != null) ((android.view.ViewGroup) emptyState.getParent()).removeView(emptyState);
        messageList.addView(emptyState);
        emptyState.setVisibility(View.VISIBLE);
    }

    private void resetOperationGroup() {
        operationTitles.clear();
        operationDetails.clear();
        operationCard = null;
        operationCardState = null;
    }

    private void handleModelList(JSONObject result) {
        if (result == null) return;
        JSONArray data = result.optJSONArray("data");
        if (data == null) return;
        for (int index = 0; index < data.length(); index++) {
            JSONObject model = data.optJSONObject(index);
            if (model == null || model.optBoolean("hidden", false)) continue;
            String id = model.optString("model", model.optString("id", ""));
            if (id.isEmpty()) continue;
            if (!modelOptions.contains(id)) modelOptions.add(id);
            List<String> efforts = new ArrayList<>();
            JSONArray supported = model.optJSONArray("supportedReasoningEfforts");
            if (supported != null) {
                for (int effortIndex = 0; effortIndex < supported.length(); effortIndex++) {
                    JSONObject option = supported.optJSONObject(effortIndex);
                    String effort = option == null ? "" : option.optString("reasoningEffort", "");
                    if (!effort.isEmpty() && !efforts.contains(effort)) efforts.add(effort);
                }
            }
            modelEffortOptions.put(id, efforts);
            String defaultEffort = model.optString("defaultReasoningEffort", "");
            if (!defaultEffort.isEmpty()) modelDefaultEfforts.put(id, defaultEffort);
            if (selectedModel.isEmpty() && model.optBoolean("isDefault", false)) selectedModel = id;
        }
        ensureReasoningEffortForSelectedModel();
        runOnUiThread(this::updateControlLabels);
    }

    private String approvalPolicy() {
        return "full-auto".equals(permissionMode) ? "never" : "on-request";
    }

    private String sandboxMode() {
        if ("read-only".equals(permissionMode)) return "read-only";
        if ("workspace".equals(permissionMode)) return "workspace-write";
        return "danger-full-access";
    }

    private JSONObject sandboxPolicy() throws Exception {
        JSONObject policy = new JSONObject();
        if ("read-only".equals(permissionMode)) {
            policy.put("type", "readOnly");
            policy.put("networkAccess", true);
        } else if ("workspace".equals(permissionMode)) {
            policy.put("type", "workspaceWrite");
            JSONArray roots = new JSONArray();
            roots.put(WORKSPACE);
            policy.put("writableRoots", roots);
            policy.put("networkAccess", true);
            policy.put("excludeTmpdirEnvVar", false);
            policy.put("excludeSlashTmp", false);
        } else {
            policy.put("type", "dangerFullAccess");
        }
        return policy;
    }

    private void applyThreadOverrides(JSONObject params) throws Exception {
        params.put("cwd", WORKSPACE);
        params.put("approvalPolicy", approvalPolicy());
        params.put("sandbox", sandboxMode());
        if (!selectedModel.isEmpty()) params.put("model", selectedModel);
    }

    private void applyTurnOverrides(JSONObject params) throws Exception {
        params.put("approvalPolicy", approvalPolicy());
        params.put("sandboxPolicy", sandboxPolicy());
        if (!selectedModel.isEmpty()) params.put("model", selectedModel);
        if (!reasoningEffort.isEmpty()) params.put("effort", reasoningEffort);
        if (!selectedModel.isEmpty()) {
            JSONObject collaboration = new JSONObject();
            collaboration.put("mode", collaborationMode);
            JSONObject settings = new JSONObject();
            settings.put("model", selectedModel);
            settings.put("reasoning_effort", reasoningEffort.isEmpty() ? JSONObject.NULL : reasoningEffort);
            settings.put("developer_instructions", JSONObject.NULL);
            collaboration.put("settings", settings);
            params.put("collaborationMode", collaboration);
        }
    }

    private void startThread() {
        if (threadStartInFlight || closing) return;
        threadStartInFlight = true;
        threadReady = false;
        try {
            JSONObject params = new JSONObject();
            applyThreadOverrides(params);
            sendRequest("thread/start", params, "thread/start");
        } catch (Exception error) {
            threadStartInFlight = false;
            runOnUiThread(() -> addSystemCard("创建任务失败：" + safeMessage(error), true));
        }
    }

    private void resumeThread() {
        threadReady = false;
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", threadId);
            applyThreadOverrides(params);
            sendRequest("thread/resume", params, "thread/resume");
        } catch (Exception error) {
            threadId = null;
            startThread();
        }
    }

    private void sendPrompt() {
        if (attachmentsLoading) {
            Toast.makeText(this, "附件仍在导入，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        String prompt = promptInput.getText().toString().trim();
        if (prompt.isEmpty() && selectedAttachments.isEmpty()) return;
        if (prompt.isEmpty()) prompt = "请查看并处理已添加的文件。";
        if (!hasApiConfig()) {
            Toast.makeText(this, "请先完成 API 配置", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, CodexConfigActivity.class));
            return;
        }
        userReviewingHistory = false;
        List<Attachment> attachments = new ArrayList<>(selectedAttachments);
        DurablePromptQueue.Entry pendingPrompt;
        try {
            pendingPrompt = queuedPrompts.enqueue(
                threadId, threadSelectionEpoch, prompt, pendingAttachmentMetadata(attachments));
        } catch (Exception error) {
            addSystemCard("\u65e0\u6cd5\u4fdd\u5b58\u5f85\u53d1\u9001\u6d88\u606f\uff1a" + safeMessage(error), true);
            return;
        }
        selectedAttachments.clear();
        persistDraftAttachments();
        renderAttachmentChips();
        addUserMessage(messageDisplayText(prompt, attachments, false));
        displayedPendingPromptIds.add(pendingPrompt.getClientUserMessageId());
        promptInput.setText("");
        hideKeyboard();
        if (!isServerActive()) {
            startServer();
            return;
        }
        if (!serverReady || !threadReady || threadId == null || threadId.isEmpty()) {
            setStatus("正在创建任务…");
            return;
        }
        flushQueuedPrompt();
    }

    private void flushQueuedPrompt() {
        if (!serverReady || !threadReady || threadId == null || threadId.isEmpty()) return;
        String targetThreadId = threadId;
        long targetSelectionEpoch = threadSelectionEpoch;
        if (!bindQueuedSelection(targetSelectionEpoch, targetThreadId)) return;
        synchronized (TURN_PREPARATIONS) {
            if (!TURN_PREPARATIONS.add(targetThreadId)) return;
        }
        List<DurablePromptQueue.Entry> pendingPrompts =
            queuedPrompts.snapshot(targetThreadId, targetSelectionEpoch);
        if (pendingPrompts.isEmpty()) {
            synchronized (TURN_PREPARATIONS) {
                TURN_PREPARATIONS.remove(targetThreadId);
            }
            return;
        }
        String firstPendingId = pendingPrompts.get(0).getClientUserMessageId();
        if (requestLedger.hasActionPrefix("turn/start|" + firstPendingId,
            attachedServerGeneration, targetSelectionEpoch)) {
            synchronized (TURN_PREPARATIONS) {
                TURN_PREPARATIONS.remove(targetThreadId);
            }
            return;
        }
        DurablePromptQueue.Entry pendingPrompt =
            queuedPrompts.beginSubmission(targetThreadId, targetSelectionEpoch);
        if (pendingPrompt == null) {
            synchronized (TURN_PREPARATIONS) {
                TURN_PREPARATIONS.remove(targetThreadId);
            }
            return;
        }
        String prompt = pendingPrompt.getPrompt();
        List<Attachment> attachments = restorePendingAttachments(pendingPrompt);
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", targetThreadId);
            params.put("clientUserMessageId", pendingPrompt.getClientUserMessageId());
            params.put("input", buildUserInput(prompt, attachments));
            applyTurnOverrides(params);
            resetOperationGroup();
            currentTurnId = null;
            pendingInterrupt = false;
            transportErrorShown = false;
            CodexAppServerService service = appServerService;
            int requestGeneration = attachedServerGeneration;
            long requestSelectionEpoch = targetSelectionEpoch;
            setRunning(true);
            setStatus("正在检查工作区…");
            WORKSPACE_EXECUTOR.execute(() -> {
                try {
                    Map<String, FileStamp> snapshot = snapshotWorkspaceOutputs();
                    if (targetThreadId.equals(threadId)) turnFileSnapshot = new HashMap<>(snapshot);
                    persistPendingOutputSnapshot(targetThreadId, snapshot);
                    sendRequest(service, requestGeneration, requestSelectionEpoch,
                        "turn/start", params,
                        "turn/start|" + pendingPrompt.getClientUserMessageId());
                    runOnUiThread(() -> {
                        if (!closing && targetThreadId.equals(threadId)) setStatus("PalmForge 正在思考…");
                    });
                } catch (Exception error) {
                    clearPendingOutputSnapshot(targetThreadId);
                    releaseQueuedPrompt(pendingPrompt.getClientUserMessageId());
                    runOnUiThread(() -> {
                        if (!closing && targetThreadId.equals(threadId)) {
                            setRunning(false);
                            addSystemCard("发送失败：" + safeMessage(error), true);
                        }
                    });
                } finally {
                    synchronized (TURN_PREPARATIONS) {
                        TURN_PREPARATIONS.remove(targetThreadId);
                    }
                }
            });
        } catch (Exception error) {
            synchronized (TURN_PREPARATIONS) {
                TURN_PREPARATIONS.remove(targetThreadId);
            }
            clearPendingOutputSnapshot(targetThreadId);
            releaseQueuedPrompt(pendingPrompt.getClientUserMessageId());
            runOnUiThread(() -> {
                setRunning(false);
                addSystemCard("发送失败：" + safeMessage(error), true);
            });
        }
    }

    private void steerPrompt() {
        if (attachmentsLoading) {
            Toast.makeText(this, "附件仍在导入，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        String prompt = promptInput.getText().toString().trim();
        if (prompt.isEmpty() && selectedAttachments.isEmpty()) {
            Toast.makeText(this, "输入要追加的引导，或点击方形按钮停止", Toast.LENGTH_SHORT).show();
            return;
        }
        if (currentTurnId == null || threadId == null) {
            Toast.makeText(this, "当前任务尚未准备好接收引导", Toast.LENGTH_SHORT).show();
            return;
        }
        if (prompt.isEmpty()) prompt = "请结合我刚添加的文件继续。";
        List<Attachment> attachments = consumeSelectedAttachments();
        addUserMessage(messageDisplayText(prompt, attachments, true));
        promptInput.setText("");
        hideKeyboard();
        PendingSteer steer = new PendingSteer(
            threadId, currentTurnId, threadSelectionEpoch, prompt, attachments);
        synchronized (CodexChatActivity.class) {
            pendingSteer = steer;
        }
        sendSteerRequest(steer);
    }

    private void sendSteerRequest(PendingSteer steer) {
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", steer.threadId);
            params.put("expectedTurnId", steer.turnId);
            params.put("clientUserMessageId", "android-steer-" + System.currentTimeMillis());
            params.put("input", buildUserInput(steer.prompt, steer.attachments));
            sendRequest("turn/steer", params, "turn/steer");
            setStatus("正在追加引导…");
        } catch (Exception error) {
            restoreCurrentPendingSteerToComposer();
            addSystemCard("追加引导失败：" + friendlyErrorText(safeMessage(error)), true);
        }
    }

    private PendingSteer currentPendingSteer() {
        synchronized (CodexChatActivity.class) {
            return pendingSteer != null
                && pendingSteer.matches(threadId, currentTurnId, threadSelectionEpoch)
                ? pendingSteer : null;
        }
    }

    private void clearCurrentPendingSteer() {
        clearPendingSteer(threadId, currentTurnId);
    }

    private void clearPendingSteer(String targetThreadId, String targetTurnId) {
        synchronized (CodexChatActivity.class) {
            if (pendingSteer == null || targetThreadId == null
                || !targetThreadId.equals(pendingSteer.threadId)) return;
            if (targetTurnId != null && !targetTurnId.isEmpty()
                && !targetTurnId.equals(pendingSteer.turnId)) return;
            pendingSteer = null;
        }
    }

    private void restoreCurrentPendingSteerToComposer() {
        PendingSteer steer;
        synchronized (CodexChatActivity.class) {
            steer = pendingSteer != null
                && pendingSteer.matches(threadId, currentTurnId, threadSelectionEpoch)
                ? pendingSteer : null;
            if (steer != null) pendingSteer = null;
        }
        if (steer == null) return;
        String prompt = steer.prompt;
        List<Attachment> attachments = new ArrayList<>(steer.attachments);
        if ((prompt == null || prompt.isEmpty()) && attachments.isEmpty()) return;
        runOnUiThread(() -> {
            if (prompt != null && promptInput.getText().toString().trim().isEmpty()) promptInput.setText(prompt);
            for (Attachment attachment : attachments) {
                boolean exists = false;
                for (Attachment selected : selectedAttachments) {
                    if (selected.path.equals(attachment.path)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) selectedAttachments.add(attachment);
            }
            persistDraftAttachments();
            renderAttachmentChips();
        });
    }

    private String messageDisplayText(String prompt, List<Attachment> attachments, boolean steering) {
        StringBuilder text = new StringBuilder(steering ? "追加引导：" : "");
        text.append(prompt);
        for (Attachment attachment : attachments) text.append("\n📎 ").append(attachment.name);
        return text.toString();
    }

    private void interruptTurn() {
        if (threadId == null || threadId.isEmpty()) {
            setStatus("当前任务尚未准备好停止");
            return;
        }
        if (currentTurnId == null || currentTurnId.isEmpty()) {
            pendingInterrupt = true;
            setStatus("正在等待任务启动后停止…");
            return;
        }
        pendingInterrupt = true;
        sendPendingInterruptIfReady();
    }

    private void sendPendingInterruptIfReady() {
        if (!pendingInterrupt || threadId == null || threadId.isEmpty() || currentTurnId == null || currentTurnId.isEmpty()) return;
        pendingInterrupt = false;
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", threadId);
            params.put("turnId", currentTurnId);
            sendRequest("turn/interrupt", params, "turn/interrupt");
            setStatus("正在停止…");
        } catch (Exception error) {
            pendingInterrupt = true;
            addSystemCard("停止失败：" + safeMessage(error), true);
        }
    }

    private void newTask() {
        if (threadStartInFlight) {
            drawer.closeDrawer(GravityCompat.START);
            setStatus("正在创建独立任务…");
            return;
        }
        boolean previousThreadRunning = running;
        if (!previousThreadRunning) unsubscribeThread(threadId);
        if (threadId == null || threadId.isEmpty()) {
            if (!discardQueuedSelection(threadSelectionEpoch)) return;
        }
        clearCurrentPendingSteer();
        setRunning(false);
        advanceThreadSelectionEpoch();
        threadId = null;
        threadReady = false;
        currentTurnId = null;
        pendingInterrupt = false;
        syncIntentQueue.clear();
        transportErrorShown = false;
        for (Attachment attachment : selectedAttachments) new File(attachment.path).delete();
        selectedAttachments.clear();
        persistDraftAttachments();
        renderAttachmentChips();
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().remove("thread_id").apply();
        clearConversationView(true);
        turnFileSnapshot.clear();
        updateTaskList();
        drawer.closeDrawer(GravityCompat.START);
        if (serverReady) startThread();
        else if (!isServerActive() && !serverStarting) startServer();
        setStatus("正在创建独立任务…");
    }

    private void unsubscribeThread(String id) {
        if (!serverReady || id == null || id.isEmpty()) return;
        try {
            JSONObject params = new JSONObject();
            params.put("threadId", id);
            sendRequest("thread/unsubscribe", params, "thread/unsubscribe");
        } catch (Exception ignored) {
        }
    }

    private int sendRequest(String method, JSONObject params, String action) throws Exception {
        CodexAppServerService service = appServerService;
        if (service == null) throw new IllegalStateException("PalmForge 后端尚未连接");
        return sendRequest(service, attachedServerGeneration, threadSelectionEpoch, method, params, action);
    }

    private int sendRequest(
        CodexAppServerService service,
        int serverGeneration,
        long selectionEpoch,
        String method,
        JSONObject params,
        String action
    ) throws Exception {
        int id = service.allocateRequestId();
        JSONObject request = new JSONObject();
        request.put("method", method);
        request.put("id", id);
        if (params != null) request.put("params", params);
        requestLedger.register(id, action, serverGeneration, selectionEpoch,
            isSelectionScopedRequest(action));
        if (action.startsWith("thread/list")) latestThreadListRequestId = id;
        if ("model/list".equals(action)) latestModelListRequestId = id;
        try {
            service.sendJson(request);
        } catch (Exception error) {
            requestLedger.cancel(id);
            throw error;
        }
        return id;
    }

    private boolean isSelectionScopedRequest(String action) {
        return action != null && (action.startsWith("thread/start")
            || action.startsWith("thread/resume")
            || action.startsWith("thread/fork|")
            || action.startsWith("turn/"));
    }

    private void sendJson(JSONObject message) throws Exception {
        CodexAppServerService service = appServerService;
        if (service == null) throw new IllegalStateException("PalmForge 后端尚未连接");
        service.sendJson(message);
    }

    private void saveThreadId(String id) {
        if (id == null || id.isEmpty()) return;
        if (threadId == null || threadId.isEmpty()) {
            bindQueuedSelection(threadSelectionEpoch, id);
        }
        threadId = id;
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit().putString("thread_id", id).commit();
        runOnUiThread(this::updateTaskList);
    }

    private void initializeQueuedPrompts() {
        SharedPreferences preferences = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE);
        queuedPrompts = new DurablePromptQueue(new DurablePromptQueue.Storage() {
            @Override
            public String read() {
                return preferences.getString(PENDING_PROMPTS_KEY, "");
            }

            @Override
            public boolean write(String encoded) {
                return preferences.edit().putString(PENDING_PROMPTS_KEY, encoded).commit();
            }
        });
        long highestPersistedEpoch = queuedPrompts.highestSelectionEpoch();
        while (true) {
            long currentEpoch = PROCESS_SELECTION_EPOCH.get();
            if (currentEpoch >= highestPersistedEpoch
                || PROCESS_SELECTION_EPOCH.compareAndSet(currentEpoch, highestPersistedEpoch)) break;
        }
        Long unboundEpoch = queuedPrompts.latestUnboundSelectionEpoch();
        threadSelectionEpoch = (threadId == null || threadId.isEmpty()) && unboundEpoch != null
            ? unboundEpoch : PROCESS_SELECTION_EPOCH.get();
    }

    private List<DurablePromptQueue.AttachmentMetadata> pendingAttachmentMetadata(
        List<Attachment> attachments
    ) throws Exception {
        File attachmentRoot = new File(WORKSPACE, ".palmforge/attachments").getCanonicalFile();
        String attachmentRootPath = attachmentRoot.getPath();
        List<DurablePromptQueue.AttachmentMetadata> metadata = new ArrayList<>();
        for (Attachment attachment : attachments) {
            File file = validDraftAttachment(attachment.path);
            if (file == null) throw new IllegalArgumentException("Attachment is unavailable");
            String filePath = file.getPath();
            if (!isInsideWorkspacePath(attachmentRootPath, filePath)
                || filePath.equals(attachmentRootPath)) {
                throw new IllegalArgumentException("Attachment is outside the attachment directory");
            }
            String relativePath = filePath.substring(attachmentRootPath.length() + 1)
                .replace(File.separatorChar, '/');
            metadata.add(new DurablePromptQueue.AttachmentMetadata(
                attachment.name, relativePath, attachment.image));
        }
        return metadata;
    }

    private List<Attachment> restorePendingAttachments(DurablePromptQueue.Entry entry) {
        List<Attachment> attachments = new ArrayList<>();
        for (DurablePromptQueue.AttachmentMetadata metadata : entry.getAttachments()) {
            Attachment attachment = restorePendingAttachment(metadata);
            if (attachment != null) attachments.add(attachment);
        }
        return attachments;
    }

    private void renderQueuedPromptsForCurrentThread() {
        if (queuedPrompts == null) return;
        for (DurablePromptQueue.Entry pending :
            queuedPrompts.snapshot(threadId, threadSelectionEpoch)) {
            renderPendingPrompt(pending);
        }
    }

    private void renderPendingPrompt(DurablePromptQueue.Entry pending) {
        if (pending == null
            || !displayedPendingPromptIds.add(pending.getClientUserMessageId())) return;
        addUserMessage(messageDisplayText(
            pending.getPrompt(), restorePendingAttachments(pending), false));
    }

    private Attachment restorePendingAttachment(DurablePromptQueue.AttachmentMetadata metadata) {
        try {
            File attachmentRoot = new File(WORKSPACE, ".palmforge/attachments").getCanonicalFile();
            File candidate = new File(
                attachmentRoot, metadata.getRelativePath().replace('/', File.separatorChar))
                .getCanonicalFile();
            if (!candidate.isFile() || !isInsideWorkspacePath(
                attachmentRoot.getPath(), candidate.getPath())) return null;
            return new Attachment(
                metadata.getDisplayName(), candidate.getAbsolutePath(), metadata.isImage());
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean isQueuedAttachment(File file) {
        if (queuedPrompts == null || file == null) return false;
        String path = file.getAbsolutePath();
        for (DurablePromptQueue.Entry entry : queuedPrompts.snapshotAll()) {
            for (DurablePromptQueue.AttachmentMetadata metadata : entry.getAttachments()) {
                Attachment attachment = restorePendingAttachment(metadata);
                if (attachment != null && path.equals(attachment.path)) return true;
            }
        }
        return false;
    }

    private boolean bindQueuedSelection(long selectionEpoch, String targetThreadId) {
        try {
            queuedPrompts.bindSelection(selectionEpoch, targetThreadId);
            return true;
        } catch (DurablePromptQueue.PersistenceException error) {
            addSystemCard("\u65e0\u6cd5\u4fdd\u5b58\u4efb\u52a1\u7ed1\u5b9a\uff1a" + safeMessage(error), true);
            return false;
        }
    }

    private boolean discardQueuedSelection(long selectionEpoch) {
        try {
            queuedPrompts.discardSelection(selectionEpoch);
            return true;
        } catch (DurablePromptQueue.PersistenceException error) {
            addSystemCard("\u65e0\u6cd5\u4e22\u5f03\u5f85\u53d1\u9001\u6d88\u606f\uff1a" + safeMessage(error), true);
            return false;
        }
    }

    private void acknowledgeQueuedPrompt(String clientUserMessageId) {
        if (clientUserMessageId == null || clientUserMessageId.isEmpty()) return;
        try {
            queuedPrompts.submissionAccepted(clientUserMessageId);
        } catch (DurablePromptQueue.PersistenceException error) {
            addSystemCard("\u5df2\u786e\u8ba4\u4efb\u52a1\uff0c\u4f46\u65e0\u6cd5\u6e05\u7406\u672c\u5730\u961f\u5217\uff1a"
                + safeMessage(error), true);
        }
    }

    private void releaseQueuedPrompt(String clientUserMessageId) {
        if (queuedPrompts != null) queuedPrompts.submissionFailed(clientUserMessageId);
    }

    private void reconcileQueuedPromptsFromHistory(JSONObject thread) {
        JSONArray turns = thread == null ? null : thread.optJSONArray("turns");
        if (turns == null) return;
        Set<String> acceptedMessageIds = new HashSet<>();
        for (int turnIndex = 0; turnIndex < turns.length(); turnIndex++) {
            JSONObject turn = turns.optJSONObject(turnIndex);
            JSONArray items = turn == null ? null : turn.optJSONArray("items");
            if (items == null) continue;
            for (int itemIndex = 0; itemIndex < items.length(); itemIndex++) {
                JSONObject item = items.optJSONObject(itemIndex);
                if (item == null || !"userMessage".equals(item.optString("type", ""))) continue;
                String clientId = item.optString("clientId", "");
                if (!clientId.isEmpty()) acceptedMessageIds.add(clientId);
            }
        }
        if (acceptedMessageIds.isEmpty()) return;
        for (String acceptedMessageId : acceptedMessageIds) {
            acknowledgeQueuedPrompt(acceptedMessageId);
        }
    }

    private static boolean isTurnStartAction(String action) {
        return action != null && ("turn/start".equals(action) || action.startsWith("turn/start|"));
    }

    private static String turnStartMessageId(String action) {
        if (action == null || !action.startsWith("turn/start|")) return "";
        return action.substring("turn/start|".length());
    }

    private boolean isItemCompleted(JSONObject item) {
        String status = item.optString("status", "").toLowerCase(Locale.ROOT);
        return "completed".equals(status) || "failed".equals(status)
            || "declined".equals(status) || "interrupted".equals(status);
    }

    private void renderItem(JSONObject item, boolean completed) {
        String id = item.optString("id", "item-" + System.currentTimeMillis());
        String type = item.optString("type", "");
        if ("userMessage".equals(type)) {
            acknowledgeQueuedPrompt(item.optString("clientId", ""));
            if (restoringHistory) addUserMessage(formatUserMessage(item.optJSONArray("content")));
            return;
        }
        if ("plan".equals(type)) {
            TextView view = addMessageBubble("", false, false);
            setMarkdown(view, item.optString("text", ""));
            return;
        }
        if ("agentMessage".equals(type)) {
            if (!completed) setActivityPhase("正在整理回复");
            TextView view = ensureAgentMessage(id);
            if (completed) setMarkdown(view, item.optString("text", view.getText().toString()));
            scrollToBottom();
            return;
        }
        if ("reasoning".equals(type)) {
            if (!completed) setActivityPhase("正在分析");
            String text = item.optString("text", "").trim();
            if (text.isEmpty()) text = joinJsonStrings(item.optJSONArray("summary"));
            if (text.isEmpty()) text = joinJsonStrings(item.optJSONArray("content"));
            if (completed && text.isEmpty()) {
                updateToolCard(id, "已完成分析", "", true);
            } else {
                updateToolCard(id, "思考", text.isEmpty() ? "正在分析…" : text, completed);
            }
            return;
        }
        if ("commandExecution".equals(type)) {
            if (!completed) setActivityPhase("正在执行命令");
            String command = item.optString("command", "执行命令");
            String output = item.optString("aggregatedOutput", item.optString("aggregated_output", ""));
            String status = item.optString("status", completed ? "completed" : "inProgress");
            updateToolCard(id, completed ? "命令执行完成" : "正在执行命令", command + (output.isEmpty() ? "" : "\n\n" + output) + "\n\n状态：" + status, completed);
            return;
        }
        if ("fileChange".equals(type)) {
            if (!completed) setActivityPhase("正在修改文件");
            JSONArray changes = item.optJSONArray("changes");
            updateToolCard(id, completed ? "文件已更新" : "正在修改文件", changes == null ? item.toString() : formatChanges(changes), completed);
            return;
        }
        if ("mcpToolCall".equals(type)) {
            if (!completed) setActivityPhase("正在调用工具");
            updateToolCard(id, completed ? "工具调用完成" : "正在调用工具", item.optString("tool", item.toString()), completed);
            return;
        }
        if ("webSearch".equals(type)) {
            if (!completed) setActivityPhase("正在搜索网页");
            updateToolCard(id, completed ? "搜索完成" : "正在搜索网页", item.optString("query", item.toString()), completed);
        }
    }

    private String formatUserMessage(JSONArray content) {
        if (content == null) return "";
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < content.length(); index++) {
            JSONObject input = content.optJSONObject(index);
            if (input == null) continue;
            String type = input.optString("type", "");
            if ("text".equals(type)) {
                if (text.length() > 0) text.append('\n');
                text.append(input.optString("text", ""));
            } else {
                String name = input.optString("name", input.optString("path", input.optString("url", "附件")));
                if (text.length() > 0) text.append('\n');
                text.append("📎 ").append(name);
            }
        }
        return text.toString();
    }

    private String joinJsonStrings(JSONArray values) {
        if (values == null) return "";
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < values.length(); index++) {
            String value = values.optString(index, "").trim();
            if (value.isEmpty()) continue;
            if (text.length() > 0) text.append('\n');
            text.append(value);
        }
        return text.toString();
    }

    private String formatChanges(JSONArray changes) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < changes.length(); index++) {
            JSONObject change = changes.optJSONObject(index);
            if (change == null) continue;
            if (text.length() > 0) text.append('\n');
            text.append(change.optString("kind", "update")).append("  ").append(change.optString("path", change.toString()));
        }
        return text.toString();
    }

    private void appendAgentDelta(String itemId, String delta) {
        setActivityPhase("正在回复");
        TextView view = ensureAgentMessage(itemId);
        view.append(delta);
        scrollToBottom();
    }

    private TextView ensureAgentMessage(String itemId) {
        TextView existing = agentItems.get(itemId);
        if (existing != null) return existing;
        TextView view = addMessageBubble("", false, false);
        agentItems.put(itemId, view);
        return view;
    }

    private void setMarkdown(TextView view, String markdownText) {
        if (markwon == null) view.setText(markdownText);
        else markwon.setMarkdown(view, markdownText == null ? "" : markdownText);
    }

    private void updateToolCard(String itemId, String title, String detail, boolean completed) {
        if (operationCard == null || operationCardState == null) {
            operationCard = addMessageBubble("", false, true);
            operationCardState = new ToolCardState();
            operationCardState.aggregate = true;
            TextView clickableView = operationCard;
            ToolCardState clickableState = operationCardState;
            operationCard.setTextIsSelectable(false);
            operationCard.setClickable(true);
            operationCard.setOnClickListener(v -> {
                clickableState.expanded = !clickableState.expanded;
                renderToolCard(clickableView, clickableState);
            });
        }
        operationTitles.put(itemId, truncateToolText(title, 240));
        operationDetails.put(itemId, truncateToolText(detail, MAX_TOOL_DETAIL_CHARS));
        operationCardState.title = title;
        operationCardState.detail = buildOperationDetail();
        operationCardState.count = operationTitles.size();
        operationCardState.completed = !running && completed;
        renderToolCard(operationCard, operationCardState);
        scrollToBottom();
    }

    private String buildOperationDetail() {
        StringBuilder text = new StringBuilder();
        int index = 1;
        for (String itemId : operationTitles.keySet()) {
            StringBuilder section = new StringBuilder();
            section.append(index++).append(". ").append(operationTitles.get(itemId));
            String detail = operationDetails.get(itemId);
            if (detail != null && !detail.isEmpty()) section.append('\n').append(detail);
            String prefix = text.length() > 0 ? "\n\n" : "";
            int remaining = MAX_OPERATION_DETAIL_CHARS - text.length();
            if (remaining <= 0) break;
            String addition = prefix + section;
            if (addition.length() > remaining) {
                text.append(truncateToolText(addition, remaining));
                break;
            }
            text.append(addition);
        }
        return text.toString();
    }

    private String truncateToolText(String value, int maxChars) {
        String text = value == null ? "" : value.trim();
        if (text.length() <= maxChars || maxChars < 160) return text.length() <= maxChars
            ? text : text.substring(0, maxChars);
        String marker = "\n\n… 手机界面已省略 " + (text.length() - maxChars) + " 个字符 …\n\n";
        int available = maxChars - marker.length();
        int tailLength = Math.min(2048, available / 4);
        int headLength = available - tailLength;
        return text.substring(0, headLength) + marker + text.substring(text.length() - tailLength);
    }

    private void finalizeOperationGroup() {
        if (operationCardState == null || operationCard == null) return;
        operationCardState.completed = true;
        operationCardState.title = "执行过程";
        renderToolCard(operationCard, operationCardState);
    }

    private void renderToolCard(TextView view, ToolCardState state) {
        if (state.aggregate) {
            if (state.expanded) {
                view.setText((state.completed ? "✓ 执行过程  ⌄" : "✦ " + state.title + "  ⌄") +
                    (state.detail.isEmpty() ? "" : "\n" + state.detail));
                view.setMaxLines(Integer.MAX_VALUE);
            } else {
                String summary = state.completed
                    ? "✓ 执行过程 · 已记录 " + state.count + " 项操作  ›"
                    : "✦ " + state.title + "  ›";
                view.setText(summary);
                view.setMaxLines(1);
            }
            return;
        }
        String prefix = state.completed ? "✓ " : "• ";
        if (state.detail.isEmpty()) {
            view.setText(prefix + state.title);
            view.setMaxLines(Integer.MAX_VALUE);
            return;
        }
        if (state.expanded) {
            view.setText(prefix + state.title + "  ⌄\n" + state.detail);
            view.setMaxLines(Integer.MAX_VALUE);
        } else {
            view.setText(prefix + state.title + "  ›\n" + compactToolDetail(state.detail));
            view.setMaxLines(2);
        }
    }

    private String compactToolDetail(String detail) {
        String normalized = detail.replace('\r', '\n');
        int lineEnd = normalized.indexOf('\n');
        String firstLine = (lineEnd >= 0 ? normalized.substring(0, lineEnd) : normalized).trim();
        if (firstLine.length() > 110) firstLine = firstLine.substring(0, 107) + "…";
        return firstLine.isEmpty() ? "点击展开详细信息" : firstLine;
    }

    private void addUserMessage(String text) {
        addMessageBubble(text, true, false);
    }

    private void addSystemCard(String text, boolean error) {
        runOnUiThread(() -> {
            TextView view = addMessageBubble(text, false, true);
            if (error) view.setTextColor(Color.rgb(150, 45, 45));
        });
    }

    private TextView addMessageBubble(String text, boolean user, boolean tool) {
        if (emptyState != null) emptyState.setVisibility(View.GONE);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(user ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(0, dp(6), 0, dp(6));
        row.setLayoutParams(rowParams);

        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(tool ? 13 : 15);
        view.setTextColor(Color.rgb(35, 35, 33));
        view.setLineSpacing(0, 1.12f);
        view.setTextIsSelectable(true);
        view.setPadding(dp(14), dp(11), dp(14), dp(11));
        view.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.86f));
        if (!user && !tool) view.setTypeface(Typeface.create("sans", Typeface.NORMAL));
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(user ? 16 : 12));
        if (user) {
            background.setColor(Color.rgb(235, 234, 230));
        } else if (tool) {
            background.setColor(Color.rgb(246, 245, 241));
            background.setStroke(dp(1), Color.rgb(222, 221, 216));
        } else {
            background.setColor(Color.WHITE);
            background.setStroke(dp(1), Color.rgb(232, 231, 226));
        }
        view.setBackground(background);
        row.addView(view);
        messageList.addView(row);
        scrollToBottom();
        return view;
    }

    private Map<String, FileStamp> snapshotWorkspaceOutputs() {
        Map<String, FileStamp> snapshot = new HashMap<>();
        collectWorkspaceOutputs(new File(WORKSPACE), snapshot, null, 0, new ScanBudget());
        return snapshot;
    }

    private List<File> listWorkspaceOutputs() {
        List<File> files = new ArrayList<>();
        collectWorkspaceOutputs(new File(WORKSPACE), null, files, 0, new ScanBudget());
        files.sort((left, right) -> Long.compare(right.lastModified(), left.lastModified()));
        return files;
    }

    private void collectWorkspaceOutputs(
        File directory,
        Map<String, FileStamp> snapshot,
        List<File> files,
        int depth,
        ScanBudget budget
    ) {
        if (directory == null || depth > 8 || budget.remaining <= 0 || !directory.isDirectory()) return;
        File canonicalDirectory;
        try {
            canonicalDirectory = directory.getCanonicalFile();
            String directoryPath = canonicalDirectory.getPath();
            if (!isInsideWorkspacePath(budget.workspacePath, directoryPath)
                || !budget.visitedDirectories.add(directoryPath)) return;
        } catch (Exception ignored) {
            return;
        }
        File[] children = canonicalDirectory.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (--budget.remaining < 0) return;
            if (child.isDirectory()) {
                if (!shouldSkipWorkspaceDirectory(child.getName())) {
                    collectWorkspaceOutputs(child, snapshot, files, depth + 1, budget);
                }
            } else {
                File workspaceFile = canonicalWorkspaceFile(child, budget.workspacePath);
                if (workspaceFile != null && isDeliverableFile(workspaceFile)) {
                    if (snapshot != null) snapshot.put(workspaceFile.getAbsolutePath(), new FileStamp(workspaceFile));
                    if (files != null) files.add(workspaceFile);
                }
            }
        }
    }

    private boolean shouldSkipWorkspaceDirectory(String name) {
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return normalized.startsWith(".") || "node_modules".equals(normalized)
            || "__pycache__".equals(normalized) || "venv".equals(normalized)
            || ".venv".equals(normalized);
    }

    private boolean isDeliverableFile(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".pptx") || name.endsWith(".ppt") || name.endsWith(".pdf") ||
            name.endsWith(".docx") || name.endsWith(".doc") || name.endsWith(".xlsx") ||
            name.endsWith(".xls") || name.endsWith(".csv") || name.endsWith(".zip") ||
            name.endsWith(".html") || name.endsWith(".png") || name.endsWith(".jpg") ||
            name.endsWith(".jpeg") || name.endsWith(".webp") || name.endsWith(".gif") ||
            name.endsWith(".mp4") || name.endsWith(".txt") || name.endsWith(".md") ||
            name.endsWith(".json") || name.endsWith(".py") || name.endsWith(".java") ||
            name.endsWith(".kt") || name.endsWith(".kts") || name.endsWith(".js") ||
            name.endsWith(".jsx") || name.endsWith(".ts") || name.endsWith(".tsx") ||
            name.endsWith(".css") || name.endsWith(".xml") || name.endsWith(".yaml") ||
            name.endsWith(".yml") || name.endsWith(".toml") || name.endsWith(".ini") ||
            name.endsWith(".sql") || name.endsWith(".sh") || name.endsWith(".ps1") ||
            name.endsWith(".c") || name.endsWith(".cpp") || name.endsWith(".h") ||
            name.endsWith(".hpp") || name.endsWith(".rs") || name.endsWith(".go");
    }

    private String pendingOutputKey(String targetThreadId) {
        return PENDING_OUTPUT_PREFIX + targetThreadId;
    }

    private String turnOutputKey(String targetThreadId, String targetTurnId) {
        return TURN_OUTPUT_PREFIX + targetThreadId + ":" + targetTurnId;
    }

    private boolean hasPendingOutputSnapshot(String targetThreadId) {
        return targetThreadId != null && !targetThreadId.isEmpty()
            && getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE).contains(pendingOutputKey(targetThreadId));
    }

    private boolean persistPendingOutputSnapshot(String targetThreadId, Map<String, FileStamp> snapshot) {
        if (targetThreadId == null || targetThreadId.isEmpty() || snapshot == null) return false;
        JSONObject encoded = new JSONObject();
        try {
            for (Map.Entry<String, FileStamp> entry : snapshot.entrySet()) {
                FileStamp stamp = entry.getValue();
                JSONObject value = new JSONObject();
                value.put("modified", stamp.modified);
                value.put("length", stamp.length);
                encoded.put(entry.getKey(), value);
            }
            return getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE).edit()
                .putString(pendingOutputKey(targetThreadId), encoded.toString())
                .commit();
        } catch (Exception ignored) {
            return false;
        }
    }

    private Map<String, FileStamp> loadPendingOutputSnapshot(String targetThreadId) {
        Map<String, FileStamp> snapshot = new HashMap<>();
        if (targetThreadId == null || targetThreadId.isEmpty()) return snapshot;
        String raw = getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE)
            .getString(pendingOutputKey(targetThreadId), null);
        if (raw == null) return snapshot;
        try {
            JSONObject encoded = new JSONObject(raw);
            JSONArray paths = encoded.names();
            if (paths == null) return snapshot;
            for (int index = 0; index < paths.length(); index++) {
                String path = paths.optString(index, "");
                JSONObject value = encoded.optJSONObject(path);
                if (!path.isEmpty() && value != null) {
                    snapshot.put(path, new FileStamp(
                        value.optLong("modified", 0L), value.optLong("length", 0L)));
                }
            }
        } catch (Exception ignored) {
        }
        return snapshot;
    }

    private void clearPendingOutputSnapshot(String targetThreadId) {
        if (targetThreadId == null || targetThreadId.isEmpty()) return;
        getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE).edit()
            .remove(pendingOutputKey(targetThreadId)).apply();
    }

    private synchronized void persistTurnOutputs(String targetThreadId, String targetTurnId, List<File> files) {
        if (targetThreadId == null || targetThreadId.isEmpty()
            || targetTurnId == null || targetTurnId.isEmpty()) return;
        JSONArray encoded = new JSONArray();
        for (File file : files) {
            if (isWorkspaceFile(file)) encoded.put(file.getAbsolutePath());
            if (encoded.length() >= 12) break;
        }
        SharedPreferences preferences = getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE);
        String key = turnOutputKey(targetThreadId, targetTurnId);
        List<String> historyKeys = new ArrayList<>();
        try {
            JSONArray history = new JSONArray(preferences.getString(OUTPUT_HISTORY_INDEX, "[]"));
            for (int index = 0; index < history.length(); index++) {
                String historyKey = history.optString(index, "");
                if (!historyKey.isEmpty() && !key.equals(historyKey)) historyKeys.add(historyKey);
            }
        } catch (Exception ignored) {
        }
        historyKeys.add(key);
        SharedPreferences.Editor editor = preferences.edit().putString(key, encoded.toString());
        while (historyKeys.size() > MAX_RECORDED_OUTPUT_TURNS) {
            editor.remove(historyKeys.remove(0));
        }
        JSONArray history = new JSONArray();
        for (String historyKey : historyKeys) history.put(historyKey);
        editor.putString(OUTPUT_HISTORY_INDEX, history.toString()).apply();
    }

    private List<File> loadTurnOutputs(String targetThreadId, String targetTurnId) {
        List<File> files = new ArrayList<>();
        if (targetThreadId == null || targetThreadId.isEmpty()
            || targetTurnId == null || targetTurnId.isEmpty()) return files;
        String raw = getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE)
            .getString(turnOutputKey(targetThreadId, targetTurnId), null);
        if (raw == null) return files;
        try {
            JSONArray encoded = new JSONArray(raw);
            for (int index = 0; index < encoded.length() && files.size() < 12; index++) {
                File file = new File(encoded.optString(index, ""));
                if (isWorkspaceFile(file)) files.add(file);
            }
        } catch (Exception ignored) {
        }
        return files;
    }

    private boolean isWorkspaceFile(File file) {
        try {
            return requireWorkspaceFile(file) != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    private File requireWorkspaceFile(File file) throws Exception {
        if (file == null) throw new IllegalArgumentException("文件不存在");
        String workspacePath = new File(WORKSPACE).getCanonicalPath();
        File canonicalFile = file.getCanonicalFile();
        if (!canonicalFile.isFile() || !isInsideWorkspacePath(workspacePath, canonicalFile.getPath())) {
            throw new IllegalArgumentException("文件不在工作区内");
        }
        return canonicalFile;
    }

    private File canonicalWorkspaceFile(File file, String workspacePath) {
        try {
            File canonicalFile = file.getCanonicalFile();
            return canonicalFile.isFile() && isInsideWorkspacePath(workspacePath, canonicalFile.getPath())
                ? canonicalFile : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean isInsideWorkspacePath(String workspacePath, String candidatePath) {
        return candidatePath.equals(workspacePath) || candidatePath.startsWith(workspacePath + File.separator);
    }

    private void renderRecordedGeneratedFiles(String targetThreadId, String targetTurnId) {
        boolean addedHeader = false;
        for (File file : loadTurnOutputs(targetThreadId, targetTurnId)) {
            if (!announcedOutputPaths.add(file.getAbsolutePath())) continue;
            if (!addedHeader) {
                addSectionLabel("本轮生成文件");
                addedHeader = true;
            }
            addGeneratedFileCard(file);
        }
    }

    private void showGeneratedFilesForTurn(String targetThreadId, String targetTurnId) {
        if (targetThreadId == null || targetThreadId.isEmpty()
            || targetTurnId == null || targetTurnId.isEmpty()) return;
        boolean hasPersistedSnapshot = hasPendingOutputSnapshot(targetThreadId);
        boolean hasMemorySnapshot = targetThreadId.equals(threadId)
            && turnFileSnapshot != null && !turnFileSnapshot.isEmpty();
        if (!hasPersistedSnapshot && !hasMemorySnapshot) {
            renderRecordedGeneratedFiles(targetThreadId, targetTurnId);
            return;
        }
        String scanKey = targetThreadId + ":" + targetTurnId;
        if (!outputScansInFlight.add(scanKey)) return;
        Map<String, FileStamp> before = loadPendingOutputSnapshot(targetThreadId);
        if (before.isEmpty() && targetThreadId.equals(threadId) && turnFileSnapshot != null) {
            before = new HashMap<>(turnFileSnapshot);
        }
        if (targetThreadId.equals(threadId)) turnFileSnapshot = new HashMap<>();
        Map<String, FileStamp> baseline = before;
        new Thread(() -> {
            List<File> generated = new ArrayList<>();
            for (File file : listWorkspaceOutputs()) {
                FileStamp previous = baseline.get(file.getAbsolutePath());
                if (previous == null || !previous.matches(file)) generated.add(file);
                if (generated.size() >= 12) break;
            }
            persistTurnOutputs(targetThreadId, targetTurnId, generated);
            clearPendingOutputSnapshot(targetThreadId);
            runOnUiThread(() -> {
                outputScansInFlight.remove(scanKey);
                if (!closing && appServerBound && targetThreadId.equals(threadId)) {
                    renderRecordedGeneratedFiles(targetThreadId, targetTurnId);
                }
            });
        }, "codex-output-scan").start();
    }

    private void showWorkspaceFilesDialog() {
        new Thread(() -> {
            List<File> files = listWorkspaceOutputs();
            if (files.size() > 50) files = new ArrayList<>(files.subList(0, 50));
            List<File> choices = files;
            runOnUiThread(() -> {
                if (!canShowDialogs()) return;
                if (choices.isEmpty()) {
                    Toast.makeText(this, "工作区中还没有可交付文件", Toast.LENGTH_SHORT).show();
                    return;
                }
                ScrollView scroll = new ScrollView(this);
                LinearLayout content = new LinearLayout(this);
                content.setOrientation(LinearLayout.VERTICAL);
                content.setPadding(dp(8), dp(2), dp(8), dp(8));
                for (File file : choices) content.addView(createWorkspaceFileRow(file));
                scroll.addView(content);
                new AlertDialog.Builder(this)
                    .setTitle("工作区文件")
                    .setView(scroll)
                    .setNegativeButton("关闭", null)
                    .show();
            });
        }, "codex-file-list").start();
    }

    private View createWorkspaceFileRow(File file) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.rgb(246, 245, 241));
        background.setStroke(dp(1), Color.rgb(220, 219, 214));
        background.setCornerRadius(dp(8));
        row.setBackground(background);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(0, 0, 0, dp(8));
        row.setLayoutParams(rowParams);

        TextView name = new TextView(this);
        name.setText(file.getName());
        name.setTextColor(Color.rgb(35, 35, 33));
        name.setTextSize(14);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(name);

        TextView detail = new TextView(this);
        String modified = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(file.lastModified()));
        detail.setText(relativeWorkspacePath(file) + "\n" + formatFileSize(file.length()) + " · " + modified);
        detail.setTextColor(Color.rgb(105, 105, 100));
        detail.setTextSize(11);
        detail.setPadding(0, dp(4), 0, dp(8));
        row.addView(detail);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(createFileActionButton("打开", () -> openGeneratedFile(file)));
        actions.addView(createFileActionButton("下载", () -> saveGeneratedFileToDownloads(file)));
        actions.addView(createFileActionButton("分享", () -> shareGeneratedFile(file)));
        row.addView(actions);
        return row;
    }

    private void showFileActions(File file) {
        String[] actions = {"打开副本", "保存到下载", "分享副本", "复制文件路径"};
        new AlertDialog.Builder(this)
            .setTitle(file.getName())
            .setItems(actions, (dialog, which) -> {
                if (which == 0) openGeneratedFile(file);
                else if (which == 1) saveGeneratedFileToDownloads(file);
                else if (which == 2) shareGeneratedFile(file);
                else copyFilePath(file);
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private void addSectionLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(Color.rgb(80, 80, 76));
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dp(6), dp(12), dp(6), dp(4));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        label.setLayoutParams(params);
        messageList.addView(label);
    }

    private void addGeneratedFileCard(File file) {
        if (emptyState != null) emptyState.setVisibility(View.GONE);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.START);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(0, dp(6), 0, dp(6));
        row.setLayoutParams(rowParams);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(10));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.rgb(246, 245, 241));
        background.setStroke(dp(1), Color.rgb(218, 217, 211));
        background.setCornerRadius(dp(12));
        card.setBackground(background);

        TextView title = new TextView(this);
        title.setText("📎 " + file.getName());
        title.setTextColor(Color.rgb(30, 30, 28));
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView detail = new TextView(this);
        detail.setText(relativeWorkspacePath(file) + "  ·  " + formatFileSize(file.length()));
        detail.setTextColor(Color.rgb(105, 105, 100));
        detail.setTextSize(12);
        detail.setPadding(0, dp(4), 0, dp(9));
        card.addView(detail);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(createFileActionButton("打开", () -> openGeneratedFile(file)));
        actions.addView(createFileActionButton("保存到下载", () -> saveGeneratedFileToDownloads(file)));
        actions.addView(createFileActionButton("分享", () -> shareGeneratedFile(file)));
        card.addView(actions);

        row.addView(card);
        messageList.addView(row);
        scrollToBottom();
    }

    private TextView createFileActionButton(String label, Runnable action) {
        TextView button = new TextView(this);
        button.setText(label);
        button.setTextColor(Color.rgb(45, 45, 42));
        button.setTextSize(12);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.rgb(232, 231, 226));
        background.setCornerRadius(dp(16));
        button.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, dp(8), 0);
        button.setLayoutParams(params);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void openGeneratedFile(File file) {
        Toast.makeText(this, "正在准备可打开副本…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File sharedFile = prepareExternalCopy(file);
                Uri uri = generatedFileUri(sharedFile);
                runOnUiThread(() -> {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, mimeTypeForFile(sharedFile));
                        intent.setClipData(ClipData.newRawUri(sharedFile.getName(), uri));
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        launchExternalFileIntent(intent, uri, "打开 " + sharedFile.getName(),
                            "没有安装能打开此文件的应用，请先安装 WPS、Office 或对应查看器。");
                    } catch (ActivityNotFoundException error) {
                        Toast.makeText(this, "没有安装能打开此文件的应用，请先安装 WPS、Office 或对应查看器。", Toast.LENGTH_LONG).show();
                    } catch (Exception error) {
                        Toast.makeText(this, "打开文件失败：" + safeMessage(error), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, "准备文件失败：" + safeMessage(error), Toast.LENGTH_LONG).show());
            }
        }, "codex-file-open").start();
    }

    private void shareGeneratedFile(File file) {
        Toast.makeText(this, "正在准备分享副本…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File sharedFile = prepareExternalCopy(file);
                Uri uri = generatedFileUri(sharedFile);
                runOnUiThread(() -> {
                    try {
                        Intent intent = new Intent(Intent.ACTION_SEND)
                            .setType(mimeTypeForFile(sharedFile))
                            .putExtra(Intent.EXTRA_STREAM, uri);
                        intent.setClipData(ClipData.newRawUri(sharedFile.getName(), uri));
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        launchExternalFileIntent(intent, uri, "分享 " + sharedFile.getName(),
                            "没有安装可接收此文件的分享应用。");
                    } catch (Exception error) {
                        Toast.makeText(this, "分享文件失败：" + safeMessage(error), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, "准备分享失败：" + safeMessage(error), Toast.LENGTH_LONG).show());
            }
        }, "codex-file-share").start();
    }

    private void launchExternalFileIntent(Intent sourceIntent, Uri uri, String title, String noTargetMessage) {
        Intent candidate = new Intent(sourceIntent);
        List<ResolveInfo> handlers = externalHandlers(candidate);
        if (handlers.isEmpty()) {
            candidate = new Intent(sourceIntent);
            if (Intent.ACTION_VIEW.equals(candidate.getAction())) candidate.setDataAndType(uri, "*/*");
            else candidate.setType("*/*");
            handlers = externalHandlers(candidate);
        }
        if (handlers.isEmpty()) {
            Toast.makeText(this, noTargetMessage, Toast.LENGTH_LONG).show();
            return;
        }
        for (ResolveInfo handler : handlers) {
            if (handler.activityInfo != null) {
                grantUriPermission(handler.activityInfo.packageName, uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
        }
        Intent chooser = Intent.createChooser(candidate, title);
        chooser.setClipData(sourceIntent.getClipData());
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(chooser);
    }

    private List<ResolveInfo> externalHandlers(Intent intent) {
        List<ResolveInfo> external = new ArrayList<>();
        for (ResolveInfo handler : getPackageManager().queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)) {
            if (handler.activityInfo != null && !getPackageName().equals(handler.activityInfo.packageName)) external.add(handler);
        }
        return external;
    }

    private File prepareExternalCopy(File source) throws Exception {
        source = requireWorkspaceFile(source);
        File root = new File(getCacheDir(), "codex-shared");
        if (!root.isDirectory() && !root.mkdirs()) throw new IllegalStateException("无法创建共享目录");
        cleanupStaleSharedCopies(root, System.currentTimeMillis() - 6L * 60L * 60L * 1000L);
        File directory = new File(root, UUID.randomUUID().toString());
        if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("无法创建共享目录");
        File destination = new File(directory, source.getName());
        File temporary = File.createTempFile("copy-", ".tmp", directory);
        try {
            try (FileInputStream input = new FileInputStream(source);
                 FileOutputStream output = new FileOutputStream(temporary, false)) {
                copyStream(input, output);
            }
            if (!temporary.renameTo(destination)) throw new IllegalStateException("无法完成共享副本");
            return destination;
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static void cleanupStaleSharedCopies(File root, long cutoffMillis) {
        File[] directories = root.listFiles();
        if (directories == null) return;
        for (File directory : directories) {
            if (directory.lastModified() >= cutoffMillis) continue;
            deleteSharedCopy(directory);
        }
    }

    private static void deleteSharedCopy(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteSharedCopy(child);
        }
        file.delete();
    }

    private Uri generatedFileUri(File file) {
        return FileProvider.getUriForFile(this, getPackageName() + ".codex.files", file);
    }

    private String mimeTypeForFile(File file) {
        String lowerName = file.getName().toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (lowerName.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (lowerName.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lowerName.endsWith(".doc")) return "application/msword";
        if (lowerName.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (lowerName.endsWith(".xls")) return "application/vnd.ms-excel";
        if (lowerName.endsWith(".pdf")) return "application/pdf";
        if (lowerName.endsWith(".csv")) return "text/csv";
        if (lowerName.endsWith(".txt")) return "text/plain";
        if (lowerName.endsWith(".md")) return "text/markdown";
        if (lowerName.endsWith(".json")) return "application/json";
        if (lowerName.endsWith(".html")) return "text/html";
        if (lowerName.endsWith(".zip")) return "application/zip";
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase());
            if (type != null) return type;
        }
        return "application/octet-stream";
    }

    private void saveGeneratedFileToDownloads(File file) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingDownloadFile = file;
            getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit()
                .putString(PENDING_DOWNLOAD_KEY, file.getAbsolutePath()).apply();
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, STORAGE_PERMISSION_REQUEST);
            return;
        }
        new Thread(() -> {
            try {
                String destination = copyToDownloads(file);
                runOnUiThread(() -> Toast.makeText(this, "已保存到 " + destination, Toast.LENGTH_LONG).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, "保存失败：" + safeMessage(error), Toast.LENGTH_LONG).show());
            }
        }, "codex-file-export").start();
    }

    private String copyToDownloads(File file) throws Exception {
        file = requireWorkspaceFile(file);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeTypeForFile(file));
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PalmForge");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("无法创建下载文件");
            try (FileInputStream input = new FileInputStream(file);
                 OutputStream output = getContentResolver().openOutputStream(uri)) {
                if (output == null) throw new IllegalStateException("无法写入下载文件");
                copyStream(input, output);
            } catch (Exception error) {
                getContentResolver().delete(uri, null, null);
                throw error;
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (getContentResolver().update(uri, values, null, null) != 1) {
                getContentResolver().delete(uri, null, null);
                throw new IllegalStateException("无法发布下载文件");
            }
            return "下载/PalmForge/" + file.getName();
        }
        File directory = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PalmForge");
        if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("无法创建下载目录");
        File destination = uniqueDestination(directory, file.getName());
        try (FileInputStream input = new FileInputStream(file);
             FileOutputStream output = new FileOutputStream(destination)) {
            copyStream(input, output);
        }
        return destination.getAbsolutePath();
    }

    private File uniqueDestination(File directory, String name) {
        File destination = new File(directory, name);
        if (!destination.exists()) return destination;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int index = 2; index < 1000; index++) {
            destination = new File(directory, base + " (" + index + ")" + extension);
            if (!destination.exists()) return destination;
        }
        return new File(directory, System.currentTimeMillis() + "-" + name);
    }

    private void copyStream(InputStream input, OutputStream output) throws Exception {
        byte[] buffer = new byte[65536];
        int count;
        while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
        output.flush();
    }

    private void copyFilePath(File file) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("PalmForge 文件路径", file.getAbsolutePath()));
        Toast.makeText(this, "文件路径已复制", Toast.LENGTH_SHORT).show();
    }

    private String relativeWorkspacePath(File file) {
        String path = file.getAbsolutePath();
        if (path.startsWith(WORKSPACE + File.separator)) return "工作区/" + path.substring(WORKSPACE.length() + 1);
        return path;
    }

    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private void updateTaskList() {
        if (taskList == null) return;
        Set<String> waitingThreadIds = appServerService == null
            ? new HashSet<>() : appServerService.getWaitingThreadIds();
        taskList.removeAllViews();
        if (knownThreads.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText(threadListLoading ? "正在读取任务…"
                : (!threadSearchQuery.isEmpty() ? "没有匹配的任务"
                : (showingArchivedThreads ? "没有已归档任务" : "还没有历史任务")));
            empty.setTextColor(Color.rgb(120, 120, 114));
            empty.setTextSize(13);
            empty.setPadding(dp(12), dp(12), dp(12), dp(12));
            taskList.addView(empty);
        }
        for (int index = 0; index < knownThreads.length(); index++) {
            JSONObject thread = knownThreads.optJSONObject(index);
            if (thread == null) continue;
            String id = thread.optString("id", "");
            String title = threadDisplayTitle(thread);
            title = title.replace('\n', ' ');
            if (title.length() > 42) title = title.substring(0, 39) + "…";
            JSONObject status = thread.optJSONObject("status");
            String statusType = status == null ? "" : status.optString("type", "");
            long updatedAt = thread.optLong("updatedAt", thread.optLong("createdAt", 0L));
            String time = updatedAt > 0
                ? new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(updatedAt * 1000L))
                : "";
            TextView task = new TextView(this);
            String metadata = id.equals(threadId) ? "当前任务" : "历史任务";
            if ("active".equals(statusType)) metadata += " · 运行中";
            if (waitingThreadIds.contains(id)) metadata += " · 等待操作";
            if (!time.isEmpty()) metadata += " · " + time;
            task.setText(title + "\n" + metadata);
            task.setTextColor(Color.rgb(45, 45, 42));
            task.setTextSize(14);
            task.setMaxLines(3);
            task.setPadding(dp(14), dp(11), dp(14), dp(11));
            LinearLayout taskRow = new LinearLayout(this);
            taskRow.setOrientation(LinearLayout.HORIZONTAL);
            taskRow.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable background = new GradientDrawable();
            background.setColor(id.equals(threadId) ? Color.rgb(220, 225, 235) : Color.rgb(231, 230, 225));
            background.setCornerRadius(dp(8));
            taskRow.setBackground(background);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, 0, 0, dp(8));
            taskRow.setLayoutParams(params);
            task.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            task.setOnClickListener(v -> {
                if (showingArchivedThreads) showThreadActions(thread);
                else selectThread(id);
            });
            task.setOnLongClickListener(v -> {
                showThreadActions(thread);
                return true;
            });
            TextView taskMenu = new TextView(this);
            taskMenu.setText("⋮");
            taskMenu.setContentDescription("任务操作");
            taskMenu.setTextColor(Color.rgb(75, 75, 70));
            taskMenu.setTextSize(24);
            taskMenu.setGravity(Gravity.CENTER);
            taskMenu.setBackgroundResource(android.R.drawable.list_selector_background);
            taskMenu.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(52)));
            taskMenu.setOnClickListener(v -> showThreadActions(thread));
            taskRow.addView(task);
            taskRow.addView(taskMenu);
            taskList.addView(taskRow);
        }
        if (threadListLoading && knownThreads.length() > 0) {
            addTaskListAction("正在加载…", null);
        } else if (threadListCursor != null && !threadListCursor.isEmpty()) {
            addTaskListAction("加载更多任务", v -> requestMoreThreads());
        }
        addTaskListAction(showingArchivedThreads ? "返回任务" : "查看已归档任务", v -> {
            showingArchivedThreads = !showingArchivedThreads;
            knownThreads = new JSONArray();
            threadListCursor = null;
            threadListLoading = false;
            updateTaskList();
            requestThreadList();
        });
    }

    private void addTaskListAction(String text, View.OnClickListener listener) {
        TextView action = new TextView(this);
        action.setText(text);
        action.setTextColor(listener == null ? Color.rgb(130, 130, 124) : Color.rgb(74, 74, 70));
        action.setTextSize(13);
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setMinHeight(dp(42));
        action.setPadding(dp(12), dp(8), dp(12), dp(8));
        action.setBackgroundResource(android.R.drawable.list_selector_background);
        action.setEnabled(listener != null);
        if (listener != null) action.setOnClickListener(listener);
        taskList.addView(action);
    }

    private String shortThreadId(String id) {
        if (id == null || id.length() <= 12) return id;
        return id.substring(0, 8) + "…" + id.substring(id.length() - 4);
    }

    private String threadDisplayTitle(JSONObject thread) {
        if (thread == null) return "未命名任务";
        String title = thread.isNull("name") ? "" : thread.optString("name", "").trim();
        if (title.isEmpty()) {
            title = thread.isNull("preview") ? "" : thread.optString("preview", "").trim();
        }
        return title.isEmpty() || "null".equalsIgnoreCase(title) ? "未命名任务" : title;
    }

    private void advanceThreadSelectionEpoch() {
        if (queuedPrompts != null) queuedPrompts.resetInFlight();
        threadSelectionEpoch = PROCESS_SELECTION_EPOCH.incrementAndGet();
    }

    private boolean attachRequestLedgerGeneration(int generation) {
        synchronized (REQUEST_LEDGER) {
            if (requestLedgerGeneration == generation) return false;
            requestLedger.invalidateGeneration();
            requestLedgerGeneration = generation;
            return true;
        }
    }

    private void setRunning(boolean value) {
        boolean wasRunning = running;
        running = value;
        sendButton.setText("↑");
        sendButton.setContentDescription(value ? "追加引导" : "发送");
        stopButton.setVisibility(value ? View.VISIBLE : View.GONE);
        promptInput.setEnabled(true);
        promptInput.setHint(value ? "向正在运行的任务追加引导…" : "向 PalmForge 提问或分配任务…");
        if (value) {
            if (!wasRunning) {
                long serviceStartedAt = appServerService == null
                    ? 0L : appServerService.getTurnStartedAtElapsedRealtime(threadId);
                turnStartedAt = serviceStartedAt > 0L ? serviceStartedAt : SystemClock.elapsedRealtime();
                activityFrame = 0;
                activityPhase = "正在思考";
            }
            activityIndicator.setVisibility(View.VISIBLE);
            activityHandler.removeCallbacks(activityTicker);
            activityHandler.post(activityTicker);
        } else {
            activityHandler.removeCallbacks(activityTicker);
            activityIndicator.setVisibility(View.GONE);
            activityIndicator.setAlpha(1f);
            finalizeOperationGroup();
        }
    }

    private final Runnable activityTicker = new Runnable() {
        @Override
        public void run() {
            if (!running || closing) return;
            long elapsedSeconds = Math.max(0, (SystemClock.elapsedRealtime() - turnStartedAt) / 1000);
            long minutes = elapsedSeconds / 60;
            long seconds = elapsedSeconds % 60;
            String sparkle = activityFrame++ % 3 == 0 ? "✦" : (activityFrame % 3 == 1 ? "✧" : "·");
            activityIndicator.setText(String.format(Locale.getDefault(), "%s %s · %02d:%02d", sparkle, activityPhase, minutes, seconds));
            activityIndicator.setAlpha(activityFrame % 2 == 0 ? 0.62f : 1f);
            activityHandler.postDelayed(this, 650);
        }
    };

    private void setStatus(String text) {
        runOnUiThread(() -> runStatus.setText(text));
    }

    private void setActivityPhase(String phase) {
        if (!running || restoringHistory || phase == null || phase.isEmpty()) return;
        activityPhase = phase;
        setStatus(phase + "…");
    }

    private void scrollToBottom() {
        if (userReviewingHistory) return;
        messageScroll.post(() -> {
            if (!userReviewingHistory) messageScroll.fullScroll(View.FOCUS_DOWN);
        });
    }

    private boolean isMessageScrollNearBottom() {
        if (messageScroll == null || messageScroll.getChildCount() == 0) return true;
        View content = messageScroll.getChildAt(0);
        int remaining = content.getBottom() - (messageScroll.getHeight() + messageScroll.getScrollY());
        return remaining <= dp(72);
    }

    private boolean canShowDialogs() {
        return !closing && !isFinishing()
            && (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1 || !isDestroyed());
    }

    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.hideSoftInputFromWindow(promptInput.getWindowToken(), 0);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    @Override
    public void onBackPressed() {
        if (drawer.isDrawerOpen(GravityCompat.START)) drawer.closeDrawer(GravityCompat.START);
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        closing = true;
        activityHandler.removeCallbacks(activityTicker);
        activityHandler.removeCallbacks(taskSearchRequest);
        activityHandler.removeCallbacks(toolInstallWatcher);
        super.onDestroy();
    }
}
