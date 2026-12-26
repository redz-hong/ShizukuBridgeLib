package com.hongzhong.shizukubridge.lib.server;

import com.hongzhong.shizukubridge.lib.ShizukuBridgeLib;
import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import com.hongzhong.shizukubridge.lib.security.DevModeManager;
import com.hongzhong.shizukubridge.lib.security.ShellCommandPolicy;
import com.hongzhong.shizukubridge.lib.util.JsonUtil;
import com.hongzhong.shizukubridge.lib.util.PlatformUtil;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ShizukuBridgeLib 内置的本地 HTTPS 桥接服务。
 *
 * <p>服务只绑定 {@code 127.0.0.1:port}（默认端口 {@value BridgeServerConfig#DEFAULT_PORT}），
 * 并使用随库打包的自签名证书提供 HTTPS。所有接口都必须携带与 ShizukuBridge 应用
 * 一致的 {@code X-Bridge-Token} 请求头。</p>
 */
public final class LocalHttpsBridgeServer {
    public static final String HOST = "127.0.0.1";

    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");
    private static final String KEYSTORE_RESOURCE = "/shizukubridge-lib/localhost.p12";
    private static final String KEYSTORE_TYPE = "PKCS12";
    private static final char[] KEYSTORE_PASSWORD = "shizukubridge-local-tls".toCharArray();
    private static final String KEY_ALIAS = "shizukubridge";
    private static final String HEADER_TOKEN = "X-Bridge-Token";
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int THREAD_POOL_SIZE = 2;
    private static final long SHUTDOWN_DELAY_MILLIS = 300L;
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

    private final ISystemBridge bridge;
    private final int port;
    private final TokenCredential credential;
    private final ClientCommandQueue commandQueue = new ClientCommandQueue();

    private HttpsServer server;
    private ExecutorService executor;
    private volatile boolean stopped;

    public LocalHttpsBridgeServer(ISystemBridge bridge, BridgeServerConfig config) {
        if (bridge == null) {
            throw new IllegalArgumentException("bridge must not be null");
        }
        if (config == null) {
            throw new IllegalArgumentException("config must not be null");
        }
        if (!config.hasToken()) {
            throw new IllegalArgumentException("token must not be blank");
        }
        this.bridge = bridge;
        this.port = config.getPort();
        this.credential = config.getCredential();
        if (this.credential == null) {
            throw new IllegalArgumentException("token credential must not be null");
        }
    }

    /**
     * 启动 HTTPS 服务；失败时抛出异常，由调用方记录日志。
     */
    public synchronized void start() throws Exception {
        if (server != null) {
            return;
        }

        SSLContext sslContext = createSslContext();
        HttpsServer httpsServer = HttpsServer.create(
                new InetSocketAddress(InetAddress.getByName(HOST), port),
                0
        );
        httpsServer.setHttpsConfigurator(new HttpsConfigurator(sslContext) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters sslParameters = getSSLContext().getDefaultSSLParameters();
                sslParameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                params.setSSLParameters(sslParameters);
            }
        });
        httpsServer.createContext("/", this::handleExchange);

        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "shizukubridge-https-" + THREAD_COUNTER.incrementAndGet()
            );
            thread.setDaemon(true);
            return thread;
        };
        ExecutorService requestExecutor = Executors.newFixedThreadPool(
                THREAD_POOL_SIZE,
                threadFactory
        );
        httpsServer.setExecutor(requestExecutor);
        httpsServer.start();

        this.server = httpsServer;
        this.executor = requestExecutor;
        this.stopped = false;
        LOGGER.info("Local HTTPS bridge started: https://{}:{}", HOST, port);
    }

    /**
     * 停止 HTTPS 服务并释放请求线程池。
     */
    public synchronized void stop() {
        if (stopped && server == null && executor == null) {
            return;
        }
        stopped = true;
        HttpsServer currentServer = server;
        ExecutorService currentExecutor = executor;
        server = null;
        executor = null;
        if (currentServer != null) {
            try {
                currentServer.stop(0);
            } catch (Throwable t) {
                LOGGER.warn("Failed to stop local HTTPS bridge", t);
            }
        }
        if (currentExecutor != null) {
            currentExecutor.shutdownNow();
        }
        LOGGER.info("Local HTTPS bridge stopped (port={})", port);
    }

    public int getPort() {
        return port;
    }

    public boolean isRunning() {
        return server != null && !stopped;
    }

    /**
     * 获取待 ShizukuBridge Android 客户端拉取的命令队列。
     */
    public ClientCommandQueue getCommandQueue() {
        return commandQueue;
    }

    private SSLContext createSslContext() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE_TYPE);
        try (InputStream in = LocalHttpsBridgeServer.class.getResourceAsStream(KEYSTORE_RESOURCE)) {
            if (in == null) {
                throw new IOException("Missing bundled TLS keystore: " + KEYSTORE_RESOURCE);
            }
            keyStore.load(in, KEYSTORE_PASSWORD);
        }
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            throw new IOException("TLS keystore is missing key alias: " + KEY_ALIAS);
        }

        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(
                KeyManagerFactory.getDefaultAlgorithm()
        );
        keyManagerFactory.init(keyStore, KEYSTORE_PASSWORD);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagerFactory.getKeyManagers(), null, null);
        return sslContext;
    }

    private void handleExchange(HttpExchange exchange) {
        long startNanos = System.nanoTime();
        String path = exchange.getRequestURI() == null ? "/" : exchange.getRequestURI().getPath();
        int status = 500;
        try {
            Response response = route(exchange);
            status = response.status;
            sendJson(exchange, status, response.body);
        } catch (Throwable t) {
            LOGGER.warn("Failed to handle HTTPS request path={}", path, t);
            status = 500;
            try {
                sendJson(exchange, 500, error("internal_error"));
            } catch (Throwable ignored) {
                // 连接可能已断开
            }
        } finally {
            try {
                exchange.close();
            } catch (Throwable ignored) {
            }
            long durationMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            LOGGER.debug("HTTPS request {} -> {} ({} ms)", path, status, durationMillis);
        }
    }

    private Response route(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            return new Response(405, error("method_not_allowed"));
        }

        // 先读取并限制请求体，避免未读完请求体就返回响应导致回环连接被 RST 丢包
        byte[] bodyBytes = readBody(exchange);
        if (bodyBytes == null) {
            return new Response(413, error("payload_too_large"));
        }
        String rawBody = new String(bodyBytes, StandardCharsets.UTF_8);

        // 所有接口（包括 /api/hello）都必须先通过 Token 校验
        String providedToken = headerIgnoreCase(exchange.getRequestHeaders(), HEADER_TOKEN);
        if (!verifyToken(providedToken)) {
            return new Response(401, error("unauthorized"));
        }

        String path = exchange.getRequestURI() == null ? "/" : exchange.getRequestURI().getPath();
        if (path == null) {
            path = "/";
        }
        if (!path.startsWith("/api/")) {
            return new Response(404, error("not_found"));
        }

        Map<String, Object> json;
        if (rawBody.isBlank() && "/api/hello".equals(path)) {
            json = new LinkedHashMap<>();
        } else {
            try {
                json = JsonUtil.parseObject(rawBody);
            } catch (IllegalArgumentException e) {
                return new Response(400, error("invalid_json"));
            }
        }

        return switch (path) {
            case "/api/hello" -> new Response(200, success(helloData()));
            case "/api/readFile" -> handleReadFile(json);
            case "/api/writeFile" -> handleWriteFile(json);
            case "/api/playSystemSound" -> handlePlaySystemSound(json);
            case "/api/vibrate" -> handleVibrate(json);
            case "/api/tts" -> handleTts(json);
            case "/api/notify" -> handleNotify(json);
            case "/api/shell" -> handleShell(json);
            case "/api/commands/poll" -> handleCommandPoll(json);
            case "/api/commands/result" -> handleCommandResult(json);
            case "/api/shutdown" -> handleShutdown();
            default -> new Response(404, error("not_found"));
        };
    }

    private Map<String, Object> helloData() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("version", ShizukuBridgeLib.getVersion());
        data.put("service", "shizukubridge-lib");
        data.put("port", port);
        data.put("android", PlatformUtil.isAndroid());
        data.put("windows", PlatformUtil.isWindows());
        data.put("pendingCommands", commandQueue.pendingCount());
        data.put("inFlightCommands", commandQueue.inFlightCount());
        data.put("devMode", DevModeManager.isEnabled());
        return data;
    }

    private Response handleReadFile(Map<String, Object> json) {
        String path = JsonUtil.getString(json, "path");
        if (path == null || path.isEmpty()) {
            return new Response(400, error("missing_path"));
        }
        byte[] content = bridge.readFile(path);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(
                "content",
                content == null ? null : Base64.getEncoder().encodeToString(content)
        );
        return new Response(200, success(data));
    }

    private Response handleWriteFile(Map<String, Object> json) {
        String path = JsonUtil.getString(json, "path");
        String encodedData = JsonUtil.getString(json, "data");
        if (path == null || path.isEmpty()) {
            return new Response(400, error("missing_path"));
        }
        if (encodedData == null) {
            return new Response(400, error("missing_data"));
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(encodedData);
        } catch (IllegalArgumentException e) {
            return new Response(400, error("invalid_data"));
        }
        boolean written = bridge.writeFile(path, data);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("written", written);
        return new Response(200, success(result));
    }

    private Response handlePlaySystemSound(Map<String, Object> json) {
        String soundId = JsonUtil.getString(json, "soundId");
        if (soundId == null || soundId.isBlank()) {
            return new Response(400, error("missing_sound_id"));
        }
        ClientCommandQueue.Command command = commandQueue.enqueuePlaySystemSound(soundId);
        if (command == null) {
            return new Response(503, error("command_queue_full"));
        }
        LOGGER.info("Queued client command id={} action={} soundId={}",
                command.id(), command.action(), soundId.trim());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queued", true);
        data.put("commandId", command.id());
        data.put("soundId", soundId.trim());
        return new Response(200, success(data));
    }

    private Response handleVibrate(Map<String, Object> json) {
        Long milliseconds = JsonUtil.getLong(json, "milliseconds");
        if (milliseconds == null || milliseconds < 0 || milliseconds > 60_000L) {
            return new Response(400, error("invalid_milliseconds"));
        }
        ClientCommandQueue.Command command = commandQueue.enqueueVibrate(milliseconds);
        if (command == null) {
            return new Response(503, error("command_queue_full"));
        }
        LOGGER.info("Queued client command id={} action={} milliseconds={}",
                command.id(), command.action(), milliseconds);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queued", true);
        data.put("commandId", command.id());
        data.put("milliseconds", milliseconds);
        return new Response(200, success(data));
    }

    private Response handleCommandPoll(Map<String, Object> json) {
        int maxCommands = ClientCommandQueue.MAX_COMMANDS_PER_POLL;
        if (json.containsKey("max")) {
            Long requested = JsonUtil.getLong(json, "max");
            if (requested == null
                    || requested < 1L
                    || requested > ClientCommandQueue.MAX_COMMANDS_PER_POLL) {
                return new Response(400, error("invalid_max"));
            }
            maxCommands = requested.intValue();
        }
        // 作者模式状态完全由服务端决定，并随轮询响应下发给客户端；
        // 客户端只是“哑终端”，不做任何白名单/权限判断，只按服务端下发字段执行。
        boolean devMode = DevModeManager.isEnabled();
        List<Map<String, Object>> commands = new ArrayList<>();
        for (ClientCommandQueue.Command command : commandQueue.poll(maxCommands, devMode)) {
            Map<String, Object> commandMap = command.toMap();
            // 每条命令同时带有 taskType/action 与 payload，便于客户端按任务类型分发。
            commands.add(commandMap);
            LOGGER.info("Dispatched client command id={} taskType={} devMode={}",
                    command.id(), command.action(), devMode);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("commands", commands);
        data.put("devMode", devMode);
        return new Response(200, success(data));
    }

    private Response handleCommandResult(Map<String, Object> json) {
        String id = JsonUtil.getString(json, "id");
        if (id == null || id.isBlank()) {
            return new Response(400, error("missing_id"));
        }
        Object okValue = json.get("ok");
        if (!(okValue instanceof Boolean ok)) {
            return new Response(400, error("invalid_ok"));
        }
        int status = ok ? 200 : 500;
        if (json.containsKey("status")) {
            Long rawStatus = JsonUtil.getLong(json, "status");
            if (rawStatus == null || rawStatus < 100L || rawStatus > 599L) {
                return new Response(400, error("invalid_status"));
            }
            status = rawStatus.intValue();
        }
        long durationMs = 0L;
        if (json.containsKey("durationMs")) {
            Long rawDuration = JsonUtil.getLong(json, "durationMs");
            if (rawDuration == null || rawDuration < 0L) {
                return new Response(400, error("invalid_duration"));
            }
            durationMs = rawDuration;
        }
        String detail = JsonUtil.getString(json, "detail");
        if (json.containsKey("detail") && detail == null) {
            return new Response(400, error("invalid_detail"));
        }
        String stdout = null;
        if (json.containsKey("stdout")) {
            stdout = JsonUtil.getString(json, "stdout");
            if (stdout == null) {
                return new Response(400, error("invalid_stdout"));
            }
        }
        String stderr = null;
        if (json.containsKey("stderr")) {
            stderr = JsonUtil.getString(json, "stderr");
            if (stderr == null) {
                return new Response(400, error("invalid_stderr"));
            }
        }
        Integer exitCode = null;
        if (json.containsKey("exitCode") && json.get("exitCode") != null) {
            Long rawExit = JsonUtil.getLong(json, "exitCode");
            if (rawExit == null || rawExit < -1L || rawExit > 65_535L) {
                return new Response(400, error("invalid_exit_code"));
            }
            exitCode = rawExit.intValue();
        }
        ClientCommandQueue.CommandResult result = commandQueue.complete(
                id.trim(), ok, status, detail, durationMs, stdout, stderr, exitCode
        );
        if (result == null) {
            return new Response(404, error("unknown_command"));
        }
        LOGGER.info(
                "Client command result id={} action={} ok={} status={} exitCode={} duration={}ms detail={}",
                result.id(), result.action(), result.ok(), result.status(),
                result.exitCode(), result.durationMs(), result.detail()
        );
        if (ClientCommandQueue.ACTION_SHELL.equals(result.action())) {
            // 把结构化执行结果（stdout/stderr/exitCode）打印到 Minecraft 聊天栏。
            ShizukuBridgeLib.broadcastShellResult(result);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recorded", true);
        data.put("id", result.id());
        data.put("action", result.action());
        data.put("ok", result.ok());
        data.put("status", result.status());
        return new Response(200, success(data));
    }

    /**
     * POST /api/tts：下发 TTS 文本转语音任务（基础互动能力，不经过 Shell 白名单）。
     */
    private Response handleTts(Map<String, Object> json) {
        String text = JsonUtil.getString(json, "text");
        if (text == null || text.isBlank()) {
            return new Response(400, error("empty_text"));
        }
        if (text.length() > ClientCommandQueue.MAX_TTS_TEXT_CHARS) {
            return new Response(400, error("text_too_long"));
        }
        Double rate = JsonUtil.getDouble(json, "rate");
        Double pitch = JsonUtil.getDouble(json, "pitch");
        Double volume = JsonUtil.getDouble(json, "volume");
        double safeRate = rate == null ? 1.0 : rate;
        double safePitch = pitch == null ? 1.0 : pitch;
        double safeVolume = volume == null ? 1.0 : volume;
        ClientCommandQueue.Command command;
        try {
            command = commandQueue.enqueueTts(text, safeRate, safePitch, safeVolume);
        } catch (IllegalArgumentException e) {
            return new Response(400, error(e.getMessage() == null ? "invalid_tts" : e.getMessage()));
        }
        if (command == null) {
            return new Response(503, error("command_queue_full"));
        }
        LOGGER.info("Queued client command id={} taskType={} textChars={} rate={} pitch={} volume={}",
                command.id(), command.action(), text.length(), safeRate, safePitch, safeVolume);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queued", true);
        data.put("commandId", command.id());
        return new Response(200, success(data));
    }

    /**
     * POST /api/notify：下发自定义系统通知任务（基础互动能力，不经过 Shell 白名单）。
     */
    private Response handleNotify(Map<String, Object> json) {
        String title = JsonUtil.getString(json, "title");
        String text = JsonUtil.getString(json, "text");
        if (text == null) {
            return new Response(400, error("missing_text"));
        }
        String channel = JsonUtil.getString(json, "channel");
        String priority = JsonUtil.getString(json, "priority");
        String sound = JsonUtil.getString(json, "sound");
        ClientCommandQueue.Command command;
        try {
            command = commandQueue.enqueueNotify(title, text, channel, priority, sound);
        } catch (IllegalArgumentException e) {
            return new Response(400, error(e.getMessage() == null ? "invalid_notify" : e.getMessage()));
        }
        if (command == null) {
            return new Response(503, error("command_queue_full"));
        }
        LOGGER.info("Queued client command id={} taskType={}",
                command.id(), command.action());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queued", true);
        data.put("commandId", command.id());
        return new Response(200, success(data));
    }

    /**
     * POST /api/shell：服务端完成 100% 安全校验后再入队的 Shell 任务。
     *
     * <p>普通模式（devMode=false）严格按白名单校验，拒绝所有越界命令，绝不入队；
     * 通过后仅下发结构化 binary/fixedArgs/userArgs，客户端机械映射绝对路径并插入
     * {@code --}。作者模式（devMode=true）跳过白名单，但入队前必须向所有在线玩家
     * 广播红色警告，且客户端只有在服务端显式标记 devMode=true 时才使用
     * {@code /system/bin/sh -c}。</p>
     */
    private Response handleShell(Map<String, Object> json) {
        String command = JsonUtil.getString(json, "command");
        if (command == null || command.isBlank()) {
            return new Response(400, error("empty_command"));
        }
        String trimmed = command.trim();
        if (trimmed.length() > ClientCommandQueue.MAX_SHELL_COMMAND_CHARS) {
            return new Response(400, error("command_too_long"));
        }
        boolean devMode = DevModeManager.isEnabled();
        ClientCommandQueue.Command queued;
        if (devMode) {
            // 作者模式：向所有在线玩家广播红色警告（含精确命令），再入队。
            ShizukuBridgeLib.broadcastRedWarning(
                    "警告 作者模式 正在执行高危命令 " + trimmed
            );
            queued = commandQueue.enqueueShell(trimmed, null, true);
        } else {
            ShellCommandPolicy.Evaluation evaluation =
                    ShellCommandPolicy.evaluateNormal(trimmed);
            if (!evaluation.allowed()) {
                LOGGER.warn("Rejected non-whitelisted shell command: reason={}", evaluation.error());
                return new Response(403, error(evaluation.error()));
            }
            ShellCommandPolicy.ShellPlan plan = evaluation.plan();
            ClientCommandQueue.ShellPlanPayload payload = new ClientCommandQueue.ShellPlanPayload(
                    plan.binary(), plan.fixedArgs(), plan.userArgs()
            );
            queued = commandQueue.enqueueShell(trimmed, payload, false);
        }
        if (queued == null) {
            return new Response(503, error("command_queue_full"));
        }
        LOGGER.info("Queued client command id={} taskType={} devMode={}",
                queued.id(), queued.action(), devMode);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queued", true);
        data.put("commandId", queued.id());
        data.put("devMode", devMode);
        return new Response(200, success(data));
    }

    private Response handleShutdown() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bye", true);
        Thread shutdownThread = new Thread(() -> {
            try {
                Thread.sleep(SHUTDOWN_DELAY_MILLIS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            stop();
        }, "shizukubridge-https-shutdown");
        shutdownThread.setDaemon(true);
        shutdownThread.start();
        return new Response(200, success(data));
    }

    private byte[] readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BODY_BYTES) {
                    return null;
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private boolean verifyToken(String providedToken) {
        if (providedToken == null) {
            return false;
        }
        return credential.verify(providedToken);
    }

    private static String headerIgnoreCase(Headers headers, String name) {
        for (Map.Entry<String, java.util.List<String>> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                java.util.List<String> values = entry.getValue();
                if (values != null && !values.isEmpty()) {
                    return values.get(0);
                }
            }
        }
        return null;
    }

    private static Map<String, Object> success(Map<String, Object> data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("data", data);
        return body;
    }

    private static Map<String, Object> error(String error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", error);
        return body;
    }

    private static void sendJson(HttpExchange exchange, int status, Map<String, Object> body)
            throws IOException {
        byte[] bytes = JsonUtil.stringify(body).getBytes(StandardCharsets.UTF_8);
        Headers responseHeaders = exchange.getResponseHeaders();
        responseHeaders.set("Content-Type", "application/json; charset=utf-8");
        responseHeaders.set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private record Response(int status, Map<String, Object> body) {
    }
}
