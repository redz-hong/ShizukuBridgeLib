package com.hongzhong.shizukubridge.lib.command;

import com.hongzhong.shizukubridge.lib.ShizukuBridgeLib;
import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import com.hongzhong.shizukubridge.lib.server.BridgeServerConfig;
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
                + ", configuredPort=" + config.getPort());
        if (running) {
            feedback.success("server=running at https://" + LocalHttpsBridgeServer.HOST
                    + ":" + server.getPort());
        } else {
            feedback.error("server=stopped");
        }
        return running ? 1 : 0;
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
        ShizukuBridgeLib.getBridge().playSystemSound(soundId);
        feedback.success("playSystemSound called: " + soundId);
        return 1;
    }

    public static int vibrate(Feedback feedback, int milliseconds) {
        ShizukuBridgeLib.getBridge().vibrate(milliseconds);
        feedback.success("vibrate called: " + milliseconds + " ms");
        return 1;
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

    public static int selfTest(Feedback feedback) {
        int[] counters = new int[2]; // 0 = passed, 1 = failed
        feedback.info("Running ShizukuBridge Lib self-test...");

        BridgeServerConfig config = BridgeServerConfig.load();
        check(feedback, counters, "token configured", config.hasToken(),
                "config=" + config.getConfigFile());

        LocalHttpsBridgeServer server = ShizukuBridgeLib.getHttpsServer();
        boolean serverRunning = server != null && server.isRunning();
        check(feedback, counters, "HTTPS server running", serverRunning,
                serverRunning ? "port=" + server.getPort() : "server is stopped; run /shizukubridge start");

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

            try {
                bridge.playSystemSound("block.note_block.bell");
                check(feedback, counters, "bridge.playSystemSound", true, "no exception");
            } catch (Throwable t) {
                check(feedback, counters, "bridge.playSystemSound", false, describe(t));
            }
            try {
                bridge.vibrate(100L);
                check(feedback, counters, "bridge.vibrate", true, "no exception");
            } catch (Throwable t) {
                check(feedback, counters, "bridge.vibrate", false, describe(t));
            }

            if (serverRunning) {
                checkHttp(feedback, counters, "POST /api/hello",
                        LocalBridgeHttpClient.post("/api/hello", "{}"), 200, "\"ok\":true");

                checkHttp(feedback, counters, "POST /api/hello without token",
                        LocalBridgeHttpClient.request("POST", "/api/hello", "{}", false, null),
                        401, "unauthorized");

                checkHttp(feedback, counters, "POST /api/hello wrong token",
                        LocalBridgeHttpClient.request("POST", "/api/hello", "{}", true, "wrong-token"),
                        401, "unauthorized");

                checkHttp(feedback, counters, "POST /api/hello invalid JSON",
                        LocalBridgeHttpClient.post("/api/hello", "{not-json"),
                        400, "invalid_json");

                checkHttp(feedback, counters, "GET /api/hello rejected",
                        LocalBridgeHttpClient.request("GET", "/api/hello", null, true, null),
                        405, "method_not_allowed");

                checkHttp(feedback, counters, "POST /api/unknown",
                        LocalBridgeHttpClient.post("/api/unknown", "{}"),
                        404, "not_found");

                String quotedPath = quoteJson(tempFile.toString());
                String encodedSample = Base64.getEncoder().encodeToString(sample);
                checkHttp(feedback, counters, "POST /api/writeFile",
                        LocalBridgeHttpClient.post(
                                "/api/writeFile",
                                "{\"path\":" + quotedPath + ",\"data\":\"" + encodedSample + "\"}"
                        ),
                        200, "\"written\":true");

                checkHttp(feedback, counters, "POST /api/readFile",
                        LocalBridgeHttpClient.post(
                                "/api/readFile",
                                "{\"path\":" + quotedPath + "}"
                        ),
                        200, "\"content\":\"" + encodedSample + "\"");

                checkHttp(feedback, counters, "POST /api/playSystemSound",
                        LocalBridgeHttpClient.post(
                                "/api/playSystemSound",
                                "{\"soundId\":\"block.note_block.bell\"}"
                        ),
                        200, "\"played\":true");

                checkHttp(feedback, counters, "POST /api/vibrate",
                        LocalBridgeHttpClient.post("/api/vibrate", "{\"milliseconds\":100}"),
                        200, "\"vibrated\":true");

                checkHttp(feedback, counters, "POST /api/vibrate rejects out-of-range",
                        LocalBridgeHttpClient.post("/api/vibrate", "{\"milliseconds\":60001}"),
                        400, "invalid_milliseconds");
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
