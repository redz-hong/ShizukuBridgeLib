package com.hongzhong.shizukubridge.lib.util;

import java.util.Locale;

/**
 * 运行平台检测工具。
 *
 * <p>只读取 JVM 系统属性 {@code os.name}，不依赖任何 Android 或 Windows 专属类，
 * 因此同一份字节码可以在 PC 与 Android 上的 JVM 中安全加载。</p>
 */
public final class PlatformUtil {
    private static final String OS_NAME_PROPERTY = "os.name";

    private PlatformUtil() {
        throw new AssertionError("No instances");
    }

    /**
     * 判断当前是否为 Android 环境。
     *
     * <p>当 {@code os.name}（忽略大小写）包含 {@code android} 时返回 {@code true}。</p>
     *
     * @return Android 环境返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isAndroid() {
        return readOsName().contains("android");
    }

    /**
     * 判断当前是否为 Windows 环境。
     *
     * <p>当 {@code os.name}（忽略大小写）以 {@code windows} 开头时返回 {@code true}。</p>
     *
     * @return Windows 环境返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isWindows() {
        return readOsName().startsWith("windows");
    }

    private static String readOsName() {
        String osName = System.getProperty(OS_NAME_PROPERTY, "");
        return osName == null ? "" : osName.toLowerCase(Locale.ROOT);
    }
}
