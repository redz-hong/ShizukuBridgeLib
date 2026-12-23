package com.hongzhong.shizukubridge.lib.impl;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Android 端的系统桥接实现。
 *
 * <p>文件读写复用 {@link PcSystemBridge}；提示音与震动通过反射调用 Android 框架 API
 * （{@code RingtoneManager} / {@code Vibrator}），以便兼容移动端启动器内置的 Java 运行时。
 * 若当前运行时无法访问 Android 框架类，则降级为日志输出，不影响游戏与 HTTPS 服务。</p>
 */
public final class AndroidSystemBridge implements ISystemBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");
    private static final long VIBRATE_COMMAND_TIMEOUT_SECONDS = 3L;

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
        if (tryFrameworkVibrate(milliseconds)) {
            LOGGER.info("[Android] vibrate called (milliseconds={})", milliseconds);
            return;
        }
        if (tryCommandVibrate(milliseconds)) {
            LOGGER.info(
                    "[Android] vibrate called via shell command (milliseconds={})",
                    milliseconds
            );
            return;
        }
        LOGGER.warn("[Android] vibrate unavailable in this runtime (milliseconds={})", milliseconds);
    }

    private static boolean tryFrameworkVibrate(long milliseconds) {
        try {
            Object context = currentApplication();
            if (context == null) {
                return false;
            }
            Object vibrator = resolveVibrator(context);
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

    /**
     * 在独立 JVM 运行时（如 FCL/Pojav）中无法通过反射访问 Android 框架类，
     * 此时回退到系统自带的 {@code cmd} 震动服务命令。
     */
    private static boolean tryCommandVibrate(long milliseconds) {
        String duration = Long.toString(milliseconds);
        if (runVibratorCommand("vibrator_manager", "synced", "oneshot", duration)) {
            return true;
        }
        return runVibratorCommand("vibrator", "vibrate", duration);
    }

    private static boolean runVibratorCommand(String... args) {
        List<String> command = new ArrayList<>(args.length + 1);
        Path systemCmd = Path.of("/system/bin/cmd");
        command.add(Files.isExecutable(systemCmd) ? systemCmd.toString() : "cmd");
        for (String arg : args) {
            command.add(arg);
        }

        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            process = builder.start();
            if (!process.waitFor(VIBRATE_COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                LOGGER.debug("Android vibrate command timed out: {}", command);
                return false;
            }
            if (process.exitValue() != 0) {
                String output = new String(
                        process.getInputStream().readAllBytes(),
                        StandardCharsets.UTF_8
                ).trim();
                LOGGER.debug(
                        "Android vibrate command failed (exit={}): {} -> {}",
                        process.exitValue(),
                        command,
                        output
                );
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return false;
        } catch (Throwable t) {
            if (process != null) {
                process.destroyForcibly();
            }
            LOGGER.debug("Android vibrate command failed: {}", command, t);
            return false;
        }
    }

    private static Object resolveVibrator(Object context) throws Exception {
        String[] serviceNames = {"vibrator_manager", "vibrator"};
        for (String serviceName : serviceNames) {
            Object service = context.getClass()
                    .getMethod("getSystemService", String.class)
                    .invoke(context, serviceName);
            if (service == null) {
                continue;
            }
            // Android 12+ 的 VibratorManager 通过 getDefaultVibrator() 返回实际 Vibrator
            if ("vibrator_manager".equals(serviceName)) {
                try {
                    Object defaultVibrator = service.getClass()
                            .getMethod("getDefaultVibrator")
                            .invoke(service);
                    if (defaultVibrator != null) {
                        return defaultVibrator;
                    }
                } catch (Throwable ignored) {
                    // 非 VibratorManager 实现时继续尝试直接调用
                }
            }
            if (hasVibrateMethod(service.getClass())) {
                return service;
            }
        }
        return null;
    }

    private static boolean hasVibrateMethod(Class<?> vibratorClass) {
        for (Method method : vibratorClass.getMethods()) {
            if ("vibrate".equals(method.getName())) {
                return true;
            }
        }
        return false;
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
        Object app = invokeStatic("android.app.ActivityThread", "currentApplication");
        if (app != null) {
            return app;
        }

        try {
            Object activityThread = invokeStatic("android.app.ActivityThread", "currentActivityThread");
            if (activityThread != null) {
                Object threadApp = activityThread.getClass()
                        .getMethod("getApplication")
                        .invoke(activityThread);
                if (threadApp != null) {
                    return threadApp;
                }
            }
        } catch (Throwable ignored) {
            // 尝试下一个 Android 入口
        }

        return invokeStatic("android.app.AppGlobals", "getInitialApplication");
    }

    private static Object invokeStatic(String className, String methodName) {
        try {
            Class<?> clazz = Class.forName(className);
            Object value = clazz.getMethod(methodName).invoke(null);
            return value;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
