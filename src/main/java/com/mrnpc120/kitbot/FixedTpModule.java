package com.mrnpc120.kitbot;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/** Teleports the bot to one fixed player who accepts the request. Made by MRNPC_120. */
public class FixedTpModule extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> target = sgGeneral.add(new StringSetting.Builder()
        .name("target-player").description("The player the bot sends a teleport request to. He must accept it.")
        .defaultValue("").build());
    private final Setting<String> tpCommand = sgGeneral.add(new StringSetting.Builder()
        .name("tp-command").defaultValue("/tpa {player}").build());
    private final Setting<Integer> retryDelay = sgGeneral.add(new IntSetting.Builder()
        .name("retry-delay-ticks").description("How long to wait for him to accept before asking again. 20 ticks = 1 second.")
        .defaultValue(400).range(100, 3600).sliderRange(100, 1200).build());
    private final Setting<Integer> maxRetries = sgGeneral.add(new IntSetting.Builder()
        .name("max-requests").defaultValue(5).range(1, 30).sliderRange(1, 30).build());
    private final Setting<Double> distance = sgGeneral.add(new DoubleSetting.Builder()
        .name("teleport-distance-threshold").description("Moving farther than this (or changing dimension) counts as teleported.")
        .defaultValue(24).min(4).sliderRange(4, 100).build());
    private final Setting<Boolean> disableAfter = sgGeneral.add(new BoolSetting.Builder()
        .name("disable-after-success").defaultValue(true).build());
    private final Setting<Boolean> saveCoords = sgGeneral.add(new BoolSetting.Builder()
        .name("save-coordinates").description("Append the arrival position to a text file.")
        .defaultValue(true).build());
    private final Setting<String> coordsFile = sgGeneral.add(new StringSetting.Builder()
        .name("coordinates-file").description("File name inside your .minecraft folder.")
        .defaultValue("kitbot-coordinates.txt").visible(saveCoords::get).build());

    private Vec3d startPos;
    private Object startDimension;
    private int timer, requests;

    public FixedTpModule() {
        super(KitBotAddon.CATEGORY, "kit-bot-fixed-tp", "Sends a teleport request to one fixed player and waits until he accepts. Made by MRNPC_120.");
    }

    @Override
    public void onActivate() {
        requests = 0;
        timer = 0;
        if (target.get().isBlank()) {
            error("Set target-player first.");
            toggle();
            return;
        }
        if (mc.player != null && mc.world != null) {
            startPos = mc.player.getEntityPos();
            startDimension = mc.world.getRegistryKey();
        }
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        if (isActive()) toggle();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || startPos == null) return;

        boolean moved = mc.world.getRegistryKey() != startDimension || mc.player.getEntityPos().distanceTo(startPos) > distance.get();
        if (moved && requests > 0) {
            info("Teleported to %s.", target.get());
            save();
            if (disableAfter.get()) toggle();
            else {
                startPos = mc.player.getEntityPos();
                startDimension = mc.world.getRegistryKey();
                requests = 0;
                timer = 0;
            }
            return;
        }

        if (timer-- > 0) return;
        if (requests >= maxRetries.get()) {
            error("%s did not accept after %d requests, stopping.", target.get(), requests);
            toggle();
            return;
        }
        requests++;
        ChatUtils.sendPlayerMsg(tpCommand.get().replace("{player}", target.get().trim()));
        info("Teleport request %d/%d sent to %s.", requests, maxRetries.get(), target.get());
        timer = retryDelay.get();
    }

    private void save() {
        if (!saveCoords.get()) return;
        try {
            Vec3d pos = mc.player.getEntityPos();
            String server = mc.getCurrentServerEntry() != null ? mc.getCurrentServerEntry().address : "singleplayer";
            String line = String.format(Locale.ROOT, "%s | server=%s | fixed-tp-to=%s | dimension=%s | x=%.1f y=%.1f z=%.1f%n",
                java.time.LocalDateTime.now().withNano(0), server, target.get(),
                mc.world.getRegistryKey().getValue(), pos.x, pos.y, pos.z);
            Files.writeString(mc.runDirectory.toPath().resolve(coordsFile.get()), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            info("Saved position: %.0f %.0f %.0f", pos.x, pos.y, pos.z);
        } catch (Exception e) {
            error("Could not save coordinates: " + e.getMessage());
        }
    }
}
