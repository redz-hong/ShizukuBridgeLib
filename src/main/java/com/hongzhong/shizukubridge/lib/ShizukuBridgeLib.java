package com.hongzhong.shizukubridge.lib;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import com.hongzhong.shizukubridge.lib.impl.PcSystemBridge;
import com.hongzhong.shizukubridge.lib.server.BridgeServerConfig;
import com.hongzhong.shizukubridge.lib.server.LocalHttpsBridgeServer;
import com.hongzhong.shizukubridge.lib.util.PlatformUtil;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ShizukuBridge Lib 的 Fabric 主入口。
 *
 * <p>初始化时根据运行平台选择 {@link ISystemBridge} 实现，并在本地启动
 * 需要 Token 鉴权的 HTTPS 桥接服务，同时通过 {@link #getBridge()} 提供给其他模组使用。</p>
 */
public final class ShizukuBridgeLib implements ModInitializer {
    /** Fabric 模组 ID，与 fabric.mod.json 保持一致。 */
    public static final String MOD_ID = "shizukubridge_lib";

    /** 库日志记录器。 */
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static volatile ISystemBridge bridge;
    private static volatile LocalHttpsBridgeServer httpsServer;

    @Override
    public void onInitialize() {
        ISystemBridge selected = selectBridge();
        bridge = selected;
        LOGGER.info(
                "ShizukuBridgeLib initialized (android={}, windows={}, bridge={})",
                PlatformUtil.isAndroid(),
                PlatformUtil.isWindows(),
                selected.getClass().getSimpleName()
        );
        startHttpsServer(selected);
    }

    /**
     * 按平台选择默认桥接实现。
     *
     * <p>PC 端使用 {@link PcSystemBridge}。Android 端目前同样回退到
     * {@link PcSystemBridge}，避免在缺少平台专用实现时影响本地 HTTPS 服务启动。</p>
     */
    private static ISystemBridge selectBridge() {
        if (PlatformUtil.isAndroid()) {
            LOGGER.warn(
                    "Android environment detected; using PcSystemBridge as the local ISystemBridge implementation"
            );
        }
        return new PcSystemBridge();
    }

    private static synchronized void startHttpsServer(ISystemBridge selectedBridge) {
        LocalHttpsBridgeServer current = httpsServer;
        if (current != null && current.isRunning()) {
            return;
        }

        BridgeServerConfig config = BridgeServerConfig.load();
        if (!config.hasToken()) {
            LOGGER.error(
                    "Local HTTPS bridge not started: missing token. Copy the token shown in the "
                            + "ShizukuBridge app into '{}' (format: token=...), or provide it via "
                            + "-Dshizukubridge.token=... / SHIZUKUBRIDGE_TOKEN.",
                    config.getConfigFile()
            );
            return;
        }

        LocalHttpsBridgeServer server = new LocalHttpsBridgeServer(selectedBridge, config);
        try {
            server.start();
            httpsServer = server;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                LocalHttpsBridgeServer toStop = httpsServer;
                if (toStop != null) {
                    toStop.stop();
                }
            }, "shizukubridge-https-shutdown-hook"));
            LOGGER.info(
                    "Local HTTPS bridge listening on https://{}:{}; token loaded from configuration",
                    LocalHttpsBridgeServer.HOST,
                    config.getPort()
            );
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
}
