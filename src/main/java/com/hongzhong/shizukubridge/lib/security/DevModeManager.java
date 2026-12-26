package com.hongzhong.shizukubridge.lib.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 作者模式（devMode）验证与内存状态管理。
 *
 * <h2>安全说明</h2>
 * <ul>
 *   <li><b>硬编码随机盐 + PBKDF2-SHA256 210000 次迭代</b>：代码中只保存随机盐与
 *       派生后的密码哈希，不包含明文作者密码。攻击者拿到源码后无法直接还原密码，
 *       只能对 210000 次迭代的慢哈希进行离线爆破。</li>
 *   <li><b>恒定时间比较</b>：使用 {@link MessageDigest#isEqual(byte[], byte[])}
 *       比较派生结果与硬编码哈希，避免根据响应时间猜测哈希前缀的时序攻击。</li>
 *   <li><b>绝不持久化</b>：{@link #DEV_MODE} 只是进程内的 {@link AtomicBoolean}，
 *       不会写入任何配置文件、NBT、SharedPreferences 或磁盘；Minecraft 服务端停止、
 *       退出或重启后自动回到 {@code false}，并在服务端生命周期回调中显式
 *       {@link #reset()}，防止集成服务端同 JVM 重开世界时状态残留。</li>
 *   <li><b>仅服务端控制</b>：客户端没有任何解锁入口或 devMode 开关，所有白名单
 *       绕过判定均由 Minecraft 服务端完成，并通过 HTTPS 轮询下发的模式位告知客户端。</li>
 * </ul>
 *
 * <p>注意：作者密码只应通过游戏内/控制台 {@code /sbl dev unlock <password>} 输入，
 * 不要在聊天公屏、日志或提交记录中泄露。</p>
 */
public final class DevModeManager {
    /** PBKDF2 迭代次数（与需求一致：210000 次）。 */
    public static final int PBKDF2_ITERATIONS = 210_000;
    public static final String PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int KEY_BITS = 256;

    // 随机 16 字节盐（Base64）。更换作者密码时同时替换 SALT_B64 与 AUTHOR_HASH_B64。
    private static final String SALT_B64 = "YX1ijiJbR9MpQKKWGcO7Ng==";
    // PBKDF2-SHA256(authorPassword, salt, 210000, 256 bits) 的 Base64 结果。
    // 仅保存哈希，不保存明文密码。
    private static final String AUTHOR_HASH_B64 = "wsFQ4rMs/DNW1ZF33jaEE8I13ndGDXrmMddkf02sgNI=";

    private static final byte[] SALT = Base64.getDecoder().decode(SALT_B64);
    private static final byte[] EXPECTED_HASH = Base64.getDecoder().decode(AUTHOR_HASH_B64);

    /** 只存在于内存中的作者模式状态；绝不写入磁盘。 */
    private static final AtomicBoolean DEV_MODE = new AtomicBoolean(false);

    private DevModeManager() {
        throw new AssertionError("No instances");
    }

    /**
     * 校验作者密码并在成功后开启 devMode。
     *
     * @return 密码正确返回 {@code true}；否则返回 {@code false} 且状态不变
     */
    public static boolean unlock(String password) {
        // 无论密码是否正确都执行完整的 PBKDF2 派生与恒定时间比较；
        // 失败时不修改当前 devMode 状态。
        boolean matches = verify(password);
        if (matches) {
            DEV_MODE.set(true);
        }
        return matches;
    }

    /**
     * 使用硬编码盐现场派生 PBKDF2-SHA256 哈希并与硬编码哈希做恒定时间比较。
     */
    public static boolean verify(String password) {
        String candidate = password == null ? "" : password;
        char[] chars = candidate.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, SALT, PBKDF2_ITERATIONS, KEY_BITS);
        try {
            byte[] derived = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
                    .generateSecret(spec)
                    .getEncoded();
            return MessageDigest.isEqual(EXPECTED_HASH, derived);
        } catch (Exception e) {
            // 算法不可用等异常按校验失败处理，不泄露内部细节。
            return false;
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }

    /** 当前是否处于作者模式（仅内存状态）。 */
    public static boolean isEnabled() {
        return DEV_MODE.get();
    }

    /**
     * 手动锁定作者模式。
     *
     * @return 之前处于开启状态返回 {@code true}
     */
    public static boolean lock() {
        return DEV_MODE.getAndSet(false);
    }

    /** 服务端启动/停止时强制复位，保证 Minecraft 重启或重开世界后自动失效。 */
    public static void reset() {
        DEV_MODE.set(false);
    }
}
