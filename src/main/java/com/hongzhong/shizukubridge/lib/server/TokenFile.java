package com.hongzhong.shizukubridge.lib.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * {@code .sbltoken} 特殊格式 Token 文件的读写。
 *
 * <p>文件只保存带盐慢哈希，不保存明文 Token。</p>
 */
public final class TokenFile {
    public static final String FILE_NAME = ".sbltoken";
    private static final String HEADER =
            "# ShizukuBridge Lib token credential (salted PBKDF2 hash, NOT plaintext token)";

    private TokenFile() {
        throw new AssertionError("No instances");
    }

    public static Path resolve(Path configFile) {
        Path parent = configFile.toAbsolutePath().getParent();
        return parent == null ? Path.of(FILE_NAME) : parent.resolve(FILE_NAME);
    }

    /**
     * 读取并校验 {@code .sbltoken} 文件中的序列化凭据；文件不存在时返回 {@code null}。
     */
    public static String readSerialized(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            TokenCredential credential = TokenCredential.parse(trimmed);
            return credential.serialize();
        }
        return null;
    }

    /**
     * 将明文 Token 转换为带盐慢哈希并原子写入 {@code .sbltoken}。
     */
    public static void write(Path file, String token) throws IOException {
        TokenCredential credential = TokenCredential.create(token);
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String content = HEADER + System.lineSeparator()
                + credential.serialize() + System.lineSeparator();
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(
                temp,
                content,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );
        restrictPermissions(temp);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        restrictPermissions(file);
    }

    public static boolean delete(Path file) throws IOException {
        if (file == null) {
            return false;
        }
        return Files.deleteIfExists(file);
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException | SecurityException ignored) {
            // 非 POSIX 文件系统时忽略
        }
    }
}
