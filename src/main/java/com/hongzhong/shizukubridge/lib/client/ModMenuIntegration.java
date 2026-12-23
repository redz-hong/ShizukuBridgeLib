package com.hongzhong.shizukubridge.lib.client;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.fabricmc.loader.api.FabricLoader;

/**
 * ModMenu 可选集成入口。
 *
 * <p>仅当 ModMenu 与 Cloth Config API 同时安装时才提供游戏内配置界面；未安装时
 * ModMenu 不会加载本入口，或直接返回无界面工厂。</p>
 */
public final class ModMenuIntegration implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        if (!FabricLoader.getInstance().isModLoaded("cloth-config")) {
            return screen -> null;
        }
        return ClothConfigScreenFactory::create;
    }
}
