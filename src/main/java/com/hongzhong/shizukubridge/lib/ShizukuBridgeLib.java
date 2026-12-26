package com.hongzhong.shizukubridge.lib;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import com.hongzhong.shizukubridge.lib.command.ShizukuBridgeServerCommands;
import com.hongzhong.shizukubridge.lib.impl.AndroidSystemBridge;
import com.hongzhong.shizukubridge.lib.impl.PcSystemBridge;
import com.hongzhong.shizukubridge.lib.security.DevModeManager;
import com.hongzhong.shizukubridge.lib.server.BridgeServerConfig;
import com.hongzhong.shizukubridge.lib.server.ClientCommandQueue;
import com.hongzhong.shizukubridge.lib.server.LocalHttpsBridgeServer;
import com.hongzhong.shizukubridge.lib.util.PlatformUtil;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ShizukuBridge Lib 的 Fabric 主入口。
 *
 * <p>初始化时根据运行平台选择 {@link ISystemBridge} 实现，并在本地启动
 * 需要 Token 鉴权的 HTTPS 桥接服务，同时通过 {@link #getBridge()} 提供给其他模组使用。</p>
 */
public final class ShizukuBridgeLib implements ModInitializer {
    /** Fabric 模组 ID，与 fabric.mod.json 保持一致。 */
    public static final String MOD_ID = "shizukubridge_lib";

    /** 兜底版本号；运行时优先读取 fabric.mod.json 展开后的模组版本。 */
    public static final String VERSION = "1.3.1";

    /** 库日志记录器。 */
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final AtomicBoolean SHUTDOWN_HOOK_REGISTERED = new AtomicBoolean(false);

    private static volatile ISystemBridge bridge;
    private static volatile LocalHttpsBridgeServer httpsServer;
    /** 当前 Minecraft 服务端实例（仅由服务端线程写入），用于向全服玩家广播聊天信息。 */
    private static volatile MinecraftServer activeServer;

    @Override
    public void onInitialize() {
        ISystemBridge selected = selectBridge();
        bridge = selected;
        LOGGER.info(
                "ShizukuBridgeLib initialized (version={}, android={}, windows={}, bridge={})",
                getVersion(),
                PlatformUtil.isAndroid(),
                PlatformUtil.isWindows(),
                selected.getClass().getSimpleName()
        );
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) -> ShizukuBridgeServerCommands.register(dispatcher)
        );
        // 服务端生命周期：记录当前服务端实例、广播作者模式警告/命令结果，
        // 并在每次开服/停服时强制复位内存中的 devMode，保证 MC 重启后自动失效。
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            activeServer = server;
            DevModeManager.reset();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            DevModeManager.reset();
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (activeServer == server) {
                activeServer = null;
            }
            DevModeManager.reset();
        });
        startHttpsServer();
    }

    /**
     * 按平台选择默认桥接实现。
     *
     * <p>PC 端使用 {@link PcSystemBridge}；Android 端使用 {@link AndroidSystemBridge}，
     * 文件读写复用 NIO，提示音与震动尝试通过反射调用 Android 框架 API。</p>
     */
    private static ISystemBridge selectBridge() {
        if (PlatformUtil.isAndroid()) {
            return new AndroidSystemBridge();
        }
        return new PcSystemBridge();
    }

    /**
     * 按当前配置启动（或重启前先停止再启动）本地 HTTPS 桥接服务。
     *
     * @return 服务已启动返回 {@code true}
     */
    public static synchronized boolean startHttpsServer() {
        ISystemBridge selectedBridge = bridge;
        if (selectedBridge == null) {
            LOGGER.error("Local HTTPS bridge not started: bridge is not initialized yet");
            return false;
        }

        LocalHttpsBridgeServer current = httpsServer;
        if (current != null && current.isRunning()) {
            return true;
        }
        if (current != null) {
            httpsServer = null;
            try {
                current.stop();
            } catch (Throwable ignored) {
                // 忽略旧实例清理异常
            }
        }

        BridgeServerConfig config = BridgeServerConfig.load();
        if (!config.hasToken()) {
            LOGGER.error(
                    "Local HTTPS bridge not started: missing token. Copy the token shown in the "
                            + "ShizukuBridge app into '{}' (format: token=...), or provide it via "
                            + "-Dshizukubridge.token=... / SHIZUKUBRIDGE_TOKEN.",
                    config.getConfigFile()
            );
            return false;
        }

        LocalHttpsBridgeServer server = new LocalHttpsBridgeServer(selectedBridge, config);
        try {
            server.start();
            httpsServer = server;
            if (SHUTDOWN_HOOK_REGISTERED.compareAndSet(false, true)) {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    LocalHttpsBridgeServer toStop = httpsServer;
                    if (toStop != null) {
                        toStop.stop();
                    }
                }, "shizukubridge-https-shutdown-hook"));
            }
            LOGGER.info(
                    "Local HTTPS bridge listening on https://{}:{}; token loaded from configuration",
                    LocalHttpsBridgeServer.HOST,
                    config.getPort()
            );
            return true;
        } catch (Throwable t) {
            LOGGER.error(
                    "Failed to start local HTTPS bridge on {}:{} (check port availability and config '{}')",
                    LocalHttpsBridgeServer.HOST,
                    config.getPort(),
                    config.getConfigFile(),
                    t
            );
            try {
                server.stop();
            } catch (Throwable ignored) {
                // 忽略清理异常
            }
            return false;
        }
    }

    /**
     * 停止本地 HTTPS 桥接服务。
     *
     * @return 之前有运行中的服务并被停止时返回 {@code true}
     */
    public static synchronized boolean stopHttpsServer() {
        LocalHttpsBridgeServer current = httpsServer;
        httpsServer = null;
        if (current == null) {
            return false;
        }
        current.stop();
        return true;
    }

    /**
     * 获取当前模组版本；在 Fabric 环境中读取 fabric.mod.json 的版本字段。
     */
    public static String getVersion() {
        try {
            return FabricLoader.getInstance()
                    .getModContainer(MOD_ID)
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse(VERSION);
        } catch (Throwable ignored) {
            return VERSION;
        }
    }

    /**
     * 获取当前平台对应的系统桥接实例，供其他模组调用。
     *
     * @return 已初始化的 {@link ISystemBridge} 实例
     * @throws IllegalStateException 在 Fabric 尚未调用 {@link #onInitialize()} 时访问
     */
    public static ISystemBridge getBridge() {
        ISystemBridge current = bridge;
        if (current == null) {
            throw new IllegalStateException(
                    "ShizukuBridgeLib is not initialized yet; access getBridge() after mod initialization"
            );
        }
        return current;
    }

    /**
     * 获取本地 HTTPS 桥接服务实例；未启动时返回 {@code null}。
     */
    public static LocalHttpsBridgeServer getHttpsServer() {
        return httpsServer;
    }

    /**
     * 向所有在线玩家广播红色作者模式警告。
     *
     * <p>调用方负责传入完整文案，例如：
     * {@code 警告 作者模式 正在执行高危命令 <command>}。</p>
     */
    public static void broadcastRedWarning(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        broadcastChat(Text.literal(message).formatted(Formatting.RED));
    }

    /**
     * 将客户端回传的 Shell 结构化执行结果（stdout/stderr/exitCode）打印到
     * Minecraft 聊天栏（广播给所有在线玩家）。
     */
    public static void broadcastShellResult(ClientCommandQueue.CommandResult result) {
        if (result == null) {
            return;
        }
        boolean success = result.ok() && (result.exitCode() == null || result.exitCode() == 0);
        Formatting headColor = success ? Formatting.GREEN : Formatting.RED;
        List<Text> lines = new ArrayList<>();
        String exitCode = result.exitCode() == null ? "?" : String.valueOf(result.exitCode());
        lines.add(Text.literal("[ShizukuBridge] shell 执行结果 action="
                        + result.action() + " status=" + result.status()
                        + " exitCode=" + exitCode)
                .formatted(headColor));
        if (result.stdout() != null && !result.stdout().isEmpty()) {
            lines.add(Text.literal("stdout: " + abbreviateForChat(result.stdout()))
                    .formatted(Formatting.GRAY));
        }
        if (result.stderr() != null && !result.stderr().isEmpty()) {
            lines.add(Text.literal("stderr: " + abbreviateForChat(result.stderr()))
                    .formatted(Formatting.YELLOW));
        }
        if ((result.stdout() == null || result.stdout().isEmpty())
                && (result.stderr() == null || result.stderr().isEmpty())
                && result.detail() != null
                && !result.detail().isBlank()) {
            lines.add(Text.literal("detail: " + abbreviateForChat(result.detail()))
                    .formatted(Formatting.GRAY));
        }
        MinecraftServer server = activeServer;
        if (server == null) {
            LOGGER.warn("Minecraft server not available; shell result not broadcast: {}",
                    result.detail());
            return;
        }
        try {
            server.execute(() -> {
                for (Text line : lines) {
                    server.getPlayerManager().broadcast(line, false);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("Failed to broadcast shell result to Minecraft chat", t);
        }
    }

    private static void broadcastChat(Text text) {
        MinecraftServer server = activeServer;
        if (server == null) {
            LOGGER.warn("Minecraft server not available; chat broadcast skipped");
            return;
        }
        try {
            server.execute(() -> {
                try {
                    server.getPlayerManager().broadcast(text, false);
                } catch (Throwable t) {
                    LOGGER.warn("Failed to broadcast chat message", t);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("Failed to schedule chat broadcast", t);
        }
    }

    private static String abbreviateForChat(String value) {
        String singleLine = value.replace("\r", " ").replace("\n", " | ");
        if (singleLine.length() <= 600) {
            return singleLine;
        }
        return singleLine.substring(0, 600) + "...(truncated, total=" + value.length() + ")";
    }
}
