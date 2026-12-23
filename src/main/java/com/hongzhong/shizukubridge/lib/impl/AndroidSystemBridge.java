package com.hongzhong.shizukubridge.lib.impl;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * Android 端的系统桥接实现。
 *
 * <p>文件读写复用 {@link PcSystemBridge}；提示音与震动通过反射调用 Android 框架 API
 * （{@code RingtoneManager} / {@code Vibrator}），以便兼容移动端启动器内置的 Java 运行时。
 * 若当前运行时无法访问 Android 框架类，则降级为日志输出，不影响游戏与 HTTPS 服务。</p>
 */
public final class AndroidSystemBridge implements ISystemBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");

    private final PcSystemBridge fileDelegate = new PcSystemBridge();
    private static volatile Object activeRingtone;

    @Override
    public byte[] readFile(String path) {
        return fileDelegate.readFile(path);
    }

    @Override
    public boolean writeFile(String path, byte[] data) {
        return fileDelegate.writeFile(path, data);
    }

    @Override
    public void playSystemSound(String soundId) {
        if (soundId == null || soundId.isBlank()) {
            LOGGER.warn("Android playSystemSound skipped: soundId is null or blank");
            return;
        }
        if (PcSystemBridge.tryPlayRegisteredSound(soundId)) {
            return;
        }
        if (tryPlayAndroidRingtone(soundId)) {
            LOGGER.info("[Android] playSystemSound played (soundId={})", soundId);
            return;
        }
        LOGGER.warn("[Android] playSystemSound unavailable in this runtime (soundId={})", soundId);
    }

    @Override
    public void vibrate(long milliseconds) {
        if (milliseconds <= 0) {
            return;
        }
        if (tryAndroidVibrate(milliseconds)) {
            LOGGER.info("[Android] vibrate called (milliseconds={})", milliseconds);
            return;
        }
        LOGGER.warn("[Android] vibrate unavailable in this runtime (milliseconds={})", milliseconds);
    }

    private static boolean tryAndroidVibrate(long milliseconds) {
        try {
            Object context = currentApplication();
            if (context == null) {
                return false;
            }
            Object vibrator = context.getClass()
                    .getMethod("getSystemService", String.class)
                    .invoke(context, "vibrator");
            if (vibrator == null) {
                return false;
            }

            try {
                Class<?> effectClass = Class.forName("android.os.VibrationEffect");
                Object effect = effectClass
                        .getMethod("createOneShot", long.class, int.class)
                        .invoke(null, milliseconds, -1);
                vibrator.getClass().getMethod("vibrate", effectClass).invoke(vibrator, effect);
                return true;
            } catch (Throwable ignored) {
                // 旧版本 Android 回退到 vibrate(long)
            }

            vibrator.getClass().getMethod("vibrate", long.class).invoke(vibrator, milliseconds);
            return true;
        } catch (Throwable t) {
            LOGGER.debug("Android vibrate reflection failed", t);
            return false;
        }
    }

    private static boolean tryPlayAndroidRingtone(String soundId) {
        try {
            Object context = currentApplication();
            if (context == null) {
                return false;
            }
            String normalized = soundId.toLowerCase(java.util.Locale.ROOT);
            int toneType;
            if (normalized.contains("alarm")) {
                toneType = 4; // RingtoneManager.TYPE_ALARM
            } else if (normalized.contains("ring")) {
                toneType = 1; // RingtoneManager.TYPE_RINGTONE
            } else {
                toneType = 2; // RingtoneManager.TYPE_NOTIFICATION
            }

            Class<?> ringtoneManagerClass = Class.forName("android.media.RingtoneManager");
            Object uri = ringtoneManagerClass
                    .getMethod("getDefaultUri", int.class)
                    .invoke(null, toneType);
            if (uri == null) {
                return false;
            }
            Class<?> contextClass = Class.forName("android.content.Context");
            Class<?> uriClass = Class.forName("android.net.Uri");
            Object ringtone = ringtoneManagerClass
                    .getMethod("getRingtone", contextClass, uriClass)
                    .invoke(null, context, uri);
            if (ringtone == null) {
                return false;
            }
            Object previous = activeRingtone;
            if (previous != null) {
                try {
                    previous.getClass().getMethod("stop").invoke(previous);
                } catch (Throwable ignored) {
                    // 忽略旧提示音停止失败
                }
            }
            ringtone.getClass().getMethod("play").invoke(ringtone);
            activeRingtone = ringtone;
            return true;
        } catch (Throwable t) {
            LOGGER.debug("Android ringtone reflection failed", t);
            return false;
        }
    }

    private static Object currentApplication() {
        String[][] candidates = {
                {"android.app.ActivityThread", "currentApplication"},
                {"android.app.AppGlobals", "getInitialApplication"}
        };
        for (String[] candidate : candidates) {
            try {
                Class<?> clazz = Class.forName(candidate[0]);
                Method method = clazz.getMethod(candidate[1]);
                Object app = method.invoke(null);
                if (app != null) {
                    return app;
                }
            } catch (Throwable ignored) {
                // 尝试下一个 Android 入口
            }
        }
        return null;
    }
}
