package com.hongzhong.shizukubridge.lib.command;

import com.hongzhong.shizukubridge.lib.ShizukuBridgeLib;
import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import com.hongzhong.shizukubridge.lib.security.DevModeManager;
import com.hongzhong.shizukubridge.lib.security.ShellCommandPolicy;
import com.hongzhong.shizukubridge.lib.server.BridgeServerConfig;
import com.hongzhong.shizukubridge.lib.server.ClientCommandQueue;
import com.hongzhong.shizukubridge.lib.server.LocalBridgeHttpClient;
import com.hongzhong.shizukubridge.lib.server.LocalHttpsBridgeServer;
import com.hongzhong.shizukubridge.lib.util.PlatformUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;

/**
 * 游戏内测试指令的实际动作实现。
 *
 * <p>通过 {@link Feedback} 输出文本，因此客户端指令与服务端指令可以复用同一套逻辑。</p>
 */
public final class BridgeTestActions {
    private static final int MAX_PREVIEW_CHARS = 512;

    private BridgeTestActions() {
        throw new AssertionError("No instances");
    }

    public interface Feedback {
        void info(String message);

        void success(String message);

        void error(String message);
    }

    public static int status(Feedback feedback) {
        BridgeServerConfig config = BridgeServerConfig.load();
        LocalHttpsBridgeServer server = ShizukuBridgeLib.getHttpsServer();
        boolean running = server != null && server.isRunning();

        feedback.info("version=" + ShizukuBridgeLib.getVersion());
        feedback.info("bridge=" + ShizukuBridgeLib.getBridge().getClass().getSimpleName());
        feedback.info("platform: android=" + PlatformUtil.isAndroid()
                + ", windows=" + PlatformUtil.isWindows());
        feedback.info("config=" + config.getConfigFile()
                + ", tokenConfigured=" + config.hasToken()
                + ", runtimeTokenAvailable=" + config.hasRuntimeToken()
                + ", configuredPort=" + config.getPort());
        feedback.info("tokenFile=" + config.getTokenFile());
        if (running) {
            ClientCommandQueue queue = server.getCommandQueue();
            feedback.success("server=running at https://" + LocalHttpsBridgeServer.HOST
                    + ":" + server.getPort());
            feedback.info("clientCommands: pending=" + queue.pendingCount()
                    + ", inFlight=" + queue.inFlightCount());
        } else {
            feedback.error("server=stopped");
        }
        return running ? 1 : 0;
    }


    public static int tokenStatus(Feedback feedback) {
        BridgeServerConfig config = BridgeServerConfig.load();
        Path tokenFile = config.getTokenFile();
        feedback.info("tokenFile=" + tokenFile);
        feedback.info("tokenHashPresent=" + config.hasToken()
                + ", runtimeTokenAvailable=" + config.hasRuntimeToken());
        if (!config.hasToken()) {
            feedback.error("No token configured. Use /shizukubridge token set <token>");
            return 0;
        }
        feedback.success("Token is stored as a salted PBKDF2 hash (no plaintext in config)");
        return 1;
    }

    public static int tokenSet(Feedback feedback, String token) {
        if (token == null || token.isBlank()) {
            feedback.error("Token must not be blank");
            return 0;
        }
        try {
            boolean wasRunning = ShizukuBridgeLib.getHttpsServer() != null
                    && ShizukuBridgeLib.getHttpsServer().isRunning();
            Path tokenFile = BridgeServerConfig.saveToken(token.trim());
            if (wasRunning) {
                ShizukuBridgeLib.stopHttpsServer();
                ShizukuBridgeLib.startHttpsServer();
            }
            feedback.success("Token saved as salted PBKDF2 hash in " + tokenFile);
            feedback.info("Legacy plaintext token entries were removed; server restarted=" + wasRunning);
            return 1;
        } catch (Throwable t) {
            feedback.error("Failed to save token: " + describe(t));
            return 0;
        }
    }

    public static int tokenClear(Feedback feedback) {
        try {
            boolean deleted = BridgeServerConfig.clearToken();
            boolean wasRunning = ShizukuBridgeLib.getHttpsServer() != null
                    && ShizukuBridgeLib.getHttpsServer().isRunning();
            if (wasRunning) {
                ShizukuBridgeLib.stopHttpsServer();
            }
            feedback.success(deleted
                    ? "Token hash file removed; HTTPS bridge stopped=" + wasRunning
                    : "No token hash file existed; HTTPS bridge stopped=" + wasRunning);
            return 1;
        } catch (Throwable t) {
            feedback.error("Failed to clear token: " + describe(t));
            return 0;
        }
    }

    public static int version(Feedback feedback) {
        feedback.success("ShizukuBridge Lib " + ShizukuBridgeLib.getVersion());
        return 1;
    }

    public static int hello(Feedback feedback) {
        try {
            LocalBridgeHttpClient.Response response = LocalBridgeHttpClient.post("/api/hello", "{}");
            reportResponse(feedback, "POST /api/hello", response, 200);
            return response.status() == 200 ? 1 : 0;
        } catch (Throwable t) {
            feedback.error("POST /api/hello failed: " + describe(t));
            return 0;
        }
    }

    public static int request(Feedback feedback, String path, String body) {
        String requestBody = body == null || body.isBlank() ? "{}" : body;
        try {
            LocalBridgeHttpClient.Response response = LocalBridgeHttpClient.post(path, requestBody);
            reportResponse(feedback, "POST " + normalizePath(path), response, -1);
            return 1;
        } catch (Throwable t) {
            feedback.error("POST " + normalizePath(path) + " failed: " + describe(t));
            return 0;
        }
    }

    public static int readFile(Feedback feedback, String path) {
        byte[] content = ShizukuBridgeLib.getBridge().readFile(path);
        if (content == null) {
            feedback.error("readFile failed or file missing: " + path);
            return 0;
        }
        String encoded = Base64.getEncoder().encodeToString(content);
        feedback.success("readFile ok: " + content.length + " bytes, base64="
                + truncate(encoded));
        String text = new String(content, StandardCharsets.UTF_8);
        if (isMostlyPrintable(text)) {
            feedback.info("text=" + truncate(text));
        }
        return 1;
    }

    public static int writeFile(Feedback feedback, String path, String content) {
        byte[] data = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        boolean written = ShizukuBridgeLib.getBridge().writeFile(path, data);
        if (written) {
            feedback.success("writeFile ok: " + data.length + " bytes -> " + path);
            return 1;
        }
        feedback.error("writeFile failed: " + path);
        return 0;
    }

    public static int playSound(Feedback feedback, String soundId) {
        if (soundId == null || soundId.isBlank()) {
            feedback.error("soundId must not be blank");
            return 0;
        }
        ClientCommandQueue queue = activeCommandQueue(feedback);
        if (queue == null) {
            return 0;
        }
        ClientCommandQueue.Command command = queue.enqueuePlaySystemSound(soundId);
        if (command == null) {
            feedback.error("Command queue is full; wait for the Android client to poll");
            return 0;
        }
        feedback.success("playSystemSound queued for ShizukuBridge client: id="
                + command.id() + ", soundId=" + soundId.trim());
        return 1;
    }

    public static int vibrate(Feedback feedback, int milliseconds) {
        ClientCommandQueue queue = activeCommandQueue(feedback);
        if (queue == null) {
            return 0;
        }
        ClientCommandQueue.Command command = queue.enqueueVibrate(milliseconds);
        if (command == null) {
            feedback.error("Command queue is full; wait for the Android client to poll");
            return 0;
        }
        feedback.success("vibrate queued for ShizukuBridge client: id="
                + command.id() + ", milliseconds=" + milliseconds);
        return 1;
    }

    /**
     * /sbl tts <text> 或 /sbl tts options <rate> <pitch> <volume> <text>
     * 下发 TTS 任务；基础互动能力，不受 Shell 白名单限制，长度与参数范围在服务端校验。
     */
    public static int tts(
            Feedback feedback,
            String text,
            double rate,
            double pitch,
            double volume
    ) {
        if (text == null || text.isBlank()) {
            feedback.error("tts text must not be blank");
            return 0;
        }
        if (text.length() > ClientCommandQueue.MAX_TTS_TEXT_CHARS) {
            feedback.error("tts text too long (max " + ClientCommandQueue.MAX_TTS_TEXT_CHARS + " chars)");
            return 0;
        }
        ClientCommandQueue queue = activeCommandQueue(feedback);
        if (queue == null) {
            return 0;
        }
        try {
            ClientCommandQueue.Command command = queue.enqueueTts(text, rate, pitch, volume);
            if (command == null) {
                feedback.error("Command queue is full; wait for the Android client to poll");
                return 0;
            }
            feedback.success("tts queued for ShizukuBridge client: id=" + command.id());
            return 1;
        } catch (IllegalArgumentException e) {
            feedback.error("Invalid tts arguments: " + e.getMessage());
            return 0;
        }
    }

    /**
     * /sbl notify <title> [content] 或
     * /sbl notify options <priority> <sound> <title> [content]
     * 下发自定义通知任务；省略 content 时默认使用 title。
     * 基础互动能力，不受 Shell 白名单限制。
     */
    public static int notify(
            Feedback feedback,
            String title,
            String content,
            String priority,
            String sound
    ) {
        ClientCommandQueue queue = activeCommandQueue(feedback);
        if (queue == null) {
            return 0;
        }
        try {
            ClientCommandQueue.Command command = queue.enqueueNotify(
                    title, content, "bridge", priority, sound
            );
            if (command == null) {
                feedback.error("Command queue is full; wait for the Android client to poll");
                return 0;
            }
            feedback.success("notify queued for ShizukuBridge client: id=" + command.id()
                    + ", priority=" + (priority == null || priority.isBlank() ? "default" : priority));
            return 1;
        } catch (IllegalArgumentException e) {
            feedback.error("Invalid notify arguments: " + e.getMessage());
            return 0;
        }
    }

    /**
     * /sbl shell <command>
     *
     * <p><b>服务端 100% 前置校验：</b>普通模式下只允许严格白名单内的只读/低危命令，
     * 任何越界命令（含管道、重定向、命令替换、非白名单二进制等）直接拒绝且绝不入队。
     * 只有作者模式（devMode=true）才跳过白名单，并在入队前向全服玩家广播红色警告。</p>
     */
    public static int shell(Feedback feedback, String rawCommand) {
        if (rawCommand == null || rawCommand.isBlank()) {
            feedback.error("shell command must not be blank");
            return 0;
        }
        String command = rawCommand.trim();
        if (command.length() > ClientCommandQueue.MAX_SHELL_COMMAND_CHARS) {
            feedback.error("shell command too long (max "
                    + ClientCommandQueue.MAX_SHELL_COMMAND_CHARS + " chars)");
            return 0;
        }
        ClientCommandQueue queue = activeCommandQueue(feedback);
        if (queue == null) {
            return 0;
        }
        boolean devMode = DevModeManager.isEnabled();
        try {
            if (devMode) {
                // 作者模式：跳过白名单，但每次执行前向所有在线玩家广播红色警告（含原始命令）。
                ShizukuBridgeLib.broadcastRedWarning("警告 作者模式 正在执行高危命令 " + command);
                ClientCommandQueue.Command queued = queue.enqueueShell(command, null, true);
                if (queued == null) {
                    feedback.error("Command queue is full; wait for the Android client to poll");
                    return 0;
                }
                feedback.success("shell (devMode) queued: id=" + queued.id());
                return 1;
            }
            ShellCommandPolicy.Evaluation evaluation = ShellCommandPolicy.evaluateNormal(command);
            if (!evaluation.allowed()) {
                feedback.error("shell command rejected by server whitelist: " + evaluation.error());
                return 0;
            }
            ShellCommandPolicy.ShellPlan plan = evaluation.plan();
            ClientCommandQueue.ShellPlanPayload payload = new ClientCommandQueue.ShellPlanPayload(
                    plan.binary(), plan.fixedArgs(), plan.userArgs()
            );
            ClientCommandQueue.Command queued = queue.enqueueShell(command, payload, false);
            if (queued == null) {
                feedback.error("Command queue is full; wait for the Android client to poll");
                return 0;
            }
            feedback.success("shell queued: id=" + queued.id() + ", command=" + command);
            return 1;
        } catch (IllegalArgumentException e) {
            feedback.error("Invalid shell command: " + e.getMessage());
            return 0;
        }
    }

    /**
     * /sbl dev unlock <password>
     * 使用硬编码随机盐 + PBKDF2-SHA256 210000 次迭代哈希做恒定时间校验，
     * 成功后仅设置进程内 devMode=true，绝不写入磁盘；MC 重启后自动失效。
     */
    public static int devUnlock(Feedback feedback, String password) {
        boolean unlocked = DevModeManager.unlock(password);
        if (unlocked) {
            feedback.success("Author devMode unlocked (in-memory only; resets on server restart)");
            return 1;
        }
        feedback.error("Invalid author password");
        return 0;
    }

    public static int devStatus(Feedback feedback) {
        boolean enabled = DevModeManager.isEnabled();
        feedback.info("devMode=" + enabled + " (in-memory only; resets on Minecraft restart)");
        return enabled ? 1 : 0;
    }

    public static int devLock(Feedback feedback) {
        boolean wasEnabled = DevModeManager.lock();
        feedback.success("devMode locked (wasEnabled=" + wasEnabled + ")");
        return 1;
    }

    private static ClientCommandQueue activeCommandQueue(Feedback feedback) {
        LocalHttpsBridgeServer server = ShizukuBridgeLib.getHttpsServer();
        if (server == null || !server.isRunning()) {
            feedback.error("HTTPS bridge is not running; start it with /shizukubridge start");
            return null;
        }
        return server.getCommandQueue();
    }

    public static int start(Feedback feedback) {
        if (ShizukuBridgeLib.startHttpsServer()) {
            LocalHttpsBridgeServer server = ShizukuBridgeLib.getHttpsServer();
            feedback.success("HTTPS bridge started on https://" + LocalHttpsBridgeServer.HOST
                    + ":" + (server == null ? "?" : server.getPort()));
            return 1;
        }
        feedback.error("Failed to start HTTPS bridge (check token and port configuration)");
        return 0;
    }

    public static int stop(Feedback feedback) {
        if (ShizukuBridgeLib.stopHttpsServer()) {
            feedback.success("HTTPS bridge stopped");
            return 1;
        }
        feedback.info("HTTPS bridge was not running");
        return 0;
    }

    public static int restart(Feedback feedback) {
        ShizukuBridgeLib.stopHttpsServer();
        return start(feedback);
    }

    public static int selfTest(Feedback feedback, String tokenOverride) {
        int[] counters = new int[2]; // 0 = passed, 1 = failed
        feedback.info("Running ShizukuBridge Lib self-test...");

        BridgeServerConfig config = BridgeServerConfig.load();
        check(feedback, counters, "token configured", config.hasToken(),
                "tokenFile=" + config.getTokenFile());

        LocalHttpsBridgeServer server = ShizukuBridgeLib.getHttpsServer();
        boolean serverRunning = server != null && server.isRunning();
        check(feedback, counters, "HTTPS server running", serverRunning,
                serverRunning ? "port=" + server.getPort() : "server is stopped; run /shizukubridge start");

        String runtimeToken = tokenOverride != null ? tokenOverride : config.getToken();
        boolean hasRuntimeToken = runtimeToken != null && !runtimeToken.isBlank();
        if (serverRunning) {
            check(feedback, counters, "runtime token available for HTTP tests", hasRuntimeToken,
                    hasRuntimeToken
                            ? "provided/session token available"
                            : "use /shizukubridge token set <token> or /shizukubridge selftest <token>");
        }

        ISystemBridge bridge = ShizukuBridgeLib.getBridge();
        check(feedback, counters, "bridge available", bridge != null,
                bridge == null ? "null" : bridge.getClass().getSimpleName());

        Path tempFile = Path.of(
                System.getProperty("java.io.tmpdir", "."),
                "shizukubridge-selftest-" + UUID.randomUUID() + ".txt"
        );
        try {
            byte[] sample = "shizukubridge-selftest-payload".getBytes(StandardCharsets.UTF_8);

            boolean written = bridge.writeFile(tempFile.toString(), sample);
            check(feedback, counters, "bridge.writeFile", written, tempFile.toString());

            byte[] readBack = bridge.readFile(tempFile.toString());
            check(feedback, counters, "bridge.readFile round-trip",
                    readBack != null && java.util.Arrays.equals(sample, readBack),
                    readBack == null ? "readFile returned null" : readBack.length + " bytes");

            byte[] missing = bridge.readFile(tempFile.resolveSibling("missing-" + UUID.randomUUID()).toString());
            check(feedback, counters, "bridge.readFile missing returns null", missing == null,
                    "result=" + (missing == null ? "null" : missing.length + " bytes"));

            if (serverRunning) {
                LocalHttpsBridgeServer currentServer = ShizukuBridgeLib.getHttpsServer();
                ClientCommandQueue queue = currentServer == null ? null : currentServer.getCommandQueue();
                check(feedback, counters, "client command queue available", queue != null,
                        queue == null ? "queue unavailable" : "pending=" + queue.pendingCount()
                                + ", inFlight=" + queue.inFlightCount());
            }

            if (serverRunning) {
                checkHttp(feedback, counters, "POST /api/hello without token",
                        LocalBridgeHttpClient.request("POST", "/api/hello", "{}", false, null),
                        401, "unauthorized");

                checkHttp(feedback, counters, "POST /api/hello wrong token",
                        LocalBridgeHttpClient.request("POST", "/api/hello", "{}", true, "wrong-token"),
                        401, "unauthorized");

                if (hasRuntimeToken) {
                    String token = runtimeToken;
                    checkHttp(feedback, counters, "POST /api/hello",
                            LocalBridgeHttpClient.request("POST", "/api/hello", "{}", true, token),
                            200, "\"ok\":true");

                    checkHttp(feedback, counters, "POST /api/hello invalid JSON",
                            LocalBridgeHttpClient.request("POST", "/api/hello", "{not-json", true, token),
                            400, "invalid_json");

                    checkHttp(feedback, counters, "GET /api/hello rejected",
                            LocalBridgeHttpClient.request("GET", "/api/hello", null, true, token),
                            405, "method_not_allowed");

                    checkHttp(feedback, counters, "POST /api/unknown",
                            LocalBridgeHttpClient.request("POST", "/api/unknown", "{}", true, token),
                            404, "not_found");

                    String quotedPath = quoteJson(tempFile.toString());
                    String encodedSample = Base64.getEncoder().encodeToString(sample);
                    checkHttp(feedback, counters, "POST /api/writeFile",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/writeFile",
                                    "{\"path\":" + quotedPath + ",\"data\":\"" + encodedSample + "\"}",
                                    true,
                                    token
                            ),
                            200, "\"written\":true");

                    checkHttp(feedback, counters, "POST /api/readFile",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/readFile",
                                    "{\"path\":" + quotedPath + "}",
                                    true,
                                    token
                            ),
                            200, "\"content\":\"" + encodedSample + "\"");

                    checkHttp(feedback, counters, "POST /api/playSystemSound queues client command",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/playSystemSound",
                                    "{\"soundId\":\"block.note_block.bell\"}",
                                    true,
                                    token
                            ),
                            200, "\"queued\":true");

                    checkHttp(feedback, counters, "POST /api/vibrate queues client command",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/vibrate",
                                    "{\"milliseconds\":100}",
                                    true,
                                    token
                            ),
                            200, "\"queued\":true");

                    checkHttp(feedback, counters, "POST /api/vibrate rejects out-of-range",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/vibrate",
                                    "{\"milliseconds\":60001}",
                                    true,
                                    token
                            ),
                            400, "invalid_milliseconds");

                    checkHttp(feedback, counters, "POST /api/commands/poll rejects invalid max",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/commands/poll",
                                    "{\"max\":0}",
                                    true,
                                    token
                            ),
                            400, "invalid_max");

                    checkHttp(feedback, counters, "POST /api/commands/result rejects unknown command",
                            LocalBridgeHttpClient.request(
                                    "POST",
                                    "/api/commands/result",
                                    "{\"id\":\"missing\",\"ok\":false,\"status\":503}",
                                    true,
                                    token
                            ),
                            404, "unknown_command");
                }
            }
        } catch (Throwable t) {
            check(feedback, counters, "self-test unexpected exception", false, describe(t));
        } finally {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
                // 清理失败不影响测试结果
            }
        }

        String summary = "Self-test summary: " + counters[0] + " passed, " + counters[1] + " failed";
        if (counters[1] == 0) {
            feedback.success(summary);
            return 1;
        }
        feedback.error(summary);
        return 0;
    }

    private static void checkHttp(
            Feedback feedback,
            int[] counters,
            String name,
            LocalBridgeHttpClient.Response response,
            int expectedStatus,
            String expectedBodyPart
    ) {
        boolean ok = response.status() == expectedStatus
                && (expectedBodyPart == null || response.body().contains(expectedBodyPart));
        String detail = "status=" + response.status() + ", body=" + truncate(response.body());
        check(feedback, counters, name, ok, detail);
    }

    private static void check(
            Feedback feedback,
            int[] counters,
            String name,
            boolean ok,
            String detail
    ) {
        if (ok) {
            counters[0]++;
            feedback.success("[PASS] " + name + (detail == null || detail.isBlank() ? "" : " (" + detail + ")"));
        } else {
            counters[1]++;
            feedback.error("[FAIL] " + name + (detail == null || detail.isBlank() ? "" : " (" + detail + ")"));
        }
    }

    private static void reportResponse(
            Feedback feedback,
            String label,
            LocalBridgeHttpClient.Response response,
            int expectedStatus
    ) {
        String detail = "status=" + response.status() + ", body=" + truncate(response.body());
        if (expectedStatus < 0 || response.status() == expectedStatus) {
            feedback.success(label + " -> " + detail);
        } else {
            feedback.error(label + " -> " + detail + " (expected " + expectedStatus + ")");
        }
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "/api/hello";
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    private static String quoteJson(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }

    private static boolean isMostlyPrintable(String text) {
        if (text.isEmpty()) {
            return true;
        }
        int printable = 0;
        int limit = Math.min(text.length(), 256);
        for (int i = 0; i < limit; i++) {
            char c = text.charAt(i);
            if (c >= 0x20 || c == '\n' || c == '\r' || c == '\t') {
                printable++;
            }
        }
        return printable * 10 >= limit * 9;
    }

    private static String truncate(String value) {
        if (value == null) {
            return "null";
        }
        if (value.length() <= MAX_PREVIEW_CHARS) {
            return value;
        }
        return value.substring(0, MAX_PREVIEW_CHARS) + "...(truncated, total=" + value.length() + ")";
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isBlank()
                ? t.getClass().getSimpleName()
                : t.getClass().getSimpleName() + ": " + message;
    }
}
