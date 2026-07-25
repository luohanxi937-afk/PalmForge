package app.pforge.app.activities;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import app.pforge.R;
import app.pforge.app.codex.config.ApiEndpoint;
import app.pforge.app.codex.config.CodexRuntimeConfiguration;
import app.pforge.app.codex.config.ModelCatalogParser;
import app.pforge.app.codex.security.ApiCredentialProxy;
import app.pforge.app.codex.security.ApiKeyStore;
import app.pforge.app.codex.security.ApiModelFetcher;
import app.pforge.shared.termux.TermuxConstants;

import java.io.File;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class CodexConfigActivity extends AppCompatActivity {
    private static final String API_PREFS = "palmforge_api";
    private static final String CONTROL_PREFS = "palmforge_controls";
    private static final String MODEL_CATALOG = "model_catalog";
    private static final String MODEL_CATALOG_BASE_URL = "model_catalog_base_url";

    private EditText baseUrl;
    private EditText apiKey;
    private AutoCompleteTextView model;
    private EditText headerName;
    private Spinner authMode;
    private CheckBox allowInsecureHttp;
    private TextView fetchModels;
    private TextView modelFetchStatus;
    private ArrayAdapter<String> modelAdapter;
    private final ExecutorService modelFetchExecutor = Executors.newSingleThreadExecutor(
        runnable -> new Thread(runnable, "palmforge-model-fetch"));
    private volatile boolean modelFetchInProgress;
    private boolean hasStoredCredential;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        migrateStoredConfig(this);
        setContentView(R.layout.activity_codex_config);
        baseUrl = findViewById(R.id.codex_base_url);
        apiKey = findViewById(R.id.codex_api_key);
        model = findViewById(R.id.codex_model);
        headerName = findViewById(R.id.codex_header_name);
        authMode = findViewById(R.id.codex_auth_mode);
        allowInsecureHttp = findViewById(R.id.codex_allow_insecure_http);
        fetchModels = findViewById(R.id.codex_fetch_models);
        modelFetchStatus = findViewById(R.id.codex_model_fetch_status);
        modelAdapter = new ArrayAdapter<>(
            this, android.R.layout.simple_dropdown_item_1line, new ArrayList<>());
        model.setAdapter(modelAdapter);
        model.setThreshold(0);
        authMode.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
            new String[]{"Bearer Token\uff08\u63a8\u8350\uff09", "\u81ea\u5b9a\u4e49\u8bf7\u6c42\u5934", "\u65e0\u9274\u6743\uff08\u4e0d\u4f1a\u53d1\u9001\u5bc6\u94a5\uff09"}));

        SharedPreferences prefs = getSharedPreferences(API_PREFS, MODE_PRIVATE);
        baseUrl.setText(prefs.getString("base_url", ""));
        apiKey.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            apiKey.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        hasStoredCredential = ApiKeyStore.hasUsableCredential(this);
        apiKey.setText("");
        apiKey.setHint(hasStoredCredential ? "已安全保存；留空表示继续使用" : "输入 API 密钥");
        loadCachedModelCatalog(prefs.getString(MODEL_CATALOG, ""));
        model.setText(prefs.getString("model", ""));
        headerName.setText(prefs.getString("header_name", "x-api-key"));
        authMode.setSelection(prefs.getInt("auth_mode", 0));
        allowInsecureHttp.setChecked(prefs.getBoolean("allow_insecure_http", false));
        updateHeaderVisibility();
        authMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { updateHeaderVisibility(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        fetchModels.setOnClickListener(v -> fetchModels());
        findViewById(R.id.codex_save).setOnClickListener(v -> save());
        findViewById(R.id.codex_cancel).setOnClickListener(v -> finish());
    }

    @Override
    protected void onDestroy() {
        modelFetchExecutor.shutdownNow();
        super.onDestroy();
    }

    public static boolean migrateStoredConfig(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(API_PREFS, MODE_PRIVATE);
        String existingUrl = prefs.getString("base_url", "");
        boolean credentialQueryRemoved = ApiEndpoint.hasPotentialCredentialInQuery(existingUrl);
        if (credentialQueryRemoved) {
            prefs.edit().remove("base_url").commit();
            existingUrl = "";
        }
        File legacyEnvironment = new File(
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.codex/palmforge.env");
        boolean hadLegacyEnvironment = legacyEnvironment.exists();
        boolean hadLegacyPlaintext = prefs.contains("api_key");
        CodexRuntimeConfiguration.removeLegacyCredentialFile();
        String key;
        try {
            key = ApiKeyStore.loadOrThrow(context);
        } catch (Exception error) {
            ApiKeyStore.clearLegacyStorage(context);
            return credentialQueryRemoved || hadLegacyEnvironment || hadLegacyPlaintext;
        }
        ApiKeyStore.clearLegacyStorage(context);
        String modelId = prefs.getString("model", "");
        String header = prefs.getString("header_name", "x-api-key");
        int mode = prefs.getInt("auth_mode", 0);
        String url = ApiEndpoint.normalize(existingUrl);
        key = key == null ? "" : key.trim();
        modelId = modelId == null ? "" : modelId.trim();
        header = header == null ? "x-api-key" : header.trim();
        if (mode == 1 && !ApiEndpoint.isSafeCredentialHeaderName(header)) header = "x-api-key";
        boolean legacyCleaned = credentialQueryRemoved || hadLegacyEnvironment || hadLegacyPlaintext;
        if (url.isEmpty() || modelId.isEmpty()
            || !ApiEndpoint.isAllowed(url, prefs.getBoolean("allow_insecure_http", false))) return legacyCleaned;
        if (mode == 2 && !key.isEmpty()) mode = 0;
        boolean needsMigration = prefs.getInt("config_schema", 0) < 4
            || !url.equals(existingUrl)
            || mode != prefs.getInt("auth_mode", 0)
            || !new File(TermuxConstants.TERMUX_HOME_DIR_PATH + "/.codex/config.toml").isFile()
            || new File(TermuxConstants.TERMUX_HOME_DIR_PATH + "/.codex/palmforge.env").exists();
        if (!needsMigration) return legacyCleaned;
        try {
            CodexRuntimeConfiguration.writeDisabled(modelId);
            SharedPreferences.Editor editor = prefs.edit()
                .putString("base_url", url).putString("model", modelId)
                .putString("header_name", header).putInt("auth_mode", mode)
                .remove("api_key").putInt("config_schema", 4)
                .putLong("config_revision", nextRevision(prefs));
            ApiKeyStore.putEncrypted(editor, key);
            if (!editor.commit()) throw new IllegalStateException("无法保存 API 配置");
            if (!ApiKeyStore.clearLegacyStorage(context)) {
                throw new IllegalStateException("无法清理旧版 API 密钥存储");
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void updateHeaderVisibility() {
        headerName.setVisibility(authMode.getSelectedItemPosition() == 1 ? View.VISIBLE : View.GONE);
    }

    private void loadCachedModelCatalog(String serialized) {
        if (serialized == null || serialized.trim().isEmpty()) return;
        SharedPreferences prefs = getSharedPreferences(API_PREFS, MODE_PRIVATE);
        String cachedBaseUrl = prefs.getString(MODEL_CATALOG_BASE_URL, "");
        String currentBaseUrl = ApiEndpoint.normalize(baseUrl.getText().toString());
        if (cachedBaseUrl.isEmpty() || !cachedBaseUrl.equals(currentBaseUrl)) return;
        try {
            applyModelCatalog(ModelCatalogParser.parse(serialized));
        } catch (Exception ignored) {
            getSharedPreferences(API_PREFS, MODE_PRIVATE).edit().remove(MODEL_CATALOG).apply();
        }
    }

    private void applyModelCatalog(ModelCatalogParser.ModelCatalog catalog) {
        List<String> ids = new ArrayList<>();
        for (ModelCatalogParser.ModelDescriptor descriptor : catalog.getModels()) {
            ids.add(descriptor.getId());
        }
        modelAdapter.clear();
        modelAdapter.addAll(ids);
        modelAdapter.notifyDataSetChanged();
    }

    private void fetchModels() {
        if (modelFetchInProgress) return;
        String url = ApiEndpoint.normalize(baseUrl.getText().toString());
        int mode = authMode.getSelectedItemPosition();
        String header = headerName.getText().toString().trim();
        String enteredCredential = apiKey.getText().toString().trim();
        if (url.isEmpty() || ApiEndpoint.hasPotentialCredentialInQuery(url)) {
            Toast.makeText(this, "请先填写有效的 Base URL，不要把密钥放进 URL 参数", Toast.LENGTH_LONG).show();
            return;
        }
        if (!ApiEndpoint.isAllowed(url, allowInsecureHttp.isChecked())) {
            Toast.makeText(this, "远程 API 必须使用 HTTPS；仅本机地址可直接使用 HTTP", Toast.LENGTH_LONG).show();
            return;
        }
        if (mode == 1 && !ApiEndpoint.isSafeCredentialHeaderName(header)) {
            Toast.makeText(this, "请求头名称格式无效", Toast.LENGTH_SHORT).show();
            return;
        }
        if (mode != ApiCredentialProxy.AUTH_NONE && enteredCredential.isEmpty() && !hasStoredCredential) {
            Toast.makeText(this, "请先填写 API 密钥，或选择无鉴权", Toast.LENGTH_SHORT).show();
            return;
        }
        modelFetchInProgress = true;
        fetchModels.setEnabled(false);
        fetchModels.setText("正在拉取…");
        modelFetchStatus.setText("正在连接模型服务…");
        modelFetchStatus.setTextColor(0xff777777);
        boolean allowInsecure = allowInsecureHttp.isChecked();
        modelFetchExecutor.execute(() -> {
            try {
                String response = ApiModelFetcher.fetch(
                    getApplicationContext(), url, allowInsecure, mode, header, enteredCredential);
                ModelCatalogParser.ModelCatalog catalog = ModelCatalogParser.parse(response);
                if (catalog.getModels().isEmpty()) throw new IllegalStateException("empty");
                String serialized = catalog.toJson();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    applyModelCatalog(catalog);
                    getSharedPreferences(API_PREFS, MODE_PRIVATE).edit()
                        .putString(MODEL_CATALOG, serialized)
                        .putString(MODEL_CATALOG_BASE_URL, url).apply();
                    String current = model.getText().toString().trim();
                    String selected = current;
                    if (selected.isEmpty() || !containsModel(catalog, selected)) {
                        selected = catalog.getDefaultModel();
                        if (selected.isEmpty()) selected = catalog.getModels().get(0).getId();
                    }
                    model.setText(selected, false);
                    model.showDropDown();
                    modelFetchStatus.setText("已找到 " + catalog.getModels().size() + " 个模型");
                    modelFetchStatus.setTextColor(0xff2e6b43);
                    Toast.makeText(this, "已找到 " + catalog.getModels().size() + " 个模型", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception error) {
                String detail = "";
                String message = error.getMessage();
                int httpStart = message == null ? -1 : message.indexOf("HTTP ");
                if (httpStart >= 0) {
                    detail = "（" + message.substring(httpStart).trim() + "）";
                } else if (message != null && message.contains("not a supported payload")) {
                    detail = "（返回内容不是模型格式）";
                } else {
                    Throwable cause = error;
                    while (cause != null) {
                        String causeMessage = cause.getMessage();
                        int causeHttpStart = causeMessage == null ? -1 : causeMessage.indexOf("HTTP ");
                        if (causeHttpStart >= 0) {
                            detail = "（" + causeMessage.substring(causeHttpStart).trim() + "）";
                            break;
                        }
                        if (cause instanceof SocketTimeoutException) {
                            detail = "（连接超时）";
                            break;
                        }
                        if (cause instanceof UnknownHostException) {
                            detail = "（无法解析 API 域名）";
                            break;
                        }
                        if (cause instanceof ConnectException) {
                            detail = "（无法连接 API）";
                            break;
                        }
                        if (cause instanceof org.json.JSONException) {
                            detail = "（返回格式不兼容）";
                            break;
                        }
                        cause = cause.getCause();
                    }
                }
                String failureText = "模型拉取失败" + detail + "，可检查 API 地址和密钥，或手动输入模型 ID";
                runOnUiThread(() -> {
                    modelFetchStatus.setText(failureText);
                    modelFetchStatus.setTextColor(0xff8a3324);
                    Toast.makeText(this, failureText, Toast.LENGTH_LONG).show();
                });
            } finally {
                runOnUiThread(() -> {
                    modelFetchInProgress = false;
                    if (!isFinishing()) {
                        fetchModels.setEnabled(true);
                        fetchModels.setText("拉取模型");
                    }
                });
            }
        });
    }

    private static boolean containsModel(ModelCatalogParser.ModelCatalog catalog, String modelId) {
        for (ModelCatalogParser.ModelDescriptor descriptor : catalog.getModels()) {
            if (descriptor.getId().equals(modelId)) return true;
        }
        return false;
    }

    private void save() {
        String url = ApiEndpoint.normalize(baseUrl.getText().toString());
        String key = apiKey.getText().toString().trim();
        String modelId = model.getText().toString().trim();
        String header = headerName.getText().toString().trim();
        int mode = authMode.getSelectedItemPosition();
        if (url.isEmpty() || modelId.isEmpty()) {
            Toast.makeText(this, "\u8bf7\u586b\u5199 Base URL \u548c\u6a21\u578b\u540d\u79f0", Toast.LENGTH_SHORT).show();
            return;
        }
        if (ApiEndpoint.hasPotentialCredentialInQuery(url)) {
            Toast.makeText(this, "Base URL 查询参数中疑似包含密钥，请改用下方加密密钥字段",
                Toast.LENGTH_LONG).show();
            return;
        }
        if (!ApiEndpoint.isAllowed(url, allowInsecureHttp.isChecked())) {
            Toast.makeText(this, "远程 API 必须使用 HTTPS；仅本机地址可直接使用 HTTP", Toast.LENGTH_LONG).show();
            return;
        }
        if (mode == 1 && !ApiEndpoint.isSafeCredentialHeaderName(header)) {
            Toast.makeText(this, "请求头名称格式无效", Toast.LENGTH_SHORT).show();
            return;
        }
        if (mode != 2 && key.isEmpty()) {
            if (!hasStoredCredential) {
                Toast.makeText(this, "\u8bf7\u586b\u5199 API \u5bc6\u94a5\uff0c\u6216\u660e\u786e\u9009\u62e9\u65e0\u9274\u6743", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                key = ApiKeyStore.loadOrThrow(this);
            } catch (Exception error) {
                Toast.makeText(this, "已保存的 API 密钥无法解密，请重新输入", Toast.LENGTH_LONG).show();
                return;
            }
        }
        boolean bearerCorrected = mode == 2 && !key.isEmpty();
        if (bearerCorrected) mode = 0;
        try {
            CodexRuntimeConfiguration.writeDisabled(modelId);
            SharedPreferences prefs = getSharedPreferences(API_PREFS, MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit()
                .putString("base_url", url).putString("model", modelId)
                .putString("header_name", header).putInt("auth_mode", mode)
                .putBoolean("allow_insecure_http", allowInsecureHttp.isChecked())
                .remove("api_key").putInt("config_schema", 4)
                .putLong("config_revision", nextRevision(prefs));
            ApiKeyStore.putEncrypted(editor, key);
            if (!editor.commit()) throw new IllegalStateException("无法保存 API 配置");
            if (!ApiKeyStore.clearLegacyStorage(this)) {
                throw new IllegalStateException("无法清理旧版 API 密钥存储");
            }
            getSharedPreferences(CONTROL_PREFS, MODE_PRIVATE).edit()
                .putString("selected_model", modelId).apply();
            Toast.makeText(this, bearerCorrected
                ? "\u68c0\u6d4b\u5230\u5df2\u586b\u5bc6\u94a5\uff0c\u5df2\u81ea\u52a8\u6539\u7528 Bearer Token \u5e76\u91cd\u65b0\u8fde\u63a5"
                : "\u914d\u7f6e\u5df2\u4fdd\u5b58\uff0c\u6b63\u5728\u91cd\u65b0\u8fde\u63a5 PalmForge", Toast.LENGTH_LONG).show();
            finish();
        } catch (Exception e) {
            Toast.makeText(this, "\u4fdd\u5b58\u5931\u8d25: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static long nextRevision(SharedPreferences prefs) {
        return Math.max(System.currentTimeMillis(), prefs.getLong("config_revision", 0L) + 1L);
    }
}
