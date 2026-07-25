package app.pforge.app.codex.security;

import app.pforge.app.codex.config.ApiEndpoint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Forwards Responses API traffic without exposing the provider credential to Codex. */
public final class ApiCredentialProxy implements AutoCloseable {
    public static final int AUTH_BEARER = 0;
    public static final int AUTH_CUSTOM_HEADER = 1;
    public static final int AUTH_NONE = 2;
    public static final int WIRE_AUTO = 0;
    public static final int WIRE_RESPONSES = 1;
    public static final int WIRE_CHAT = 2;
    public static final String TOKEN_ENVIRONMENT_VARIABLE = "PALMFORGE_PROXY_TOKEN";

    private static final String PATH_PREFIX = "/palmforge";
    private static final int MAX_HEADER_LINE_BYTES = 16 * 1024;
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final long MAX_REQUEST_BODY_BYTES = 64L * 1024L * 1024L;
    private static final int SOCKET_TIMEOUT_MILLIS = 30_000;
    private static final int UPSTREAM_CONNECT_TIMEOUT_MILLIS = 30_000;
    private static final int UPSTREAM_READ_TIMEOUT_MILLIS = 125_000;
    private static final long MAX_MODEL_RESPONSE_BYTES = 2L * 1024L * 1024L;
    private static final long MAX_ERROR_RESPONSE_BYTES = 2L * 1024L * 1024L;
    private static final long MAX_TRANSLATED_RESPONSE_BYTES = 64L * 1024L * 1024L;
    private static final Set<String> HOP_BY_HOP_HEADERS = new HashSet<>(Arrays.asList(
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "proxy-connection",
        "te",
        "trailer",
        "transfer-encoding",
        "upgrade"
    ));

    private static final class Header {
        final String name;
        final String value;

        Header(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    private static final class Request {
        final String method;
        final String target;
        final List<Header> headers;
        final long contentLength;
        final boolean chunked;

        Request(String method, String target, List<Header> headers, long contentLength, boolean chunked) {
            this.method = method;
            this.target = target;
            this.headers = headers;
            this.contentLength = contentLength;
            this.chunked = chunked;
        }
    }

    static final class RequestFailure extends Exception {
        final int status;

        RequestFailure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static final class UpstreamStatusFailure extends IOException {
        final int status;

        UpstreamStatusFailure(int status) {
            super("Model list request failed");
            this.status = status;
        }
    }

    private static final class InvalidModelResponseFailure extends IOException {
        InvalidModelResponseFailure() {
            super("Model list response is not a supported payload");
        }
    }

    private final String remoteBaseUrl;
    private final int authMode;
    private final int wireMode;
    private final String credentialHeader;
    private final char[] credential;
    private final String sessionToken;
    private final ServerSocket serverSocket;
    private final Thread acceptThread;
    private final ThreadPoolExecutor workers;
    private final Set<Socket> sockets = Collections.synchronizedSet(new HashSet<>());
    private final Set<HttpURLConnection> upstreamConnections =
        Collections.synchronizedSet(new HashSet<>());
    private volatile boolean closed;

    private ApiCredentialProxy(
        String remoteBaseUrl,
        int authMode,
        String credentialHeader,
        String credential,
        int wireMode
    ) throws IOException {
        this.remoteBaseUrl = remoteBaseUrl;
        this.authMode = authMode;
        this.wireMode = wireMode;
        this.credentialHeader = credentialHeader;
        this.credential = credential.toCharArray();
        this.sessionToken = randomToken();
        this.serverSocket = new ServerSocket();
        this.serverSocket.setReuseAddress(false);
        this.serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16);
        AtomicInteger workerId = new AtomicInteger();
        this.workers = new ThreadPoolExecutor(
            2,
            8,
            30L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16),
            runnable -> new Thread(runnable, "palmforge-api-proxy-worker-" + workerId.incrementAndGet()),
            (runnable, executor) -> {
                if (runnable instanceof SocketTask) ((SocketTask) runnable).closeSocket();
            });
        this.acceptThread = new Thread(this::acceptLoop, "palmforge-api-proxy");
        this.acceptThread.start();
    }

    public static ApiCredentialProxy start(
        String remoteBaseUrl,
        boolean allowInsecureRemote,
        int authMode,
        String credentialHeader,
        String credential
    ) throws IOException {
        return start(
            remoteBaseUrl,
            allowInsecureRemote,
            authMode,
            credentialHeader,
            credential,
            WIRE_AUTO);
    }

    public static ApiCredentialProxy start(
        String remoteBaseUrl,
        boolean allowInsecureRemote,
        int authMode,
        String credentialHeader,
        String credential,
        int wireMode
    ) throws IOException {
        String normalized = ApiEndpoint.normalize(remoteBaseUrl);
        if (!ApiEndpoint.isAllowed(normalized, allowInsecureRemote)) {
            throw new IllegalArgumentException("Remote API endpoint is not allowed");
        }
        if (authMode < AUTH_BEARER || authMode > AUTH_NONE) {
            throw new IllegalArgumentException("Unsupported API authentication mode");
        }
        String key = credential == null ? "" : credential;
        if (authMode != AUTH_NONE && key.isEmpty()) {
            throw new IllegalArgumentException("API credential is missing");
        }
        String header = credentialHeader == null ? "" : credentialHeader.trim();
        if (authMode == AUTH_CUSTOM_HEADER && !ApiEndpoint.isSafeCredentialHeaderName(header)) {
            throw new IllegalArgumentException("Custom credential header is not safe");
        }
        if (wireMode < WIRE_AUTO || wireMode > WIRE_CHAT) {
            throw new IllegalArgumentException("Unsupported API wire mode");
        }
        return new ApiCredentialProxy(normalized, authMode, header, key, wireMode);
    }

    public String getLocalBaseUrl() {
        return "http://localhost:" + serverSocket.getLocalPort() + PATH_PREFIX;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public String fetchModelList() throws IOException {
        IOException lastFailure = null;
        int lastStatus = 0;
        String[] paths = {"/models", "/models/list", "/model/list"};
        for (String path : paths) {
            try {
                return fetchModelPath(path);
            } catch (UpstreamStatusFailure failure) {
                lastFailure = failure;
                lastStatus = failure.status;
                if (failure.status != 401 && failure.status != 403
                    && failure.status != 404 && failure.status != 405) {
                    throw new IOException(
                        "Model list request failed with HTTP " + failure.status, failure);
                }
            } catch (InvalidModelResponseFailure failure) {
                lastFailure = failure;
            }
        }
        if (lastFailure != null) {
            if (lastStatus == 0) {
                throw new IOException(lastFailure.getMessage(), lastFailure);
            }
            throw new IOException("Model list request failed with HTTP " + lastStatus, lastFailure);
        }
        throw new IOException("Model list request failed");
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        Arrays.fill(credential, '\0');
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        acceptThread.interrupt();
        HttpURLConnection[] upstream;
        synchronized (upstreamConnections) {
            upstream = upstreamConnections.toArray(new HttpURLConnection[0]);
        }
        for (HttpURLConnection connection : upstream) connection.disconnect();
        for (Runnable pending : workers.shutdownNow()) {
            if (pending instanceof SocketTask) ((SocketTask) pending).closeSocket();
        }
        Socket[] active;
        synchronized (sockets) {
            active = sockets.toArray(new Socket[0]);
        }
        for (Socket socket : active) closeSocket(socket);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket socket = serverSocket.accept();
                socket.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
                sockets.add(socket);
                workers.execute(new SocketTask(socket));
            } catch (SocketException error) {
                if (!closed) close();
                return;
            } catch (IOException error) {
                if (!closed) continue;
                return;
            }
        }
    }

    private final class SocketTask implements Runnable {
        private final Socket socket;

        SocketTask(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            try {
                handle(socket);
            } finally {
                sockets.remove(socket);
            }
        }

        void closeSocket() {
            sockets.remove(socket);
            ApiCredentialProxy.closeSocket(socket);
        }
    }

    private void handle(Socket socket) {
        try (Socket local = socket;
             InputStream input = local.getInputStream();
             OutputStream output = local.getOutputStream()) {
            Request request;
            try {
                request = readRequest(input);
                validateRequest(request);
            } catch (RequestFailure failure) {
                sendError(output, failure.status, failure.getMessage());
                return;
            }
            forward(request, input, output, local);
        } catch (IOException ignored) {
        }
    }

    private Request readRequest(InputStream input) throws IOException, RequestFailure {
        String requestLine = readLine(input, MAX_HEADER_LINE_BYTES);
        if (requestLine == null) throw new RequestFailure(400, "Empty request");
        String[] requestParts = requestLine.split(" ", 3);
        if (requestParts.length != 3 || !requestParts[2].startsWith("HTTP/1.")) {
            throw new RequestFailure(400, "Malformed request line");
        }
        String method = requestParts[0];
        if (!isToken(method)) throw new RequestFailure(400, "Malformed HTTP method");

        List<Header> headers = new ArrayList<>();
        int totalHeaderBytes = requestLine.length();
        while (true) {
            String line = readLine(input, MAX_HEADER_LINE_BYTES);
            if (line == null) throw new RequestFailure(400, "Incomplete request headers");
            totalHeaderBytes += line.length() + 2;
            if (totalHeaderBytes > MAX_HEADER_BYTES) throw new RequestFailure(431, "Request headers are too large");
            if (line.isEmpty()) break;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new RequestFailure(400, "Malformed request header");
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (!ApiEndpoint.isValidHeaderName(name) || containsControlCharacter(value)) {
                throw new RequestFailure(400, "Malformed request header");
            }
            headers.add(new Header(name, value));
        }

        long contentLength = -1L;
        boolean chunked = false;
        for (Header header : headers) {
            if ("content-length".equalsIgnoreCase(header.name)) {
                long parsed;
                try {
                    parsed = Long.parseLong(header.value);
                } catch (NumberFormatException error) {
                    throw new RequestFailure(400, "Invalid Content-Length");
                }
                if (parsed < 0L || parsed > MAX_REQUEST_BODY_BYTES) {
                    throw new RequestFailure(413, "Request body is too large");
                }
                if (contentLength >= 0L && contentLength != parsed) {
                    throw new RequestFailure(400, "Conflicting Content-Length values");
                }
                contentLength = parsed;
            } else if ("transfer-encoding".equalsIgnoreCase(header.name)) {
                chunked = "chunked".equalsIgnoreCase(header.value.trim());
                if (!chunked) throw new RequestFailure(400, "Unsupported Transfer-Encoding");
            }
        }
        if (chunked && contentLength >= 0L) throw new RequestFailure(400, "Ambiguous request body framing");
        return new Request(method, requestParts[1], headers, contentLength, chunked);
    }

    private void validateRequest(Request request) throws RequestFailure {
        URI target;
        try {
            target = URI.create(request.target);
        } catch (IllegalArgumentException error) {
            throw new RequestFailure(400, "Malformed request target");
        }
        boolean responsePath = isAllowedResponsePath(target);
        boolean modelPath = isAllowedModelPath(target);
        if (target.isAbsolute() || target.getRawAuthority() != null || !responsePath && !modelPath) {
            throw new RequestFailure(404, "Unsupported API path");
        }
        String authorization = firstHeader(request.headers, "authorization");
        if (!matchesBearerToken(authorization, sessionToken)) {
            throw new RequestFailure(403, "Invalid local proxy token");
        }
        if (responsePath && !"POST".equals(request.method)) {
            throw new RequestFailure(405, "Only POST is supported");
        }
        if (modelPath && !"GET".equals(request.method)) {
            throw new RequestFailure(405, "Only GET is supported");
        }
        if (modelPath && (request.contentLength > 0L || request.chunked)) {
            throw new RequestFailure(400, "Model list request must not have a body");
        }
    }

    private static final class AttemptResult {
        final boolean delivered;
        final int status;
        final byte[] body;
        final HttpURLConnection connection;
        final String failureMessage;

        private AttemptResult(
            boolean delivered,
            int status,
            byte[] body,
            HttpURLConnection connection,
            String failureMessage
        ) {
            this.delivered = delivered;
            this.status = status;
            this.body = body;
            this.connection = connection;
            this.failureMessage = failureMessage;
        }

        static AttemptResult delivered() {
            return new AttemptResult(true, 200, null, null, "");
        }

        static AttemptResult httpFailure(int status, byte[] body, HttpURLConnection connection) {
            return new AttemptResult(false, status, body, connection, "");
        }

        static AttemptResult transportFailure(String message) {
            return new AttemptResult(false, 502, null, null, message);
        }
    }

    private static final class StreamToolCall {
        final int sourceIndex;
        final int outputIndex;
        String id;
        String name = "";
        String arguments = "";

        StreamToolCall(int sourceIndex, int outputIndex, String id) {
            this.sourceIndex = sourceIndex;
            this.outputIndex = outputIndex;
            this.id = id;
        }
    }

    private final class ChatStreamState {
        final String model;
        final String responseId = "resp_" + System.currentTimeMillis();
        final StringBuilder content = new StringBuilder();
        final StringBuilder reasoning = new StringBuilder();
        final Map<Integer, StreamToolCall> toolCalls = new TreeMap<>();
        final Map<Integer, JSONObject> outputItems = new TreeMap<>();
        int nextOutputIndex;
        int messageOutputIndex = -1;

        ChatStreamState(String model) {
            this.model = model == null ? "" : model;
        }

        void accept(JSONObject event, OutputStream output) throws Exception {
            JSONObject choice = firstChoice(event.optJSONArray("choices"));
            if (choice == null) return;
            JSONObject delta = choice.optJSONObject("delta");
            if (delta == null) delta = choice.optJSONObject("message");
            if (delta == null) return;

            String reasoningDelta = firstString(delta, "reasoning_content", "reasoning");
            if (!reasoningDelta.isEmpty()) reasoning.append(reasoningDelta);

            String textDelta = stringValue(delta.opt("content"));
            if (!textDelta.isEmpty()) {
                if (messageOutputIndex < 0) {
                    messageOutputIndex = nextOutputIndex++;
                    JSONObject item = new JSONObject()
                        .put("type", "message")
                        .put("role", "assistant")
                        .put("content", new JSONArray())
                        .put("status", "in_progress");
                    outputItems.put(messageOutputIndex, item);
                    writeSseEvent(output, new JSONObject()
                        .put("type", "response.output_item.added")
                        .put("output_index", messageOutputIndex)
                        .put("item", item));
                    writeSseEvent(output, new JSONObject()
                        .put("type", "response.content_part.added")
                        .put("output_index", messageOutputIndex)
                        .put("content_index", 0)
                        .put("part", new JSONObject().put("type", "output_text").put("text", "")));
                }
                content.append(textDelta);
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_text.delta")
                    .put("output_index", messageOutputIndex)
                    .put("content_index", 0)
                    .put("delta", textDelta));
            }

            JSONArray deltas = delta.optJSONArray("tool_calls");
            if (deltas != null) {
                for (int index = 0; index < deltas.length(); index++) {
                    JSONObject toolDelta = deltas.optJSONObject(index);
                    if (toolDelta == null) continue;
                    int sourceIndex = toolDelta.has("index")
                        ? toolDelta.optInt("index", index) : index;
                    StreamToolCall call = toolCalls.get(sourceIndex);
                    if (call == null) {
                        String callId = stringValue(toolDelta.opt("id"));
                        if (callId.isEmpty()) callId = "call_" + System.currentTimeMillis() + "_" + sourceIndex;
                        call = new StreamToolCall(sourceIndex, nextOutputIndex++, callId);
                        toolCalls.put(sourceIndex, call);
                        JSONObject item = new JSONObject()
                            .put("type", "function_call")
                            .put("call_id", call.id)
                            .put("name", "")
                            .put("arguments", "")
                            .put("status", "in_progress");
                        outputItems.put(call.outputIndex, item);
                        writeSseEvent(output, new JSONObject()
                            .put("type", "response.output_item.added")
                            .put("output_index", call.outputIndex)
                            .put("item", item));
                    } else if (!stringValue(toolDelta.opt("id")).isEmpty()) {
                        call.id = stringValue(toolDelta.opt("id"));
                    }
                    JSONObject function = toolDelta.optJSONObject("function");
                    if (function != null) {
                        String name = stringValue(function.opt("name"));
                        if (!name.isEmpty()) {
                            call.name = name;
                            outputItems.get(call.outputIndex).put("name", name);
                        }
                        String argumentDelta = stringValue(function.opt("arguments"));
                        if (!argumentDelta.isEmpty()) {
                            call.arguments += argumentDelta;
                            writeSseEvent(output, new JSONObject()
                                .put("type", "response.function_call_arguments.delta")
                                .put("output_index", call.outputIndex)
                                .put("item_id", call.id)
                                .put("delta", argumentDelta));
                        }
                    }
                }
            }
        }

        void finish(OutputStream output) throws Exception {
            JSONObject message = messageOutputIndex < 0 ? null : outputItems.get(messageOutputIndex);
            if (message != null) {
                JSONArray parts = new JSONArray().put(new JSONObject()
                    .put("type", "output_text")
                    .put("text", content.toString()));
                message.put("content", parts).put("status", "completed");
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_text.done")
                    .put("output_index", messageOutputIndex)
                    .put("content_index", 0)
                    .put("text", content.toString()));
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.content_part.done")
                    .put("output_index", messageOutputIndex)
                    .put("content_index", 0)
                    .put("part", parts.getJSONObject(0)));
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_item.done")
                    .put("output_index", messageOutputIndex)
                    .put("item", message));
            }
            for (StreamToolCall call : toolCalls.values()) {
                JSONObject item = outputItems.get(call.outputIndex);
                item.put("call_id", call.id)
                    .put("name", call.name)
                    .put("arguments", call.arguments)
                    .put("status", "completed");
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.function_call_arguments.done")
                    .put("output_index", call.outputIndex)
                    .put("item_id", call.id)
                    .put("arguments", call.arguments));
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_item.done")
                    .put("output_index", call.outputIndex)
                    .put("item", item));
            }
            if (reasoning.length() > 0) {
                int index = nextOutputIndex++;
                JSONObject item = new JSONObject()
                    .put("type", "reasoning")
                    .put("id", "rs_" + System.currentTimeMillis())
                    .put("summary", new JSONArray())
                    .put("content", new JSONArray().put(new JSONObject()
                        .put("type", "reasoning_text")
                        .put("text", reasoning.toString())));
                outputItems.put(index, item);
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_item.added")
                    .put("output_index", index)
                    .put("item", item));
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_item.done")
                    .put("output_index", index)
                    .put("item", item));
            }
            JSONArray outputItemsArray = new JSONArray();
            for (JSONObject item : outputItems.values()) {
                if (item != null) outputItemsArray.put(item);
            }
            writeSseEvent(output, new JSONObject()
                .put("type", "response.completed")
                .put("response", new JSONObject()
                    .put("id", responseId)
                    .put("object", "response")
                    .put("status", "completed")
                    .put("model", model)
                    .put("output", outputItemsArray)));
        }
    }

    private void forward(
        Request request,
        InputStream clientInput,
        OutputStream clientOutput,
        Socket clientSocket
    ) throws IOException {
        byte[] requestBody;
        try {
            requestBody = readRequestBody(request, clientInput);
        } catch (RequestFailure failure) {
            sendError(clientOutput, failure.status, failure.getMessage());
            return;
        }

        boolean responseRequest = isResponsesRootRequest(request.target);
        if (!responseRequest || wireMode == WIRE_RESPONSES) {
            URI target;
            try {
                target = buildForwardUri(remoteBaseUrl, request.target);
            } catch (RequestFailure failure) {
                sendError(clientOutput, failure.status, failure.getMessage());
                return;
            }
            AttemptResult result = performAttempt(
                request, requestBody, target, false, false, clientOutput, clientInput, clientSocket);
            if (!result.delivered) writeAttemptFailure(result, clientOutput);
            closeAttempt(result);
            return;
        }

        AttemptResult responsesAttempt = null;
        if (wireMode == WIRE_AUTO) {
            URI responsesTarget;
            try {
                responsesTarget = buildForwardUri(remoteBaseUrl, request.target);
            } catch (RequestFailure failure) {
                sendError(clientOutput, failure.status, failure.getMessage());
                return;
            }
            responsesAttempt = performAttempt(
                request, requestBody, responsesTarget,
                false, false, clientOutput, clientInput, clientSocket);
            if (responsesAttempt.delivered) return;
            if (!shouldTryChatFallback(responsesAttempt)) {
                writeAttemptFailure(responsesAttempt, clientOutput);
                closeAttempt(responsesAttempt);
                return;
            }
            closeAttempt(responsesAttempt);
        }

        byte[] chatBody;
        try {
            chatBody = ResponsesChatTranslator.toChatRequestBytes(requestBody);
        } catch (Exception error) {
            sendError(clientOutput, 400, "无法转换 Responses 请求：" + safeMessage(error));
            return;
        }
        String model = requestModel(requestBody);
        URI chatTarget;
        try {
            chatTarget = buildForwardUri(remoteBaseUrl, request.target, "/chat/completions");
        } catch (RequestFailure failure) {
            sendError(clientOutput, failure.status, failure.getMessage());
            return;
        }
        AttemptResult chatAttempt = performAttempt(
            request,
            chatBody,
            chatTarget,
            true,
            requestBodyContainsStream(requestBody),
            clientOutput,
            clientInput,
            clientSocket,
            model);
        if (!chatAttempt.delivered) writeAttemptFailure(chatAttempt, clientOutput);
        closeAttempt(chatAttempt);
    }

    private AttemptResult performAttempt(
        Request request,
        byte[] body,
        URI target,
        boolean chatMode,
        boolean stream,
        OutputStream clientOutput,
        InputStream clientInput,
        Socket clientSocket
    ) {
        return performAttempt(
            request, body, target, chatMode, stream, clientOutput, clientInput, clientSocket, "");
    }

    private AttemptResult performAttempt(
        Request request,
        byte[] body,
        URI target,
        boolean chatMode,
        boolean stream,
        OutputStream clientOutput,
        InputStream clientInput,
        Socket clientSocket,
        String model
    ) {
        HttpURLConnection connection = null;
        ClientDisconnectWatcher disconnectWatcher = null;
        boolean keepConnection = false;
        try {
            connection = openUpstream(request, body, target);
            clientSocket.setSoTimeout(1000);
            disconnectWatcher = new ClientDisconnectWatcher(clientInput, connection);
            disconnectWatcher.start();
            int responseCode = connection.getResponseCode();
            if (responseCode >= 400) {
                byte[] errorBody = readResponseBody(connection.getErrorStream(), MAX_ERROR_RESPONSE_BYTES);
                keepConnection = true;
                return AttemptResult.httpFailure(responseCode, errorBody, connection);
            }

            InputStream upstreamInput = connection.getInputStream();
            if (chatMode) {
                if (stream && isEventStream(connection.getContentType())) {
                    streamChatResponse(upstreamInput, clientOutput, model);
                } else {
                    byte[] responseBody = readResponseBody(upstreamInput, MAX_TRANSLATED_RESPONSE_BYTES);
                    JSONObject response = ResponsesChatTranslator.chatResponseToResponses(
                        new JSONObject(new String(responseBody, StandardCharsets.UTF_8)), model);
                    if (stream) sendSyntheticStreamingResponse(clientOutput, response);
                    else writeJsonResponse(clientOutput, responseCode, response.toString().getBytes(StandardCharsets.UTF_8));
                }
            } else {
                writeResponseHead(clientOutput, connection, responseCode);
                if (upstreamInput != null) {
                    try (InputStream response = upstreamInput) {
                        copy(response, clientOutput, Long.MAX_VALUE);
                    }
                }
            }
            clientOutput.flush();
            return AttemptResult.delivered();
        } catch (Exception error) {
            return AttemptResult.transportFailure(safeMessage(error));
        } finally {
            if (disconnectWatcher != null) disconnectWatcher.close();
            if (!keepConnection && connection != null) closeConnection(connection);
        }
    }

    private HttpURLConnection openUpstream(Request request, byte[] body, URI target) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) target.toURL().openConnection();
        upstreamConnections.add(connection);
        connection.setConnectTimeout(UPSTREAM_CONNECT_TIMEOUT_MILLIS);
        connection.setReadTimeout(UPSTREAM_READ_TIMEOUT_MILLIS);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(request.method);
        connection.setDoInput(true);
        connection.setUseCaches(false);

        Set<String> connectionHeaders = connectionHeaderTokens(request.headers);
        for (Header header : request.headers) {
            String lowerName = header.name.toLowerCase(Locale.ROOT);
            if (shouldStripRequestHeader(lowerName, connectionHeaders)) continue;
            connection.addRequestProperty(header.name, header.value);
        }
        connection.setRequestProperty("Accept-Encoding", "identity");
        addRemoteCredential(connection);

        if (body != null && body.length > 0) {
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream upstreamOutput = connection.getOutputStream()) {
                upstreamOutput.write(body);
            }
        }
        return connection;
    }

    private byte[] readRequestBody(Request request, InputStream input) throws IOException, RequestFailure {
        if (!request.chunked && request.contentLength <= 0L) return new byte[0];
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (request.chunked) copyChunkedBody(input, output);
        else copyExactly(input, output, request.contentLength);
        return output.toByteArray();
    }

    private void writeAttemptFailure(AttemptResult result, OutputStream output) {
        try {
            if (result.connection != null) {
                writeResponseHead(output, result.connection, result.status);
                if (result.body != null) output.write(result.body);
                output.flush();
            } else {
                sendError(output, 502, "上游 API 连接失败：" + result.failureMessage);
            }
        } catch (IOException error) {
            sendError(output, 502, "上游 API 连接失败");
        }
    }

    private void closeAttempt(AttemptResult result) {
        if (result == null || result.connection == null) return;
        closeConnection(result.connection);
    }

    private void closeConnection(HttpURLConnection connection) {
        upstreamConnections.remove(connection);
        connection.disconnect();
    }

    private boolean shouldTryChatFallback(AttemptResult result) {
        if (result == null) return false;
        if (result.connection == null) return true;
        return result.status != 401 && result.status != 403 && result.status != 429;
    }

    private static boolean isResponsesRootRequest(String target) {
        try {
            return "/responses".equals(safeProxySuffix(URI.create(target)));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean requestBodyContainsStream(byte[] body) {
        try {
            return new JSONObject(new String(body, StandardCharsets.UTF_8)).optBoolean("stream", false);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String requestModel(byte[] body) {
        try {
            return stringValue(new JSONObject(new String(body, StandardCharsets.UTF_8)).opt("model"));
        } catch (Exception ignored) {
            return "";
        }
    }

    private static byte[] readResponseBody(InputStream input, long limit) throws IOException {
        if (input == null) return new byte[0];
        try (InputStream response = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            copy(response, output, limit);
            return output.toByteArray();
        }
    }

    private static boolean isEventStream(String contentType) {
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");
    }

    private void streamChatResponse(InputStream input, OutputStream output, String model) throws Exception {
        writeSseHead(output);
        ChatStreamState state = new ChatStreamState(model);
        writeSseEvent(output, new JSONObject()
            .put("type", "response.created")
            .put("response", new JSONObject()
                .put("id", state.responseId)
                .put("object", "response")
                .put("status", "in_progress")
                .put("model", model == null ? "" : model)
                .put("output", new JSONArray())));

        byte[] buffer = new byte[8192];
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int read;
        while ((read = input.read(buffer)) >= 0) {
            for (int index = 0; index < read; index++) {
                byte value = buffer[index];
                if (value == '\n') {
                    processSseLine(line, state, output);
                    line.reset();
                } else if (value != '\r') {
                    line.write(value);
                }
            }
        }
        if (line.size() > 0) processSseLine(line, state, output);
        state.finish(output);
        output.flush();
    }

    private static void processSseLine(
        ByteArrayOutputStream line,
        ChatStreamState state,
        OutputStream output
    ) throws Exception {
        String value = new String(line.toByteArray(), StandardCharsets.UTF_8);
        if (!value.startsWith("data:")) return;
        String data = value.substring(5).trim();
        if (data.isEmpty() || "[DONE]".equals(data)) return;
        try {
            state.accept(new JSONObject(data), output);
        } catch (RuntimeException ignored) {
        }
    }

    private static void sendSyntheticStreamingResponse(OutputStream output, JSONObject response)
        throws Exception {
        writeSseHead(output);
        JSONObject created = new JSONObject()
            .put("type", "response.created")
            .put("response", new JSONObject()
                .put("id", response.optString("id", "resp_" + System.currentTimeMillis()))
                .put("object", "response")
                .put("status", "in_progress")
                .put("model", response.optString("model", ""))
                .put("output", new JSONArray()));
        writeSseEvent(output, created);
        JSONArray items = response.optJSONArray("output");
        if (items != null) {
            for (int index = 0; index < items.length(); index++) {
                JSONObject item = items.optJSONObject(index);
                if (item == null) continue;
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_item.added")
                    .put("output_index", index)
                    .put("item", item));
                writeSseEvent(output, new JSONObject()
                    .put("type", "response.output_item.done")
                    .put("output_index", index)
                    .put("item", item));
            }
        }
        writeSseEvent(output, new JSONObject()
            .put("type", "response.completed")
            .put("response", response));
        output.flush();
    }

    private static void writeSseHead(OutputStream output) throws IOException {
        writeAscii(output, "HTTP/1.1 200 OK\r\n");
        writeAscii(output, "Content-Type: text/event-stream; charset=utf-8\r\n");
        writeAscii(output, "Cache-Control: no-cache\r\n");
        writeAscii(output, "Connection: close\r\n\r\n");
    }

    private static void writeSseEvent(OutputStream output, JSONObject event) throws IOException {
        writeAscii(output, "data: " + event.toString() + "\n\n");
        output.flush();
    }

    private static void writeJsonResponse(OutputStream output, int status, byte[] body) throws IOException {
        String reason = status == 201 ? "Created" : "OK";
        writeAscii(output, "HTTP/1.1 " + status + " " + reason + "\r\n");
        writeAscii(output, "Content-Type: application/json; charset=utf-8\r\n");
        writeAscii(output, "Content-Length: " + body.length + "\r\n");
        writeAscii(output, "Connection: close\r\n\r\n");
        output.write(body);
    }

    private static JSONObject firstChoice(JSONArray choices) {
        return choices == null || choices.length() == 0 ? null : choices.optJSONObject(0);
    }

    private static String firstString(JSONObject value, String... keys) {
        if (value == null) return "";
        for (String key : keys) {
            String text = stringValue(value.opt(key));
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    private static String stringValue(Object value) {
        if (value == null || value == JSONObject.NULL) return "";
        return value instanceof String ? (String) value : String.valueOf(value);
    }

    private static String safeMessage(Throwable error) {
        if (error == null) return "Unknown error";
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    private static final class ClientDisconnectWatcher implements AutoCloseable, Runnable {
        private final InputStream clientInput;
        private final HttpURLConnection upstream;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final Thread thread;

        ClientDisconnectWatcher(InputStream clientInput, HttpURLConnection upstream) {
            this.clientInput = clientInput;
            this.upstream = upstream;
            this.thread = new Thread(this, "palmforge-api-proxy-cancel");
            this.thread.setDaemon(true);
        }

        void start() {
            thread.start();
        }

        @Override
        public void run() {
            while (!finished.get()) {
                try {
                    int value = clientInput.read();
                    if (!finished.get() && value >= -1) upstream.disconnect();
                    return;
                } catch (SocketTimeoutException ignored) {
                } catch (IOException error) {
                    if (!finished.get()) upstream.disconnect();
                    return;
                }
            }
        }

        @Override
        public void close() {
            finished.set(true);
            thread.interrupt();
        }
    }

    private void addRemoteCredential(HttpURLConnection connection) {
        if (authMode == AUTH_NONE) return;
        String value = new String(credential);
        if (authMode == AUTH_BEARER) connection.setRequestProperty("Authorization", "Bearer " + value);
        else connection.setRequestProperty(credentialHeader, value);
    }

    private boolean shouldStripRequestHeader(String lowerName, Set<String> connectionHeaders) {
        return HOP_BY_HOP_HEADERS.contains(lowerName)
            || connectionHeaders.contains(lowerName)
            || "host".equals(lowerName)
            || "content-length".equals(lowerName)
            || "authorization".equals(lowerName)
            || "accept-encoding".equals(lowerName)
            || TOKEN_ENVIRONMENT_VARIABLE.equalsIgnoreCase(lowerName)
            || authMode == AUTH_CUSTOM_HEADER && credentialHeader.equalsIgnoreCase(lowerName);
    }

    private void writeResponseHead(OutputStream output, HttpURLConnection connection, int responseCode)
        throws IOException {
        String reason = connection.getResponseMessage();
        if (reason == null || containsControlCharacter(reason)) reason = "Response";
        writeAscii(output, "HTTP/1.1 " + responseCode + " " + reason + "\r\n");
        Map<String, List<String>> fields = connection.getHeaderFields();
        if (fields != null) {
            for (Map.Entry<String, List<String>> entry : fields.entrySet()) {
                String name = entry.getKey();
                if (name == null) continue;
                String lowerName = name.toLowerCase(Locale.ROOT);
                if (HOP_BY_HOP_HEADERS.contains(lowerName) || "content-length".equals(lowerName)) continue;
                for (String value : entry.getValue()) {
                    if (value == null || containsControlCharacter(value)) continue;
                    writeAscii(output, name + ": " + value + "\r\n");
                }
            }
        }
        writeAscii(output, "Connection: close\r\n\r\n");
        output.flush();
    }

    private static void sendError(OutputStream output, int status, String message) {
        try {
            String safeMessage = message == null ? "Request failed" : message.replace('"', '\'');
            byte[] body = ("{\"error\":{\"message\":\"" + safeMessage + "\"}}\n")
                .getBytes(StandardCharsets.UTF_8);
            String reason;
            if (status == 400) reason = "Bad Request";
            else if (status == 403) reason = "Forbidden";
            else if (status == 404) reason = "Not Found";
            else if (status == 405) reason = "Method Not Allowed";
            else if (status == 413) reason = "Payload Too Large";
            else if (status == 431) reason = "Request Header Fields Too Large";
            else reason = "Bad Gateway";
            writeAscii(output, "HTTP/1.1 " + status + " " + reason + "\r\n");
            writeAscii(output, "Content-Type: application/json; charset=utf-8\r\n");
            writeAscii(output, "Content-Length: " + body.length + "\r\n");
            writeAscii(output, "Connection: close\r\n\r\n");
            output.write(body);
            output.flush();
        } catch (IOException ignored) {
        }
    }

    static URI buildForwardUri(String remoteBaseUrl, String requestTarget) throws RequestFailure {
        return buildForwardUri(remoteBaseUrl, requestTarget, null);
    }

    static URI buildForwardUri(String remoteBaseUrl, String requestTarget, String replacementSuffix)
        throws RequestFailure {
        URI base;
        URI incoming;
        try {
            base = URI.create(remoteBaseUrl);
            incoming = URI.create(requestTarget);
        } catch (IllegalArgumentException error) {
            throw new RequestFailure(400, "Malformed API URL");
        }
        if (!isAllowedProxyPath(incoming)) throw new RequestFailure(404, "Unsupported API path");
        String rawSuffix = replacementSuffix == null
            ? incoming.getRawPath().substring(PATH_PREFIX.length())
            : replacementSuffix;
        String rawBasePath = base.getRawPath();
        if (rawBasePath == null || rawBasePath.isEmpty() || "/".equals(rawBasePath)) rawBasePath = "";
        while (rawBasePath.endsWith("/")) rawBasePath = rawBasePath.substring(0, rawBasePath.length() - 1);
        String rawPath = rawBasePath + rawSuffix;
        String rawQuery = combineQueries(base.getRawQuery(), incoming.getRawQuery());
        StringBuilder value = new StringBuilder();
        value.append(base.getScheme()).append("://").append(base.getRawAuthority()).append(rawPath);
        if (rawQuery != null && !rawQuery.isEmpty()) value.append('?').append(rawQuery);
        return URI.create(value.toString());
    }

    static boolean isAllowedResponsePath(URI target) {
        String suffix = safeProxySuffix(target);
        if (suffix == null) return false;
        return "/responses".equals(suffix) || suffix.startsWith("/responses/");
    }

    static boolean isAllowedModelPath(URI target) {
        String suffix = safeProxySuffix(target);
        return "/models".equals(suffix) || "/models/list".equals(suffix) || "/model/list".equals(suffix);
    }

    private static boolean isAllowedProxyPath(URI target) {
        return isAllowedResponsePath(target) || isAllowedModelPath(target);
    }

    private static String safeProxySuffix(URI target) {
        if (target == null || target.isAbsolute() || target.getRawAuthority() != null) return null;
        String rawPath = target.getRawPath();
        String decodedPath = target.getPath();
        if (rawPath == null || decodedPath == null || !rawPath.startsWith(PATH_PREFIX)
            || !decodedPath.startsWith(PATH_PREFIX)) return null;
        for (String segment : decodedPath.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) return null;
        }
        String suffix = decodedPath.substring(PATH_PREFIX.length());
        return suffix;
    }

    static boolean isHopByHopHeader(String name) {
        return name != null && HOP_BY_HOP_HEADERS.contains(name.toLowerCase(Locale.ROOT));
    }

    private static Set<String> connectionHeaderTokens(List<Header> headers) {
        Set<String> values = new HashSet<>();
        for (Header header : headers) {
            if (!"connection".equalsIgnoreCase(header.name)) continue;
            for (String value : header.value.split(",")) {
                String normalized = value.trim().toLowerCase(Locale.ROOT);
                if (ApiEndpoint.isValidHeaderName(normalized)) values.add(normalized);
            }
        }
        return values;
    }

    private static String firstHeader(List<Header> headers, String name) {
        for (Header header : headers) if (name.equalsIgnoreCase(header.name)) return header.value;
        return null;
    }

    private static boolean matchesBearerToken(String authorization, String token) {
        if (authorization == null) return false;
        int separator = authorization.indexOf(' ');
        if (separator <= 0) return false;
        return "bearer".equalsIgnoreCase(authorization.substring(0, separator))
            && token.equals(authorization.substring(separator + 1).trim());
    }

    private static String combineQueries(String first, String second) {
        if (first == null || first.isEmpty()) return second;
        if (second == null || second.isEmpty()) return first;
        return first + "&" + second;
    }

    private String fetchModelPath(String path) throws IOException {
        HttpURLConnection connection = null;
        try {
            URI local = URI.create(getLocalBaseUrl() + path);
            connection = (HttpURLConnection) local.toURL().openConnection();
            connection.setConnectTimeout(UPSTREAM_CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(UPSTREAM_READ_TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Authorization", "Bearer " + sessionToken);
            connection.setRequestProperty("Accept", "application/json");
            int responseCode = connection.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                throw new UpstreamStatusFailure(responseCode);
            }
            InputStream input = connection.getInputStream();
            if (input == null) throw new IOException("Model list response is empty");
            try (InputStream response = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                copy(response, output, MAX_MODEL_RESPONSE_BYTES);
                String payload = new String(output.toByteArray(), StandardCharsets.UTF_8);
                if (looksLikeHtml(connection.getContentType(), payload)) {
                    throw new InvalidModelResponseFailure();
                }
                return payload;
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static boolean looksLikeHtml(String contentType, String payload) {
        String normalizedType = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (normalizedType.contains("text/html")) return true;
        String trimmed = payload == null ? "" : payload.trim().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("<!doctype html")
            || trimmed.startsWith("<html")
            || trimmed.startsWith("<head")
            || trimmed.startsWith("<body");
    }

    private static void copyChunkedBody(InputStream input, OutputStream output)
        throws IOException, RequestFailure {
        long total = 0L;
        while (true) {
            String sizeLine = readLine(input, MAX_HEADER_LINE_BYTES);
            if (sizeLine == null) throw new RequestFailure(400, "Incomplete chunked request body");
            int extension = sizeLine.indexOf(';');
            String sizeValue = (extension >= 0 ? sizeLine.substring(0, extension) : sizeLine).trim();
            long size;
            try {
                size = Long.parseLong(sizeValue, 16);
            } catch (NumberFormatException error) {
                throw new RequestFailure(400, "Malformed chunked request body");
            }
            if (size < 0L || size > MAX_REQUEST_BODY_BYTES - total) {
                throw new RequestFailure(413, "Request body is too large");
            }
            if (size == 0L) {
                while (true) {
                    String trailer = readLine(input, MAX_HEADER_LINE_BYTES);
                    if (trailer == null) throw new RequestFailure(400, "Incomplete chunked request trailer");
                    if (trailer.isEmpty()) return;
                }
            }
            copyExactly(input, output, size);
            total += size;
            if (input.read() != '\r' || input.read() != '\n') {
                throw new RequestFailure(400, "Malformed chunk delimiter");
            }
        }
    }

    private static void copyExactly(InputStream input, OutputStream output, long byteCount)
        throws IOException, RequestFailure {
        byte[] buffer = new byte[8192];
        long remaining = byteCount;
        while (remaining > 0L) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) throw new RequestFailure(400, "Incomplete request body");
            output.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static void copy(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            total += read;
            if (total > limit) throw new IOException("Stream limit exceeded");
            output.write(buffer, 0, read);
        }
    }

    private static String readLine(InputStream input, int maxBytes) throws IOException, RequestFailure {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        boolean sawCarriageReturn = false;
        while (true) {
            int value = input.read();
            if (value < 0) {
                if (line.size() == 0 && !sawCarriageReturn) return null;
                throw new RequestFailure(400, "Incomplete HTTP line");
            }
            if (sawCarriageReturn) {
                if (value != '\n') throw new RequestFailure(400, "Malformed HTTP line ending");
                return new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
            }
            if (value == '\r') {
                sawCarriageReturn = true;
                continue;
            }
            if (value == '\n') throw new RequestFailure(400, "Malformed HTTP line ending");
            if (line.size() >= maxBytes) throw new RequestFailure(431, "HTTP line is too large");
            line.write(value);
        }
    }

    private static boolean isToken(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            boolean valid = character >= 'a' && character <= 'z'
                || character >= 'A' && character <= 'Z'
                || character >= '0' && character <= '9'
                || "!#$%&'*+-.^_`|~".indexOf(character) >= 0;
            if (!valid) return false;
        }
        return true;
    }

    private static boolean containsControlCharacter(String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == '\r' || character == '\n' || character == 0) return true;
        }
        return false;
    }

    private static void writeAscii(OutputStream output, String value) throws IOException {
        output.write(value.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void closeSocket(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder value = new StringBuilder(bytes.length * 2);
        for (byte item : bytes) value.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        return value.toString();
    }
}
