package com.hongzhong.shizukubridge.lib.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 本地 HTTPS 桥接服务配置。
 *
 * <p>Token 必须由用户从 ShizukuBridge 应用界面复制后提供，服务端不会自行生成。
 * 配置优先级（从高到低）：JVM 系统属性、环境变量、配置文件、ShizukuBridge 应用私有 token 文件。</p>
 *
 * <p>默认配置文件路径为 Fabric 配置目录下的 {@code shizukubridge-lib.properties}：</p>
 * <pre>
 * port=47110
 * token=从 ShizukuBridge 应用复制的 Token
 * </pre>
 */
public final class BridgeServerConfig {
    public static final int DEFAULT_PORT = 47110;

    private static final String TOKEN_PROPERTY = "shizukubridge.token";
    private static final String PORT_PROPERTY = "shizukubridge.port";
    private static final String CONFIG_PROPERTY = "shizukubridge.config";
    private static final String TOKEN_ENV = "SHIZUKUBRIDGE_TOKEN";
    private static final String CONFIG_FILE_NAME = "shizukubridge-lib.properties";
    private static final String TOKEN_FILE_NAME = "shizukubridge-token.txt";
    private static final Path APP_TOKEN_FILE = Path.of(
            "/data/data/com.hongzhong.shizukubridge/files/token.txt"
    );

    private final int port;
    private final String token;
    private final Path configFile;

    private BridgeServerConfig(int port, String token, Path configFile) {
        this.port = port;
        this.token = token;
        this.configFile = configFile;
    }

    public static BridgeServerConfig load() {
        Path configFile = resolveConfigFile();
        Properties properties = new Properties();
        if (Files.isRegularFile(configFile)) {
            try (InputStream in = Files.newInputStream(configFile)) {
                properties.load(in);
            } catch (IOException ignored) {
                // 读取失败时仍继续尝试其他 Token 来源，并在校验时给出提示
            }
        }

        String token = firstNonBlank(
                System.getProperty(TOKEN_PROPERTY),
                System.getenv(TOKEN_ENV),
                properties.getProperty("token")
        );
        if (token == null) {
            token = readPlainTokenFile(configFile.resolveSibling(TOKEN_FILE_NAME));
        }
        if (token == null) {
            token = readPlainTokenFile(APP_TOKEN_FILE);
        }

        int port = parsePort(
                System.getProperty(PORT_PROPERTY),
                System.getenv("SHIZUKUBRIDGE_PORT"),
                properties.getProperty("port")
        );
        return new BridgeServerConfig(port, token == null ? "" : token, configFile);
    }

    public int getPort() {
        return port;
    }

    public String getToken() {
        return token;
    }

    public boolean hasToken() {
        return !token.isBlank();
    }

    public Path getConfigFile() {
        return configFile;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static int parsePort(String... values) {
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            try {
                int parsed = Integer.parseInt(value.trim());
                if (parsed > 0 && parsed <= 65535) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // 尝试下一个来源
            }
        }
        return DEFAULT_PORT;
    }

    private static String readPlainTokenFile(Path file) {
        try {
            if (Files.isRegularFile(file) && Files.isReadable(file)) {
                String content = Files.readString(file, StandardCharsets.UTF_8).trim();
                return content.isEmpty() ? null : content;
            }
        } catch (IOException | SecurityException ignored) {
            // 无权读取时忽略
        }
        return null;
    }

    private static Path resolveConfigFile() {
        String explicit = System.getProperty(CONFIG_PROPERTY);
        if (explicit != null && !explicit.isBlank()) {
            Path path = Path.of(explicit.trim());
            if (Files.isDirectory(path)) {
                return path.resolve(CONFIG_FILE_NAME);
            }
            return path;
        }

        Path configDir = resolveFabricConfigDir();
        return configDir.resolve(CONFIG_FILE_NAME);
    }

    private static Path resolveFabricConfigDir() {
        try {
            Class<?> loaderClass = Class.forName("net.fabricmc.loader.api.FabricLoader");
            Object loader = loaderClass.getMethod("getInstance").invoke(null);
            Object configDir = loaderClass.getMethod("getConfigDir").invoke(loader);
            if (configDir instanceof Path path) {
                return path;
            }
        } catch (Throwable ignored) {
            // 在非 Fabric 环境（如独立测试）下回退到相对 config 目录
        }
        return Path.of("config").toAbsolutePath();
    }
}
