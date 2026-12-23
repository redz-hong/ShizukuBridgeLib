package com.hongzhong.shizukubridge.lib.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

/**
 * 客户端提示音播放器：优先使用 Minecraft 声音系统播放合法声音 ID（如
 * {@code block.note_block.bell}）。
 */
public final class ClientSoundPlayer {
    private ClientSoundPlayer() {
        throw new AssertionError("No instances");
    }

    public static boolean play(String soundId) {
        if (soundId == null || soundId.isBlank()) {
            return false;
        }
        Identifier identifier = Identifier.tryParse(soundId.trim());
        if (identifier == null) {
            return false;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return false;
        }
        client.execute(() -> client.getSoundManager().play(
                PositionedSoundInstance.master(SoundEvent.of(identifier), 1.0F)
        ));
        return true;
    }
}
