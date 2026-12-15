package com.mrnpc120.kitbot;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Slow chat advertiser for the kit bot, made by MRNPC_120. */
public class AdvertiserModule extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<List<String>> messages = sgGeneral.add(new StringListSetting.Builder()
        .name("messages").defaultValue("FREE kits! Whisper me !kits").build());
    private final Setting<String> suffix = sgGeneral.add(new StringSetting.Builder()
        .name("credits-suffix").defaultValue("| KitBot by MRNPC_120").build());
    private final Setting<Integer> baseDelay = sgGeneral.add(new IntSetting.Builder()
        .name("base-delay-ticks").description("20 ticks = 1 second.")
        .defaultValue(1600).range(600, 72000).sliderRange(600, 6000).build());
    private final Setting<Integer> jitter = sgGeneral.add(new IntSetting.Builder()
        .name("jitter-ticks").defaultValue(220).range(0, 2000).sliderRange(0, 1000).build());
    private final Setting<Boolean> randomOrder = sgGeneral.add(new BoolSetting.Builder()
        .name("random-order").defaultValue(true).build());
    private final Setting<String> serverFilter = sgGeneral.add(new StringSetting.Builder()
        .name("server-filter").description("Only send on servers whose address contains this. Empty = any.")
        .defaultValue("6b6t.org").build());
    private final Setting<Boolean> disableOnLeave = sgGeneral.add(new BoolSetting.Builder()
        .name("disable-on-leave").defaultValue(true).build());
    private final Setting<Boolean> appendCounter = sgGeneral.add(new BoolSetting.Builder()
        .name("append-counter").defaultValue(false).build());
    private final Setting<String> antiSpamRegex = sgGeneral.add(new StringSetting.Builder()
        .name("anti-spam-regex").description("Server warnings that make the advertiser slow down.")
        .defaultValue("(?i)(slow down|too fast|wait\\s+before|do not spam)").build());
    private final Setting<Integer> backoffTicks = sgGeneral.add(new IntSetting.Builder()
        .name("backoff-extra-ticks").defaultValue(320).range(0, 6000).sliderRange(0, 2000).build());
    private final Setting<Integer> backoffMax = sgGeneral.add(new IntSetting.Builder()
        .name("backoff-max-level").defaultValue(5).range(0, 20).sliderRange(0, 10).build());
    private final Setting<Boolean> reduceBackoff = sgGeneral.add(new BoolSetting.Builder()
        .name("reduce-backoff-on-send").defaultValue(true).build());

    private int timer, index, counter, backoff;

    public AdvertiserModule() {
        super(KitBotAddon.CATEGORY, "kit-bot-advertiser", "Slow chat advertiser for your kit bot. Made by MRNPC_120.");
    }

    @Override
    public void onActivate() {
        index = counter = backoff = 0;
        timer = 100;
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        if (disableOnLeave.get()) disable();
    }

    @EventHandler
    private void onMessage(ReceiveMessageEvent event) {
        String text = event.getMessage().getString();
        // Skip normal player chat so other players cannot slow the bot down.
        if (text.startsWith("<")) return;
        try {
            if (!Pattern.compile(antiSpamRegex.get()).matcher(text).find()) return;
        } catch (PatternSyntaxException e) {
            return;
        }
        if (backoff < backoffMax.get()) backoff++;
        timer = nextDelay();
    }

    private int nextDelay() {
        int extra = jitter.get() > 0 ? ThreadLocalRandom.current().nextInt(jitter.get() + 1) : 0;
        return baseDelay.get() + extra + backoff * backoffTicks.get();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;
        if (timer-- > 0) return;

        List<String> list = messages.get();
        String filter = serverFilter.get().trim().toLowerCase(Locale.ROOT);
        boolean rightServer = filter.isEmpty() || (mc.getCurrentServerEntry() != null
            && mc.getCurrentServerEntry().address.toLowerCase(Locale.ROOT).contains(filter));
        if (list.isEmpty() || !rightServer) {
            timer = nextDelay();
            return;
        }

        int i = randomOrder.get() ? ThreadLocalRandom.current().nextInt(list.size()) : index++ % list.size();
        String message = list.get(i).trim();
        // Never send commands from the advertiser.
        if (!message.isEmpty() && !message.startsWith("/")) {
            if (!suffix.get().isBlank()) message += " " + suffix.get().trim();
            if (appendCounter.get()) message += " [" + (++counter) + "]";
            ChatUtils.sendPlayerMsg(message.length() > 256 ? message.substring(0, 256) : message);
            if (reduceBackoff.get() && backoff > 0) backoff--;
        }
        timer = nextDelay();
    }
}
