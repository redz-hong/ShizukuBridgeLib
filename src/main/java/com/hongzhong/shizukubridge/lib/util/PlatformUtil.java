package com.hongzhong.shizukubridge.lib.util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 运行平台检测工具。
 *
 * <p>不直接引用任何 Android 或 Windows 专属类，因此同一份字节码可以在 PC 与 Android
 * 上的 JVM 中安全加载。Android 检测综合 {@code os.name}、JVM 名称、Android 环境变量
 * 与系统目录特征，兼容移动端启动器默认将 {@code os.name} 设为 {@code Linux} 的情况。</p>
 */
public final class PlatformUtil {
    private static final String OS_NAME_PROPERTY = "os.name";
    private static final String[] ANDROID_ENV_KEYS = {
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_ART_ROOT",
            "ANDROID_STORAGE"
    };
    private static final Path[] ANDROID_SYSTEM_PATHS = {
            Path.of("/system/build.prop"),
            Path.of("/system/framework"),
            Path.of("/apex/com.android.art")
    };

    private PlatformUtil() {
        throw new AssertionError("No instances");
    }

    /**
     * 判断当前是否为 Android 环境。
     *
     * <p>满足以下任一条件即返回 {@code true}：</p>
     * <ul>
     *     <li>{@code os.name}（忽略大小写）包含 {@code android}；</li>
     *     <li>{@code java.vm.name} / {@code java.runtime.name} 包含 Android 或 Dalvik 特征；</li>
     *     <li>存在 Android 环境变量（如 {@code ANDROID_ROOT}、{@code ANDROID_DATA}）；</li>
     *     <li>存在 Android 系统目录（如 {@code /system/build.prop}、{@code /system/framework}）。</li>
     * </ul>
     *
     * @return Android 环境返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isAndroid() {
        String osName = readProperty(OS_NAME_PROPERTY);
        if (osName.contains("android")) {
            return true;
        }

        String vmName = readProperty("java.vm.name");
        String runtimeName = readProperty("java.runtime.name");
        if (vmName.contains("android") || vmName.contains("dalvik")
                || runtimeName.contains("android") || runtimeName.contains("dalvik")) {
            return true;
        }

        for (String key : ANDROID_ENV_KEYS) {
            if (hasNonBlankEnv(key)) {
                return true;
            }
        }

        for (Path path : ANDROID_SYSTEM_PATHS) {
            try {
                if (Files.exists(path)) {
                    return true;
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
                // 无权访问时继续尝试其他特征
            }
        }
        return false;
    }

    /**
     * 判断当前是否为 Windows 环境。
     *
     * <p>当 {@code os.name}（忽略大小写）以 {@code windows} 开头时返回 {@code true}。</p>
     *
     * @return Windows 环境返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isWindows() {
        return readProperty(OS_NAME_PROPERTY).startsWith("windows");
    }

    private static String readProperty(String key) {
        String value = System.getProperty(key, "");
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static boolean hasNonBlankEnv(String key) {
        try {
            String value = System.getenv(key);
            return value != null && !value.isBlank();
        } catch (SecurityException ignored) {
            return false;
        }
    }
}
