package app.pforge.app.codex.config;

import android.system.Os;

import app.pforge.app.codex.security.ApiCredentialProxy;
import app.pforge.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;

public final class CodexRuntimeConfiguration {
    private static final String DISABLED_PROXY_BASE_URL = "http://127.0.0.1:1/palmforge";

    private CodexRuntimeConfiguration() {
    }

    public static void writeDisabled(String modelId) throws Exception {
        write(modelId, DISABLED_PROXY_BASE_URL);
    }

    public static void writeForProxy(String modelId, String proxyBaseUrl) throws Exception {
        URI endpoint = URI.create(proxyBaseUrl);
        if (!"http".equalsIgnoreCase(endpoint.getScheme())
            || !ApiEndpoint.isLoopbackHost(endpoint.getHost())) {
            throw new IllegalArgumentException("Runtime API proxy must use loopback HTTP");
        }
        write(modelId, proxyBaseUrl);
    }

    public static boolean removeLegacyCredentialFile() {
        File legacyEnvironment = new File(
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.codex/palmforge.env");
        return !legacyEnvironment.exists() || legacyEnvironment.delete();
    }

    static String render(String modelId, String proxyBaseUrl) {
        String model = modelId == null ? "" : modelId.trim();
        if (model.isEmpty()) throw new IllegalArgumentException("Model is missing");
        StringBuilder toml = new StringBuilder();
        toml.append("model = ").append(TomlStrings.quote(model)).append("\n");
        toml.append("model_provider = \"palmforge\"\n");
        toml.append("approval_policy = \"on-request\"\n");
        toml.append("sandbox_mode = \"danger-full-access\"\n\n");
        toml.append("[model_providers.palmforge]\n");
        toml.append("name = \"PalmForge local credential proxy\"\n");
        toml.append("base_url = ").append(TomlStrings.quote(proxyBaseUrl)).append("\n");
        toml.append("wire_api = \"responses\"\n");
        toml.append("requires_openai_auth = false\n");
        toml.append("env_key = ")
            .append(TomlStrings.quote(ApiCredentialProxy.TOKEN_ENVIRONMENT_VARIABLE)).append("\n");
        toml.append("request_max_retries = 4\n");
        toml.append("stream_max_retries = 8\n");
        toml.append("stream_idle_timeout_ms = 120000\n");
        toml.append("\n[shell_environment_policy]\n");
        toml.append("inherit = \"all\"\n");
        toml.append("exclude = [")
            .append(TomlStrings.quote(ApiCredentialProxy.TOKEN_ENVIRONMENT_VARIABLE)).append("]\n");
        return toml.toString();
    }

    private static void write(String modelId, String proxyBaseUrl) throws Exception {
        File codexDirectory = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".codex");
        File workspace = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, "workspace");
        if (!codexDirectory.isDirectory() && !codexDirectory.mkdirs()) {
            throw new IllegalStateException("Cannot create Codex configuration directory");
        }
        if (!workspace.isDirectory() && !workspace.mkdirs()) {
            throw new IllegalStateException("Cannot create workspace directory");
        }
        writePrivate(new File(codexDirectory, "config.toml"), render(modelId, proxyBaseUrl));
        if (!removeLegacyCredentialFile()) {
            throw new IllegalStateException("Cannot delete legacy plaintext credential file");
        }
    }

    private static void writePrivate(File file, String value) throws Exception {
        File temporary = File.createTempFile(file.getName() + ".", ".tmp", file.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(temporary, false)) {
                output.write(value.getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            Os.chmod(temporary.getAbsolutePath(), 0600);
            Os.rename(temporary.getAbsolutePath(), file.getAbsolutePath());
            Os.chmod(file.getAbsolutePath(), 0600);
        } finally {
            temporary.delete();
        }
    }
}
