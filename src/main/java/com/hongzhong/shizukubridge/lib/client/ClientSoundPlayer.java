package com.hongzhong.shizukubridge.lib.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.sound.SoundManager;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

import java.util.Locale;
import java.util.Map;

/**
 * 客户端提示音播放器。
 *
 * <p>优先把 {@code soundId} 解析为 Minecraft 已注册的声音事件（支持
 * {@code namespace:path} 以及省略 {@code minecraft:} 前缀的写法），并把常见的
 * 系统提示音名称（如 {@code notification}、{@code alarm}、{@code ringtone}）
 * 映射到原版声音事件。因此在 FCL/Pojav 等无法访问 Android 框架的独立 JVM 中，
 * 只要 Minecraft 客户端声音系统可用，提示音也能可靠播放。</p>
 */
public final class ClientSoundPlayer {
    /** 默认通知音（映射到原版音符盒）。 */
    public static final String DEFAULT_NOTIFICATION_SOUND = "minecraft:block.note_block.bell";
    /** 默认闹钟音。 */
    public static final String DEFAULT_ALARM_SOUND = "minecraft:block.note_block.pling";
    /** 默认铃声。 */
    public static final String DEFAULT_RINGTONE_SOUND = "minecraft:block.note_block.chime";

    private static final Map<String, String> SYSTEM_SOUND_ALIASES = Map.ofEntries(
            Map.entry("default", DEFAULT_NOTIFICATION_SOUND),
            Map.entry("notification", DEFAULT_NOTIFICATION_SOUND),
            Map.entry("notify", DEFAULT_NOTIFICATION_SOUND),
            Map.entry("message", DEFAULT_NOTIFICATION_SOUND),
            Map.entry("bell", DEFAULT_NOTIFICATION_SOUND),
            Map.entry("ding", DEFAULT_NOTIFICATION_SOUND),
            Map.entry("alarm", DEFAULT_ALARM_SOUND),
            Map.entry("alert", DEFAULT_ALARM_SOUND),
            Map.entry("warning", DEFAULT_ALARM_SOUND),
            Map.entry("timer", DEFAULT_ALARM_SOUND),
            Map.entry("ring", DEFAULT_RINGTONE_SOUND),
            Map.entry("ringtone", DEFAULT_RINGTONE_SOUND),
            Map.entry("call", DEFAULT_RINGTONE_SOUND),
            Map.entry("phone", DEFAULT_RINGTONE_SOUND),
            Map.entry("chime", DEFAULT_RINGTONE_SOUND),
            Map.entry("click", "minecraft:ui.button.click"),
            Map.entry("button", "minecraft:ui.button.click"),
            Map.entry("tap", "minecraft:ui.button.click"),
            Map.entry("ui", "minecraft:ui.button.click"),
            Map.entry("success", "minecraft:entity.experience_orb.pickup"),
            Map.entry("complete", "minecraft:entity.experience_orb.pickup"),
            Map.entry("ok", "minecraft:entity.experience_orb.pickup"),
            Map.entry("confirm", "minecraft:entity.experience_orb.pickup"),
            Map.entry("error", "minecraft:block.note_block.bass"),
            Map.entry("fail", "minecraft:block.note_block.bass"),
            Map.entry("denied", "minecraft:block.note_block.bass"),
            Map.entry("cancel", "minecraft:block.note_block.bass"),
            Map.entry("toast", "minecraft:ui.toast.in")
    );

    private ClientSoundPlayer() {
        throw new AssertionError("No instances");
    }

    /**
     * 解析 {@code soundId} 为已注册的 Minecraft 声音事件。
     *
     * @param soundId 声音 ID、常见系统提示音别名或合法的 Minecraft 声音标识
     * @return 已注册的声音事件；为空、格式非法或未注册时返回 {@code null}
     */
    public static SoundEvent resolveSound(String soundId) {
        if (soundId == null) {
            return null;
        }
        String trimmed = soundId.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        String candidate = SYSTEM_SOUND_ALIASES.getOrDefault(lower, trimmed);
        Identifier identifier = parseIdentifier(candidate);
        if (identifier == null) {
            identifier = parseIdentifier(lower);
        }
        if (identifier == null) {
            return null;
        }

        try {
            if (!Registries.SOUND_EVENT.containsId(identifier)) {
                return null;
            }
            return Registries.SOUND_EVENT.get(identifier);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Identifier parseIdentifier(String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        Identifier identifier = Identifier.tryParse(trimmed);
        if (identifier != null) {
            return identifier;
        }
        if (trimmed.indexOf(':') < 0) {
            return Identifier.tryParse("minecraft:" + trimmed);
        }
        return null;
    }

    /**
     * 通过 Minecraft 客户端声音系统播放提示音。
     *
     * @param soundId 声音 ID 或系统提示音别名
     * @return 已解析为合法声音事件并提交播放返回 {@code true}；否则返回 {@code false}
     */
    public static boolean play(String soundId) {
        SoundEvent soundEvent = resolveSound(soundId);
        if (soundEvent == null) {
            return false;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return false;
        }
        try {
            client.execute(() -> {
                SoundManager soundManager = client.getSoundManager();
                if (soundManager != null) {
                    soundManager.play(PositionedSoundInstance.master(soundEvent, 1.0F));
                }
            });
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
