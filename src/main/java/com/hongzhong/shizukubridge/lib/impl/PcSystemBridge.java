package com.hongzhong.shizukubridge.lib.impl;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Consumer;

/**
 * PC（桌面 JVM）端的默认桥接实现。
 *
 * <p>文件读写直接使用 {@code java.nio.file}；震动与系统提示音当前仅打印日志，
 * 不产生真实设备效果，便于在 PC 上开发与调试其他模组。</p>
 */
public final class PcSystemBridge implements ISystemBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");

    private static volatile Consumer<String> soundHandler;

    /**
     * 注册客户端提示音播放器（由客户端入口在 Minecraft 声音系统可用时设置）。
     *
     * @param handler 接收 soundId 并返回是否已处理的函数；传 {@code null} 取消注册
     */
    public static void setSoundHandler(Consumer<String> handler) {
        soundHandler = handler;
    }

    /**
     * 尝试通过已注册的客户端播放器播放提示音。
     */
    public static boolean tryPlayRegisteredSound(String soundId) {
        Consumer<String> handler = soundHandler;
        if (handler == null) {
            return false;
        }
        try {
            handler.accept(soundId);
            return true;
        } catch (IllegalArgumentException e) {
            // 播放器判定 soundId 非法或未注册属于正常回退路径，不输出警告堆栈
            LOGGER.debug("Registered sound handler rejected soundId={}: {}", soundId, e.getMessage());
            return false;
        } catch (Throwable t) {
            LOGGER.warn("Registered sound handler failed for soundId={}", soundId, t);
            return false;
        }
    }

    /**
     * 使用 NIO 读取文件全部字节。失败时记录警告并返回 {@code null}。
     */
    @Override
    public byte[] readFile(String path) {
        if (path == null || path.isEmpty()) {
            LOGGER.warn("readFile failed: path is null or empty");
            return null;
        }

        try {
            return Files.readAllBytes(Path.of(path));
        } catch (IOException | InvalidPathException | SecurityException e) {
            LOGGER.warn("Failed to read file '{}'", path, e);
            return null;
        }
    }

    /**
     * 使用 NIO 写入文件；目标父目录不存在时会自动创建，已有文件会被覆盖。
     * 失败时记录警告并返回 {@code false}。
     */
    @Override
    public boolean writeFile(String path, byte[] data) {
        if (path == null || path.isEmpty() || data == null) {
            LOGGER.warn("writeFile failed: path is null/empty or data is null");
            return false;
        }

        try {
            Path target = Path.of(path);
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(
                    target,
                    data,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );
            return true;
        } catch (IOException | InvalidPathException | SecurityException e) {
            LOGGER.warn("Failed to write file '{}'", path, e);
            return false;
        }
    }

    /**
     * 优先使用客户端注册的 Minecraft 声音播放器播放提示音；无播放器时仅打印日志。
     */
    @Override
    public void playSystemSound(String soundId) {
        if (tryPlayRegisteredSound(soundId)) {
            LOGGER.info("[Client] playSystemSound played (soundId={})", soundId);
            return;
        }
        LOGGER.info("[PC] playSystemSound is not implemented yet (soundId={})", soundId);
    }

    /**
     * PC 端暂未实现真实震动，仅打印日志。
     */
    @Override
    public void vibrate(long milliseconds) {
        LOGGER.info("[PC] vibrate is not implemented yet (milliseconds={})", milliseconds);
    }
}
