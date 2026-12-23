package com.hongzhong.shizukubridge.lib.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * 本地 HTTPS 桥接服务配置。
 *
 * <p>Token 持久化在配置目录下的 {@code .sbltoken} 特殊格式文件中，只保存带随机盐的
 * PBKDF2 慢哈希，不再写入 {@code shizukubridge-lib.properties} 明文。首次启动时若检测到
 * 旧版配置文件 / 旧 Token 文件 / 应用私有明文 Token 文件中的 Token，会自动迁移为哈希并
 * 清理配置中的明文。</p>
 *
 * <p>配置文件仅保存端口：</p>
 * <pre>
 * port=47110
 * </pre>
 */
public final class BridgeServerConfig {
    public static final int DEFAULT_PORT = 47110;

    private static final Logger LOGGER = LoggerFactory.getLogger("shizukubridge_lib");
    private static final String TOKEN_PROPERTY = "shizukubridge.token";
    private static final String PORT_PROPERTY = "shizukubridge.port";
    private static final String CONFIG_PROPERTY = "shizukubridge.config";
    private static final String TOKEN_ENV = "SHIZUKUBRIDGE_TOKEN";
    private static final String CONFIG_FILE_NAME = "shizukubridge-lib.properties";
    private static final String LEGACY_TOKEN_FILE_NAME = "shizukubridge-token.txt";
    private static final Path APP_TOKEN_FILE = Path.of(
            "/data/data/com.hongzhong.shizukubridge/files/token.txt"
    );

    private static volatile String sessionToken;

    private final int port;
    private final TokenCredential credential;
    private final Path configFile;
    private final Path tokenFile;

    private BridgeServerConfig(
            int port,
            TokenCredential credential,
            Path configFile,
            Path tokenFile
    ) {
        this.port = port;
        this.credential = credential;
        this.configFile = configFile;
        this.tokenFile = tokenFile;
    }

    public static BridgeServerConfig load() {
        Path configFile = resolveConfigFile();
        Path tokenFile = TokenFile.resolve(configFile);
        Properties properties = loadProperties(configFile);

        TokenCredential credential = loadStoredCredential(tokenFile);
        String runtimeToken = firstNonBlank(
                System.getProperty(TOKEN_PROPERTY),
                System.getenv(TOKEN_ENV)
        );
        if (runtimeToken != null) {
            if (credential == null || !credential.verify(runtimeToken)) {
                // 系统属性/环境变量优先，并在缺少哈希文件时自动落盘
                credential = TokenCredential.create(runtimeToken);
                if (!Files.isRegularFile(tokenFile)) {
                    try {
                        TokenFile.write(tokenFile, runtimeToken);
                        LOGGER.info("Stored token as salted hash in '{}'", tokenFile);
                    } catch (IOException e) {
                        LOGGER.warn("Failed to persist token hash to '{}'", tokenFile, e);
                    }
                }
            }
            sessionToken = runtimeToken;
        }

        if (credential == null) {
            String legacyToken = firstNonBlank(
                    properties.getProperty("token"),
                    readPlainTokenFile(configFile.resolveSibling(LEGACY_TOKEN_FILE_NAME)),
                    readPlainTokenFile(APP_TOKEN_FILE)
            );
            if (legacyToken != null) {
                try {
                    TokenFile.write(tokenFile, legacyToken);
                    LOGGER.info(
                            "Migrated plaintext token to salted hash file '{}'; plaintext sources were cleaned up",
                            tokenFile
                    );
                } catch (IOException e) {
                    LOGGER.warn("Failed to write migrated token hash to '{}'", tokenFile, e);
                }
                try {
                    credential = TokenCredential.create(legacyToken);
                } catch (RuntimeException e) {
                    LOGGER.warn("Failed to hash migrated token", e);
                }
                sessionToken = legacyToken;
            }
        }

        if (credential != null) {
            cleanupLegacyPlaintext(configFile);
        }

        int port = parsePort(
                System.getProperty(PORT_PROPERTY),
                System.getenv("SHIZUKUBRIDGE_PORT"),
                properties.getProperty("port")
        );
        return new BridgeServerConfig(port, credential, configFile, tokenFile);
    }

    public int getPort() {
        return port;
    }

    /**
     * 返回当前会话中可用的明文 Token（由本次启动迁移、系统属性、环境变量或
     * {@link #saveToken(String)} 提供）；仅存哈希且无运行时明文时返回空字符串。
     *
     * <p>该值只驻留内存，不写回配置文件。</p>
     */
    public String getToken() {
        String current = sessionToken;
        return current == null ? "" : current;
    }

    public boolean hasRuntimeToken() {
        String current = sessionToken;
        return current != null && !current.isBlank();
    }

    public boolean hasToken() {
        return credential != null;
    }

    public TokenCredential getCredential() {
        return credential;
    }

    public boolean verifyToken(String providedToken) {
        TokenCredential current = credential;
        return current != null && current.verify(providedToken);
    }

    public Path getConfigFile() {
        return configFile;
    }

    public Path getTokenFile() {
        return tokenFile;
    }

    /**
     * 将明文 Token 写入 {@code .sbltoken}（带盐慢哈希）并更新当前会话明文。
     *
     * @return 写入的 {@code .sbltoken} 路径
     */
    public static Path saveToken(String token) throws IOException {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("token must not be blank");
        }
        String trimmed = token.trim();
        Path configFile = resolveConfigFile();
        Path tokenFile = TokenFile.resolve(configFile);
        TokenFile.write(tokenFile, trimmed);
        sessionToken = trimmed;
        cleanupLegacyPlaintext(configFile);
        return tokenFile;
    }

    /**
     * 删除 {@code .sbltoken} 并清除当前会话明文。
     *
     * @return 是否删除了已存在的 Token 文件
     */
    public static boolean clearToken() throws IOException {
        sessionToken = null;
        Path configFile = resolveConfigFile();
        return TokenFile.delete(TokenFile.resolve(configFile));
    }

    /**
     * 持久化端口配置（配置文件只保留端口等非敏感配置，始终移除 token 字段）。
     */
    public static void savePort(int port) throws IOException {
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 1 and 65535");
        }
        Path configFile = resolveConfigFile();
        Path parent = configFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        List<String> lines = new ArrayList<>();
        boolean portReplaced = false;
        boolean changed = false;
        if (Files.isRegularFile(configFile)) {
            for (String line : Files.readAllLines(configFile, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (isTokenLine(trimmed)) {
                    changed = true;
                    continue;
                }
                if (isKeyLine(trimmed, "port")) {
                    lines.add("port=" + port);
                    portReplaced = true;
                    changed = changed || !line.equals("port=" + port);
                    continue;
                }
                lines.add(line);
            }
        }
        if (!portReplaced) {
            lines.add("port=" + port);
            changed = true;
        }
        if (changed || !Files.isRegularFile(configFile)) {
            Files.write(
                    configFile,
                    (String.join(System.lineSeparator(), lines) + System.lineSeparator())
                            .getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );
        }
    }

    /**
     * 获取当前配置文件路径（供配置界面与指令显示）。
     */
    public static Path currentConfigFile() {
        return resolveConfigFile();
    }

    private static TokenCredential loadStoredCredential(Path tokenFile) {
        try {
            String serialized = TokenFile.readSerialized(tokenFile);
            if (serialized == null) {
                return null;
            }
            return TokenCredential.parse(serialized);
        } catch (Exception e) {
            LOGGER.warn(
                    "Failed to read token credential '{}'; the file may be corrupted",
                    tokenFile,
                    e
            );
            return null;
        }
    }

    /**
     * 清理旧版明文 Token：移除属性文件中的 token 字段并删除配置目录旧 token txt。
     * 不删除 ShizukuBridge 应用私有目录下的旧文件，避免越权修改其他应用数据。
     */
    private static void cleanupLegacyPlaintext(Path configFile) {
        try {
            if (Files.isRegularFile(configFile)) {
                List<String> original = Files.readAllLines(configFile, StandardCharsets.UTF_8);
                List<String> cleaned = new ArrayList<>();
                boolean removed = false;
                for (String line : original) {
                    if (isTokenLine(line.trim())) {
                        removed = true;
                        continue;
                    }
                    cleaned.add(line);
                }
                if (removed) {
                    Files.write(
                            configFile,
                            (cleaned.isEmpty()
                                    ? ""
                                    : String.join(System.lineSeparator(), cleaned)
                                    + System.lineSeparator())
                                    .getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE
                    );
                    LOGGER.info("Removed plaintext token entry from '{}'", configFile);
                }
            }
            Path legacyTokenFile = configFile.resolveSibling(LEGACY_TOKEN_FILE_NAME);
            if (Files.deleteIfExists(legacyTokenFile)) {
                LOGGER.info("Removed legacy plaintext token file '{}'", legacyTokenFile);
            }
        } catch (IOException | SecurityException e) {
            LOGGER.warn("Failed to clean up legacy plaintext token files", e);
        }
    }

    private static boolean isTokenLine(String trimmedLine) {
        return isKeyLine(trimmedLine, "token");
    }

    private static boolean isKeyLine(String trimmedLine, String key) {
        if (trimmedLine.startsWith("#") || trimmedLine.startsWith("!")) {
            return false;
        }
        return trimmedLine.startsWith(key + "=")
                || trimmedLine.startsWith(key + ":")
                || trimmedLine.startsWith(key + " ");
    }

    private static Properties loadProperties(Path configFile) {
        Properties properties = new Properties();
        if (configFile != null && Files.isRegularFile(configFile)) {
            try (InputStream in = Files.newInputStream(configFile)) {
                properties.load(in);
            } catch (IOException ignored) {
                // 读取失败时使用默认值与其他来源
            }
        }
        return properties;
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
