package app.pforge.app.codex.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class ApiCredentialProxyIntegrationTest {
    @Test
    public void authenticatesLocallyAndInjectsOnlyTheProviderCredentialUpstream() throws Exception {
        AtomicInteger upstreamRequests = new AtomicInteger();
        AtomicReference<String> upstreamAuthorization = new AtomicReference<>();
        AtomicReference<String> upstreamProxyToken = new AtomicReference<>();
        AtomicReference<String> upstreamQuery = new AtomicReference<>();
        AtomicReference<String> upstreamBody = new AtomicReference<>();
        AtomicReference<Throwable> upstreamFailure = new AtomicReference<>();
        CountDownLatch upstreamComplete = new CountDownLatch(1);
        ServerSocket upstream = new ServerSocket();
        upstream.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        Thread upstreamThread = new Thread(() -> {
            try (Socket socket = upstream.accept()) {
                socket.setSoTimeout(5000);
                InputStream input = socket.getInputStream();
                String requestLine = readLine(input);
                Map<String, String> headers = new HashMap<>();
                while (true) {
                    String line = readLine(input);
                    if (line.isEmpty()) break;
                    int colon = line.indexOf(':');
                    headers.put(
                        line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
                }
                int contentLength = Integer.parseInt(headers.get("content-length"));
                byte[] body = new byte[contentLength];
                readExactly(input, body);
                upstreamRequests.incrementAndGet();
                upstreamAuthorization.set(headers.get("authorization"));
                upstreamProxyToken.set(headers.get("palmforge_proxy_token"));
                upstreamQuery.set(URI.create(requestLine.split(" ", 3)[1]).getRawQuery());
                upstreamBody.set(new String(body, StandardCharsets.UTF_8));
                byte[] response = "{\"ok\":true}\n".getBytes(StandardCharsets.UTF_8);
                OutputStream output = socket.getOutputStream();
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                    + response.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                output.write(response);
                output.flush();
            } catch (Throwable error) {
                upstreamFailure.set(error);
            } finally {
                upstreamComplete.countDown();
            }
        }, "proxy-test-upstream");
        upstreamThread.start();

        ApiCredentialProxy proxy = null;
        try {
            String upstreamBase = "http://127.0.0.1:" + upstream.getLocalPort()
                + "/v1?api-version=test";
            proxy = ApiCredentialProxy.start(
                upstreamBase,
                false,
                ApiCredentialProxy.AUTH_BEARER,
                "",
                "provider-secret-value");

            HttpURLConnection accepted = openProxyRequest(proxy, proxy.getSessionToken());
            byte[] requestBody = "{\"input\":\"hello\"}".getBytes(StandardCharsets.UTF_8);
            accepted.setFixedLengthStreamingMode(requestBody.length);
            try (OutputStream output = accepted.getOutputStream()) {
                output.write(requestBody);
            }
            assertEquals(200, accepted.getResponseCode());
            assertEquals("{\"ok\":true}\n", readFully(accepted.getInputStream()));
            accepted.disconnect();
            assertTrue(upstreamComplete.await(5, TimeUnit.SECONDS));
            assertNull(upstreamFailure.get());

            assertEquals(1, upstreamRequests.get());
            assertEquals("Bearer provider-secret-value", upstreamAuthorization.get());
            assertNull(upstreamProxyToken.get());
            assertEquals("api-version=test&stream=true", upstreamQuery.get());
            assertEquals("{\"input\":\"hello\"}", upstreamBody.get());

            HttpURLConnection rejected = openProxyRequest(proxy, "wrong-token");
            byte[] rejectedBody = "{}".getBytes(StandardCharsets.UTF_8);
            rejected.setFixedLengthStreamingMode(rejectedBody.length);
            try (OutputStream output = rejected.getOutputStream()) {
                output.write(rejectedBody);
            }
            assertEquals(403, rejected.getResponseCode());
            rejected.disconnect();
            assertEquals(1, upstreamRequests.get());
        } finally {
            if (proxy != null) proxy.close();
            upstream.close();
            upstreamThread.join(5000);
        }
    }

    @Test
    public void fetchesModelsWithProviderCredentialThroughGet() throws Exception {
        AtomicReference<String> upstreamMethod = new AtomicReference<>();
        AtomicReference<String> upstreamPath = new AtomicReference<>();
        AtomicReference<String> upstreamAuthorization = new AtomicReference<>();
        AtomicReference<String> upstreamProxyToken = new AtomicReference<>();
        AtomicReference<Throwable> upstreamFailure = new AtomicReference<>();
        CountDownLatch upstreamComplete = new CountDownLatch(1);
        ServerSocket upstream = new ServerSocket();
        upstream.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        Thread upstreamThread = new Thread(() -> {
            try (Socket socket = upstream.accept()) {
                socket.setSoTimeout(5000);
                InputStream input = socket.getInputStream();
                String[] requestParts = readLine(input).split(" ", 3);
                upstreamMethod.set(requestParts[0]);
                upstreamPath.set(URI.create(requestParts[1]).getPath());
                Map<String, String> headers = new HashMap<>();
                while (true) {
                    String line = readLine(input);
                    if (line.isEmpty()) break;
                    int colon = line.indexOf(':');
                    headers.put(
                        line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
                }
                upstreamAuthorization.set(headers.get("authorization"));
                upstreamProxyToken.set(headers.get("palmforge_proxy_token"));
                byte[] response = "{\"data\":[{\"id\":\"alpha\"}]}\n"
                    .getBytes(StandardCharsets.UTF_8);
                OutputStream output = socket.getOutputStream();
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                    + response.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                output.write(response);
                output.flush();
            } catch (Throwable error) {
                upstreamFailure.set(error);
            } finally {
                upstreamComplete.countDown();
            }
        }, "proxy-models-test-upstream");
        upstreamThread.start();

        ApiCredentialProxy proxy = null;
        try {
            proxy = ApiCredentialProxy.start(
                "http://127.0.0.1:" + upstream.getLocalPort() + "/v1",
                false,
                ApiCredentialProxy.AUTH_BEARER,
                "",
                "provider-secret-value");

            assertEquals("{\"data\":[{\"id\":\"alpha\"}]}\n", proxy.fetchModelList());
            assertTrue(upstreamComplete.await(5, TimeUnit.SECONDS));
            assertNull(upstreamFailure.get());
            assertEquals("GET", upstreamMethod.get());
            assertEquals("/v1/models", upstreamPath.get());
            assertEquals("Bearer provider-secret-value", upstreamAuthorization.get());
            assertNull(upstreamProxyToken.get());
        } finally {
            if (proxy != null) proxy.close();
            upstream.close();
            upstreamThread.join(5000);
        }
    }

    @Test
    public void fallsBackToChatCompletionsAndReturnsResponsesShape() throws Exception {
        AtomicReference<String> firstPath = new AtomicReference<>();
        AtomicReference<String> secondPath = new AtomicReference<>();
        AtomicReference<String> secondBody = new AtomicReference<>();
        AtomicReference<Throwable> upstreamFailure = new AtomicReference<>();
        CountDownLatch upstreamComplete = new CountDownLatch(1);
        ServerSocket upstream = new ServerSocket();
        upstream.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        Thread upstreamThread = new Thread(() -> {
            try {
                for (int requestIndex = 0; requestIndex < 2; requestIndex++) {
                    try (Socket socket = upstream.accept()) {
                        socket.setSoTimeout(5000);
                        InputStream input = socket.getInputStream();
                        String requestTarget = readLine(input).split(" ", 3)[1];
                        Map<String, String> headers = new HashMap<>();
                        while (true) {
                            String line = readLine(input);
                            if (line.isEmpty()) break;
                            int colon = line.indexOf(':');
                            headers.put(
                                line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                                line.substring(colon + 1).trim());
                        }
                        int contentLength = Integer.parseInt(headers.get("content-length"));
                        byte[] body = new byte[contentLength];
                        readExactly(input, body);
                        if (requestIndex == 0) firstPath.set(URI.create(requestTarget).getPath());
                        else {
                            secondPath.set(URI.create(requestTarget).getPath());
                            secondBody.set(new String(body, StandardCharsets.UTF_8));
                        }
                        byte[] response = requestIndex == 0
                            ? "{\"error\":{\"message\":\"Responses is unavailable\"}}"
                                .getBytes(StandardCharsets.UTF_8)
                            : ("{\"id\":\"chatcmpl-1\",\"model\":\"gpt-test\","
                                + "\"choices\":[{\"message\":{\"role\":\"assistant\","
                                + "\"content\":\"hello back\"}}]}")
                                .getBytes(StandardCharsets.UTF_8);
                        int status = requestIndex == 0 ? 404 : 200;
                        String reason = requestIndex == 0 ? "Not Found" : "OK";
                        OutputStream output = socket.getOutputStream();
                        output.write(("HTTP/1.1 " + status + " " + reason
                            + "\r\nContent-Type: application/json\r\nContent-Length: "
                            + response.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                        output.write(response);
                        output.flush();
                    }
                }
            } catch (Throwable error) {
                upstreamFailure.set(error);
            } finally {
                upstreamComplete.countDown();
            }
        }, "proxy-chat-fallback-test-upstream");
        upstreamThread.start();

        ApiCredentialProxy proxy = null;
        try {
            proxy = ApiCredentialProxy.start(
                "http://127.0.0.1:" + upstream.getLocalPort() + "/v1",
                false,
                ApiCredentialProxy.AUTH_BEARER,
                "",
                "provider-secret-value");

            HttpURLConnection accepted = openProxyRequest(proxy, proxy.getSessionToken());
            byte[] requestBody = ("{\"model\":\"gpt-test\",\"input\":\"hello\","
                + "\"stream\":false}").getBytes(StandardCharsets.UTF_8);
            accepted.setFixedLengthStreamingMode(requestBody.length);
            try (OutputStream output = accepted.getOutputStream()) {
                output.write(requestBody);
            }
            assertEquals(200, accepted.getResponseCode());
            String response = readFully(accepted.getInputStream());
            accepted.disconnect();

            assertTrue(upstreamComplete.await(5, TimeUnit.SECONDS));
            assertNull(upstreamFailure.get());
            assertEquals("/v1/responses", firstPath.get());
            assertEquals("/v1/chat/completions", secondPath.get());
            assertTrue(secondBody.get().contains("\"messages\""));
            assertTrue(secondBody.get().contains("\"content\":\"hello\""));
            assertTrue(response.contains("\"object\":\"response\""));
            assertTrue(response.contains("hello back"));
        } finally {
            if (proxy != null) proxy.close();
            upstream.close();
            upstreamThread.join(5000);
        }
    }

    @Test
    public void skipsHtmlFallbackAndUsesTheNextModelPath() throws Exception {
        AtomicReference<String> firstPath = new AtomicReference<>();
        AtomicReference<String> secondPath = new AtomicReference<>();
        AtomicReference<Throwable> upstreamFailure = new AtomicReference<>();
        CountDownLatch upstreamComplete = new CountDownLatch(1);
        ServerSocket upstream = new ServerSocket();
        upstream.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        Thread upstreamThread = new Thread(() -> {
            try {
                for (int requestIndex = 0; requestIndex < 2; requestIndex++) {
                    try (Socket socket = upstream.accept()) {
                        socket.setSoTimeout(5000);
                        InputStream input = socket.getInputStream();
                        String path = URI.create(readLine(input).split(" ", 3)[1]).getPath();
                        if (requestIndex == 0) firstPath.set(path);
                        else secondPath.set(path);
                        while (!readLine(input).isEmpty()) {
                        }
                        byte[] response = requestIndex == 0
                            ? "<!doctype html><html></html>".getBytes(StandardCharsets.UTF_8)
                            : "{\"data\":[{\"id\":\"alpha\"}]}".getBytes(StandardCharsets.UTF_8);
                        String contentType = requestIndex == 0 ? "text/html" : "application/json";
                        OutputStream output = socket.getOutputStream();
                        output.write(("HTTP/1.1 200 OK\r\nContent-Type: " + contentType
                            + "\r\nContent-Length: " + response.length
                            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        output.write(response);
                        output.flush();
                    }
                }
            } catch (Throwable error) {
                upstreamFailure.set(error);
            } finally {
                upstreamComplete.countDown();
            }
        }, "proxy-models-html-fallback-test-upstream");
        upstreamThread.start();

        ApiCredentialProxy proxy = null;
        try {
            proxy = ApiCredentialProxy.start(
                "http://127.0.0.1:" + upstream.getLocalPort() + "/v1",
                false,
                ApiCredentialProxy.AUTH_BEARER,
                "",
                "provider-secret-value");

            assertEquals("{\"data\":[{\"id\":\"alpha\"}]}", proxy.fetchModelList());
            assertTrue(upstreamComplete.await(5, TimeUnit.SECONDS));
            assertNull(upstreamFailure.get());
            assertEquals("/v1/models", firstPath.get());
            assertEquals("/v1/models/list", secondPath.get());
        } finally {
            if (proxy != null) proxy.close();
            upstream.close();
            upstreamThread.join(5000);
        }
    }

    @Test
    public void clientDisconnectImmediatelyCancelsBlockedUpstreamRequest() throws Exception {
        CountDownLatch upstreamRequestReceived = new CountDownLatch(1);
        CountDownLatch upstreamDisconnected = new CountDownLatch(1);
        AtomicReference<Throwable> upstreamFailure = new AtomicReference<>();
        ServerSocket upstream = new ServerSocket();
        upstream.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        Thread upstreamThread = new Thread(() -> {
            try (Socket socket = upstream.accept()) {
                socket.setSoTimeout(5000);
                InputStream input = socket.getInputStream();
                readLine(input);
                while (!readLine(input).isEmpty()) {
                }
                upstreamRequestReceived.countDown();
                while (input.read() >= 0) {
                }
                upstreamDisconnected.countDown();
            } catch (Throwable error) {
                upstreamFailure.set(error);
            }
        }, "proxy-cancel-test-upstream");
        upstreamThread.start();

        ApiCredentialProxy proxy = null;
        Socket client = null;
        try {
            proxy = ApiCredentialProxy.start(
                "http://127.0.0.1:" + upstream.getLocalPort() + "/v1",
                false,
                ApiCredentialProxy.AUTH_BEARER,
                "",
                "provider-secret-value");
            URI local = URI.create(proxy.getLocalBaseUrl());
            client = new Socket();
            client.connect(new InetSocketAddress(local.getHost(), local.getPort()), 3000);
            OutputStream output = client.getOutputStream();
            output.write(("POST /palmforge/responses HTTP/1.1\r\n"
                + "Host: 127.0.0.1\r\n"
                + "Authorization: Bearer " + proxy.getSessionToken() + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            output.flush();

            assertTrue(upstreamRequestReceived.await(5, TimeUnit.SECONDS));
            client.close();
            client = null;

            assertTrue("Upstream connection remained open after client cancellation",
                upstreamDisconnected.await(5, TimeUnit.SECONDS));
            assertNull(upstreamFailure.get());
        } finally {
            if (client != null) client.close();
            if (proxy != null) proxy.close();
            upstream.close();
            upstreamThread.join(5000);
        }
    }

    private static HttpURLConnection openProxyRequest(ApiCredentialProxy proxy, String token) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(
            proxy.getLocalBaseUrl() + "/responses?stream=true").openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("PALMFORGE_PROXY_TOKEN", token);
        return connection;
    }

    private static String readLine(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        while (true) {
            int value = input.read();
            if (value < 0) throw new IllegalStateException("Unexpected end of stream");
            if (value == '\r') {
                if (input.read() != '\n') throw new IllegalStateException("Malformed line ending");
                return new String(output.toByteArray(), StandardCharsets.ISO_8859_1);
            }
            output.write(value);
        }
    }

    private static void readExactly(InputStream input, byte[] output) throws Exception {
        int offset = 0;
        while (offset < output.length) {
            int read = input.read(output, offset, output.length - offset);
            if (read < 0) throw new IllegalStateException("Unexpected end of request body");
            offset += read;
        }
    }

    private static String readFully(InputStream input) throws Exception {
        try (InputStream source = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int read;
            while ((read = source.read(buffer)) >= 0) output.write(buffer, 0, read);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
