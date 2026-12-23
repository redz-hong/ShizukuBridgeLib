package com.hongzhong.shizukubridge.lib.impl;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * PC（桌面 JVM）端的默认桥接实现。
 *
 * <p>文件读写直接使用 {@code java.nio.file}；震动与系统提示音当前仅打印日志，
 * 不产生真实设备效果，便于在 PC 上开发与调试其他模组。</p>
 */
public final class PcSystemBridge implements ISystemBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");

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
     * PC 端暂未实现真实提示音播放，仅打印日志。
     */
    @Override
    public void playSystemSound(String soundId) {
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
