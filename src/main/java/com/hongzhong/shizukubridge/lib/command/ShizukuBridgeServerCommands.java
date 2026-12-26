package com.hongzhong.shizukubridge.lib.command;

import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

/**
 * 服务端 / 集成服务端指令注册（需要 OP 权限等级 2）。
 */
public final class ShizukuBridgeServerCommands {
    private static final BridgeCommandTree.SourceAdapter<ServerCommandSource> ADAPTER =
            new BridgeCommandTree.SourceAdapter<>() {
                @Override
                public void info(ServerCommandSource source, String message) {
                    source.sendFeedback(() -> Text.literal("[ShizukuBridge] " + message), false);
                }

                @Override
                public void success(ServerCommandSource source, String message) {
                    source.sendFeedback(() -> Text.literal("[ShizukuBridge] " + message), false);
                }

                @Override
                public void error(ServerCommandSource source, String message) {
                    source.sendError(Text.literal("[ShizukuBridge] " + message));
                }

                @Override
                public boolean canUse(ServerCommandSource source) {
                    return source.hasPermissionLevel(2);
                }
            };

    private ShizukuBridgeServerCommands() {
        throw new AssertionError("No instances");
    }

    public static void register(
            com.mojang.brigadier.CommandDispatcher<ServerCommandSource> dispatcher
    ) {
        // 服务端指令树额外注册 tts/notify/shell/dev；安全校验全部在 Minecraft 服务端完成。
        BridgeCommandTree.register(dispatcher, ADAPTER, true);
    }
}
