package com.mrnpc120.kitbot;

import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.slf4j.Logger;

/** Kit Bot, made by MRNPC_120. */
public class KitBotAddon extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();
    public static final Category CATEGORY = new Category("Kit Bot");

    @Override
    public void onInitialize() {
        LOG.info("Kit Bot by MRNPC_120 loaded");
        Modules.get().add(new KitBotModule());
        Modules.get().add(new AdvertiserModule());
        Modules.get().add(new FixedTpModule());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "com.mrnpc120.kitbot";
    }
}
