package com.mrnpc120.kitbot;

import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.slf4j.Logger;

/** No Time For Sleep, made by MRNPC_120. */
public class KitBotAddon extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();
    public static final Category CATEGORY = new Category("No Time For Sleep");

    @Override
    public void onInitialize() {
        LOG.info("No Time For Sleep by MRNPC_120 loaded");
        Modules.get().add(new KitBotModule());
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
