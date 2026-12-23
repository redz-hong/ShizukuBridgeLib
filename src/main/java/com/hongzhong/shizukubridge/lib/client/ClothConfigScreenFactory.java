package com.hongzhong.shizukubridge.lib.client;

import com.hongzhong.shizukubridge.lib.ShizukuBridgeLib;
import com.hongzhong.shizukubridge.lib.server.BridgeServerConfig;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

/**
 * 基于 Cloth Config API 的可选配置界面（通过 ModMenu 打开）。
 *
 * <p>界面中可修改端口与重新设置 Token；Token 输入框默认为空，保存时只写入
 * {@code .sbltoken} 带盐慢哈希文件，绝不会把明文 Token 写入属性配置文件。</p>
 */
public final class ClothConfigScreenFactory {
    private ClothConfigScreenFactory() {
        throw new AssertionError("No instances");
    }

    public static Screen create(Screen parent) {
        BridgeServerConfig config = BridgeServerConfig.load();
        int[] portValue = {config.getPort()};
        String[] tokenValue = {""};

        ConfigBuilder builder = ConfigBuilder.create()
                .setParentScreen(parent)
                .setTitle(Text.literal("ShizukuBridge Lib"))
                .setSavingRunnable(() -> {
                    try {
                        BridgeServerConfig.savePort(portValue[0]);
                        boolean tokenChanged = false;
                        if (tokenValue[0] != null && !tokenValue[0].isBlank()) {
                            BridgeServerConfig.saveToken(tokenValue[0].trim());
                            tokenChanged = true;
                        }
                        boolean wasRunning = ShizukuBridgeLib.getHttpsServer() != null
                                && ShizukuBridgeLib.getHttpsServer().isRunning();
                        if (wasRunning) {
                            ShizukuBridgeLib.stopHttpsServer();
                            ShizukuBridgeLib.startHttpsServer();
                        }
                        if (tokenChanged) {
                            tokenValue[0] = "";
                        }
                    } catch (Throwable t) {
                        ShizukuBridgeLib.LOGGER.warn("Failed to save ShizukuBridge config", t);
                    }
                });

        ConfigEntryBuilder entryBuilder = builder.getEntryBuilder();
        ConfigCategory category = builder.getOrCreateCategory(Text.literal("ShizukuBridge"));

        category.addEntry(entryBuilder.startIntField(Text.literal("HTTPS Port"), config.getPort())
                .setMin(1)
                .setMax(65535)
                .setDefaultValue(BridgeServerConfig.DEFAULT_PORT)
                .setTooltip(Text.literal("本地 HTTPS 桥接服务监听端口（默认 47110）"))
                .setSaveConsumer(value -> portValue[0] = value)
                .build());

        category.addEntry(entryBuilder.startStrField(
                        Text.literal("Token（留空保持不变）"),
                        ""
                )
                .setDefaultValue("")
                .setTooltip(Text.literal(
                        "填写 ShizukuBridge 应用提供的 Token；保存时仅写入带盐 PBKDF2 哈希到 .sbltoken，不保存明文"
                ))
                .setSaveConsumer(value -> tokenValue[0] = value)
                .build());

        category.addEntry(entryBuilder.startTextDescription(Text.literal(
                "Token 文件（仅保存盐与慢哈希）：" + config.getTokenFile()
                        + "\n当前状态：" + (config.hasToken() ? "已配置" : "未配置")
                        + "；配置文件不再保存明文 token"
        )).build());

        return builder.build();
    }
}
