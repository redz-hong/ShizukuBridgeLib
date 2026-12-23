package com.hongzhong.shizukubridge.lib.client;

import com.hongzhong.shizukubridge.lib.command.BridgeCommandTree;
import com.hongzhong.shizukubridge.lib.impl.PcSystemBridge;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.text.Text;

/**
 * 客户端入口：注册客户端测试指令，使单人游戏（即使未开启作弊）也能直接执行。
 */
public final class ShizukuBridgeClient implements ClientModInitializer {
    private static final BridgeCommandTree.SourceAdapter<FabricClientCommandSource> CLIENT_ADAPTER =
            new BridgeCommandTree.SourceAdapter<>() {
                @Override
                public void info(FabricClientCommandSource source, String message) {
                    source.sendFeedback(Text.literal("[ShizukuBridge] " + message));
                }

                @Override
                public void success(FabricClientCommandSource source, String message) {
                    source.sendFeedback(Text.literal("[ShizukuBridge] " + message));
                }

                @Override
                public void error(FabricClientCommandSource source, String message) {
                    source.sendError(Text.literal("[ShizukuBridge] " + message));
                }

                @Override
                public boolean canUse(FabricClientCommandSource source) {
                    return true;
                }
            };

    @Override
    public void onInitializeClient() {
        PcSystemBridge.setSoundHandler(soundId -> {
            if (!ClientSoundPlayer.play(soundId)) {
                throw new IllegalArgumentException("Unknown or invalid soundId: " + soundId);
            }
        });
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess) -> BridgeCommandTree.register(dispatcher, CLIENT_ADAPTER)
        );
    }
}
