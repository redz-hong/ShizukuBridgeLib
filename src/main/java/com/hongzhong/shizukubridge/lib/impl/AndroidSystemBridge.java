package com.hongzhong.shizukubridge.lib.impl;

import com.hongzhong.shizukubridge.lib.api.ISystemBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Android 端的系统桥接实现。
 *
 * <p>文件读写复用 {@link PcSystemBridge}。提示音与震动采用分层实现：
 * 先尝试通过 Minecraft 客户端声音系统或 Android 框架反射（{@code VibratorManager} /
 * {@code Vibrator} / {@code VibrationEffect} / {@code RingtoneManager}）完成真实设备效果，
 * 在 FCL/Pojav 等无法访问 Android 框架类的独立 JVM 中再回退到可用的系统命令或
 * Minecraft 声音事件；任何失败均只记录日志，不影响游戏与 HTTPS 服务。</p>
 */
public final class AndroidSystemBridge implements ISystemBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");

    private static final long MAX_VIBRATE_MILLIS = 60_000L;
    private static final long SHELL_COMMAND_TIMEOUT_SECONDS = 3L;
    private static final int DEFAULT_AMPLITUDE = -1;
    private static final int API_LEVEL_S = 31;
    private static final int RINGTONE_TYPE_RINGTONE = 1;
    private static final int RINGTONE_TYPE_NOTIFICATION = 2;
    private static final int RINGTONE_TYPE_ALARM = 4;
    private static final String DEFAULT_FALLBACK_SOUND_ID = "minecraft:block.note_block.bell";
    private static final String ALARM_FALLBACK_SOUND_ID = "minecraft:block.note_block.pling";
    private static final String RINGTONE_FALLBACK_SOUND_ID = "minecraft:block.note_block.chime";

    /**
     * 独立 JVM 中无法反射访问 Android 框架，震动命令改为异步执行，
     * 避免在客户端渲染线程上等待外部进程。
     */
    private static final ExecutorService VIBRATE_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "shizukubridge-android-vibrate");
        thread.setDaemon(true);
        return thread;
    });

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
        String trimmed = soundId.trim();

        // 1. Minecraft 客户端声音系统（含系统提示音别名与已注册声音 ID 校验）
        if (PcSystemBridge.tryPlayRegisteredSound(trimmed)) {
            LOGGER.info(
                    "[Android] playSystemSound played via Minecraft sound system (soundId={})",
                    trimmed
            );
            return;
        }

        // 2. Android 框架 RingtoneManager（通知 / 铃声 / 闹钟）
        if (tryPlayAndroidRingtone(trimmed)) {
            LOGGER.info(
                    "[Android] playSystemSound played via Android ringtone (soundId={})",
                    trimmed
            );
            return;
        }

        // 3. 无法访问 Android 框架时的兜底：按提示音类型映射到原版声音事件
        String fallbackSoundId = fallbackMinecraftSoundId(trimmed);
        if (PcSystemBridge.tryPlayRegisteredSound(fallbackSoundId)) {
            LOGGER.info(
                    "[Android] playSystemSound played via fallback Minecraft sound (soundId={}, fallback={})",
                    trimmed,
                    fallbackSoundId
            );
            return;
        }

        LOGGER.warn("[Android] playSystemSound unavailable in this runtime (soundId={})", trimmed);
    }

    @Override
    public void vibrate(long milliseconds) {
        if (milliseconds <= 0) {
            LOGGER.debug("Android vibrate skipped: milliseconds={}", milliseconds);
            return;
        }
        long duration = Math.min(milliseconds, MAX_VIBRATE_MILLIS);
        if (duration != milliseconds) {
            LOGGER.warn(
                    "Android vibrate duration clamped to {} ms (requested={})",
                    duration,
                    milliseconds
            );
        }

        // 1. Android 框架 VibratorManager / Vibrator（与 ShizukuBridge CapabilityExecutor 对齐）
        if (tryFrameworkVibrate(duration)) {
            LOGGER.info("[Android] vibrate called (milliseconds={})", duration);
            return;
        }

        // 2. 独立 JVM 无法访问 Android 框架：异步执行系统 cmd 震动命令
        try {
            VIBRATE_EXECUTOR.execute(() -> {
                try {
                    if (tryCommandVibrate(duration)) {
                        LOGGER.info(
                                "[Android] vibrate called via shell command (milliseconds={})",
                                duration
                        );
                    } else {
                        LOGGER.warn(
                                "[Android] vibrate unavailable in this runtime (milliseconds={})",
                                duration
                        );
                    }
                } catch (Throwable t) {
                    LOGGER.warn(
                            "[Android] vibrate shell fallback failed (milliseconds={})",
                            duration,
                            t
                    );
                }
            });
        } catch (Throwable t) {
            LOGGER.warn(
                    "[Android] vibrate task could not be scheduled (milliseconds={})",
                    duration,
                    t
            );
        }
    }

    private static boolean tryFrameworkVibrate(long milliseconds) {
        try {
            Object context = currentApplication();
            if (context == null) {
                return false;
            }

            int apiLevel = androidApiLevel();
            Object vibrator = resolveVibrator(context, apiLevel);
            if (vibrator == null) {
                return false;
            }
            if (!canVibrate(vibrator)) {
                LOGGER.debug("Android vibrator reported unavailable for vibration");
                return false;
            }

            Object effect = createVibrationEffect(milliseconds);
            if (effect != null) {
                try {
                    Class<?> effectClass = Class.forName("android.os.VibrationEffect");
                    Class<?> vibratorClass = Class.forName("android.os.Vibrator");
                    Method vibrateWithEffect = vibratorClass.getMethod("vibrate", effectClass);
                    vibrateWithEffect.invoke(vibrator, effect);
                    return true;
                } catch (Throwable t) {
                    LOGGER.debug(
                            "Android Vibrator.vibrate(VibrationEffect) failed, trying legacy API",
                            t
                    );
                }
            }

            try {
                Class<?> vibratorClass = Class.forName("android.os.Vibrator");
                vibratorClass.getMethod("vibrate", long.class).invoke(vibrator, milliseconds);
                return true;
            } catch (Throwable t) {
                LOGGER.debug("Android legacy Vibrator.vibrate(long) failed", t);
                return false;
            }
        } catch (Throwable t) {
            LOGGER.debug("Android vibrate reflection failed", t);
            return false;
        }
    }

    private static int androidApiLevel() {
        try {
            Class<?> versionClass = Class.forName("android.os.Build$VERSION");
            Field sdkInt = versionClass.getField("SDK_INT");
            Object value = sdkInt.get(null);
            if (value instanceof Integer level) {
                return level;
            }
        } catch (Throwable ignored) {
            // 非 Android 运行时（如独立 JVM）无法访问 Build.VERSION
        }
        return -1;
    }

    private static Object resolveVibrator(Object context, int apiLevel) {
        if (apiLevel < 0 || apiLevel >= API_LEVEL_S) {
            Object manager = invokeGetSystemService(context, "vibrator_manager");
            Object vibrator = invokeNoArg("android.os.VibratorManager", "getDefaultVibrator", manager);
            if (vibrator != null) {
                return vibrator;
            }
        }

        Object direct = invokeGetSystemService(context, "vibrator");
        if (direct != null) {
            return direct;
        }

        if (apiLevel >= 0 && apiLevel < API_LEVEL_S) {
            // 部分 ROM 仍提供 VibratorManager 服务时再试一次
            Object manager = invokeGetSystemService(context, "vibrator_manager");
            return invokeNoArg("android.os.VibratorManager", "getDefaultVibrator", manager);
        }
        return null;
    }

    private static Object invokeGetSystemService(Object context, String serviceName) {
        if (context == null) {
            return null;
        }
        try {
            Class<?> contextClass = Class.forName("android.content.Context");
            return contextClass.getMethod("getSystemService", String.class).invoke(context, serviceName);
        } catch (Throwable t) {
            LOGGER.debug("Android Context.getSystemService({}) failed", serviceName, t);
            return null;
        }
    }

    private static Object invokeNoArg(String className, String methodName, Object target) {
        if (target == null) {
            return null;
        }
        try {
            Class<?> clazz = Class.forName(className);
            return clazz.getMethod(methodName).invoke(target);
        } catch (Throwable t) {
            LOGGER.debug("Android reflection call {}.{} failed", className, methodName, t);
            return null;
        }
    }

    /**
     * 与 ShizukuBridge CapabilityExecutor 对齐：先检查 hasVibrator()，
     * 并在可用时通过反射检查部分 ROM 提供的 canVibrate()。
     */
    private static boolean canVibrate(Object vibrator) {
        try {
            Class<?> vibratorClass = Class.forName("android.os.Vibrator");
            Object hasVibrator = vibratorClass.getMethod("hasVibrator").invoke(vibrator);
            if (hasVibrator instanceof Boolean available && !available) {
                return false;
            }
        } catch (Throwable t) {
            LOGGER.debug("Android Vibrator.hasVibrator() reflection failed", t);
        }

        try {
            Class<?> vibratorClass = Class.forName("android.os.Vibrator");
            Object canVibrate = vibratorClass.getMethod("canVibrate").invoke(vibrator);
            if (canVibrate instanceof Boolean allowed && !allowed) {
                return false;
            }
        } catch (NoSuchMethodException ignored) {
            // 公开 SDK 无 canVibrate()，以 hasVibrator() 的结果为准
        } catch (Throwable t) {
            LOGGER.debug("Android Vibrator.canVibrate() reflection failed", t);
        }
        return true;
    }

    private static Object createVibrationEffect(long milliseconds) {
        try {
            Class<?> effectClass = Class.forName("android.os.VibrationEffect");
            try {
                Object oneShot = effectClass
                        .getMethod("createOneShot", long.class, int.class)
                        .invoke(null, milliseconds, DEFAULT_AMPLITUDE);
                if (oneShot != null) {
                    return oneShot;
                }
            } catch (Throwable t) {
                LOGGER.debug("Android VibrationEffect.createOneShot failed", t);
            }
            try {
                // 与 CapabilityExecutor 的 createWaveform(pattern, -1) 对齐：
                // timings 首元素是关闭时长，需补 0 才会立即开始震动
                Object waveform = effectClass
                        .getMethod("createWaveform", long[].class, int.class)
                        .invoke(null, new long[]{0L, milliseconds}, DEFAULT_AMPLITUDE);
                if (waveform != null) {
                    return waveform;
                }
            } catch (Throwable t) {
                LOGGER.debug("Android VibrationEffect.createWaveform failed", t);
            }
            return null;
        } catch (Throwable t) {
            LOGGER.debug("Android VibrationEffect unavailable", t);
            return null;
        }
    }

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
            try {
                process.getOutputStream().close();
            } catch (Throwable ignored) {
                // 忽略关闭标准输入失败
            }

            ByteArrayOutputStream output = new ByteArrayOutputStream();
            Process startedProcess = process;
            Thread drainer = new Thread(() -> {
                try (InputStream in = startedProcess.getInputStream()) {
                    in.transferTo(output);
                } catch (Throwable ignored) {
                    // 进程结束时读取失败可忽略
                }
            }, "shizukubridge-android-shell-output");
            drainer.setDaemon(true);
            drainer.start();

            if (!process.waitFor(SHELL_COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                joinQuietly(drainer);
                LOGGER.debug("Android vibrate command timed out: {}", command);
                return false;
            }

            joinQuietly(drainer);
            int exitCode = process.exitValue();
            String outputText = output.toString(StandardCharsets.UTF_8).trim();
            if (exitCode != 0) {
                LOGGER.debug(
                        "Android vibrate command failed (exit={}): {} -> {}",
                        exitCode,
                        command,
                        outputText
                );
                return false;
            }
            if (indicatesCommandFailure(outputText)) {
                LOGGER.debug(
                        "Android vibrate command reported failure: {} -> {}",
                        command,
                        outputText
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

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(500L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean indicatesCommandFailure(String outputText) {
        if (outputText == null || outputText.isEmpty()) {
            return false;
        }
        String lower = outputText.toLowerCase(Locale.ROOT);
        return lower.contains("error")
                || lower.contains("exception")
                || lower.contains("permission denial")
                || lower.contains("unknown command")
                || lower.contains("usage:");
    }

    private static int ringtoneTypeFor(String soundId) {
        String normalized = soundId.toLowerCase(Locale.ROOT);
        if (normalized.contains("alarm") || normalized.contains("alert")
                || normalized.contains("warning")) {
            return RINGTONE_TYPE_ALARM;
        }
        if (normalized.contains("ring") || normalized.contains("call")
                || normalized.contains("phone")) {
            return RINGTONE_TYPE_RINGTONE;
        }
        return RINGTONE_TYPE_NOTIFICATION;
    }

    private static String fallbackMinecraftSoundId(String soundId) {
        return switch (ringtoneTypeFor(soundId)) {
            case RINGTONE_TYPE_ALARM -> ALARM_FALLBACK_SOUND_ID;
            case RINGTONE_TYPE_RINGTONE -> RINGTONE_FALLBACK_SOUND_ID;
            default -> DEFAULT_FALLBACK_SOUND_ID;
        };
    }

    private static boolean tryPlayAndroidRingtone(String soundId) {
        try {
            Object context = currentApplication();
            if (context == null) {
                return false;
            }

            int toneType = ringtoneTypeFor(soundId);
            Class<?> ringtoneManagerClass = Class.forName("android.media.RingtoneManager");
            Object uri = null;
            try {
                uri = ringtoneManagerClass.getMethod("getDefaultUri", int.class).invoke(null, toneType);
            } catch (Throwable t) {
                LOGGER.debug("Android RingtoneManager.getDefaultUri failed", t);
            }
            if (uri == null) {
                try {
                    Class<?> contextClass = Class.forName("android.content.Context");
                    uri = ringtoneManagerClass
                            .getMethod("getActualDefaultRingtoneUri", contextClass, int.class)
                            .invoke(null, context, toneType);
                } catch (Throwable t) {
                    LOGGER.debug("Android RingtoneManager.getActualDefaultRingtoneUri failed", t);
                }
            }
            if (uri == null) {
                return false;
            }

            Object ringtone;
            try {
                Class<?> contextClass = Class.forName("android.content.Context");
                Class<?> uriClass = Class.forName("android.net.Uri");
                ringtone = ringtoneManagerClass
                        .getMethod("getRingtone", contextClass, uriClass)
                        .invoke(null, context, uri);
            } catch (Throwable t) {
                LOGGER.debug("Android RingtoneManager.getRingtone failed", t);
                return false;
            }
            if (ringtone == null) {
                return false;
            }

            stopActiveRingtone();
            try {
                Class<?> ringtoneClass = Class.forName("android.media.Ringtone");
                ringtoneClass.getMethod("play").invoke(ringtone);
            } catch (Throwable t) {
                LOGGER.debug("Android Ringtone.play failed", t);
                return false;
            }
            activeRingtone = ringtone;
            return true;
        } catch (Throwable t) {
            LOGGER.debug("Android ringtone reflection failed", t);
            return false;
        }
    }

    private static void stopActiveRingtone() {
        Object previous = activeRingtone;
        activeRingtone = null;
        if (previous == null) {
            return;
        }
        try {
            Class<?> ringtoneClass = Class.forName("android.media.Ringtone");
            ringtoneClass.getMethod("stop").invoke(previous);
        } catch (Throwable ignored) {
            // 忽略旧提示音停止失败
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
                Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
                Object threadApp = activityThreadClass.getMethod("getApplication")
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
            return clazz.getMethod(methodName).invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
