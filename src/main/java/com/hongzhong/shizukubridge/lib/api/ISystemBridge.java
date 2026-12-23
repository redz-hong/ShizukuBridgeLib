package com.hongzhong.shizukubridge.lib.api;

/**
 * 系统能力桥接接口。
 *
 * <p>对上层模组暴露平台无关的文件与设备能力；具体实现由 {@code ShizukuBridgeLib}
 * 在初始化时按运行平台选择。其他模组应通过 {@code ShizukuBridgeLib.getBridge()} 获取实例，
 * 不要自行实例化实现类。</p>
 */
public interface ISystemBridge {
    /**
     * 读取指定路径文件的全部字节。
     *
     * @param path 文件路径（绝对路径或相对路径）
     * @return 文件内容；路径非法或读取失败时返回 {@code null}
     */
    byte[] readFile(String path);

    /**
     * 将字节数组写入指定路径，已有内容会被覆盖。
     *
     * @param path 目标文件路径（绝对路径或相对路径）
     * @param data 要写入的字节，不能为 {@code null}
     * @return 写入成功返回 {@code true}，参数非法或写入失败时返回 {@code false}
     */
    boolean writeFile(String path, byte[] data);

    /**
     * 播放系统提示音。
     *
     * @param soundId 平台相关的提示音标识
     */
    void playSystemSound(String soundId);

    /**
     * 触发设备震动。
     *
     * @param milliseconds 震动时长（毫秒）
     */
    void vibrate(long milliseconds);
}
