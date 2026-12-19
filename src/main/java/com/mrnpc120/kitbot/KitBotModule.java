package com.mrnpc120.kitbot;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Kit Bot, made by MRNPC_120. */
public class KitBotModule extends Module {
    private enum State { IDLE, OPEN, TRANSFER, TELEPORT, WAIT_TARGET, DROP, WAIT_DEATH, RESPAWN, HOME }
    public enum ReturnMode { KILL, DROP_AND_HOME }

    private record Order(String player, LinkedHashMap<String, Integer> kits) {}

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgControl = settings.createGroup("Control");
    private final SettingGroup sgTiming = settings.createGroup("Timing");
    private final SettingGroup sgSafety = settings.createGroup("Safety");

    private final Setting<List<String>> kitNames = sgGeneral.add(new StringListSetting.Builder()
        .name("kits").description("Kit names. A shulker matches if its name contains the kit name.")
        .defaultValue("pvp", "build").build());
    private final Setting<Boolean> useSigns = sgGeneral.add(new BoolSetting.Builder()
        .name("use-signs").description("A sign next to a chest or barrel with a kit name on it marks that container as the source of that kit.")
        .defaultValue(true).build());
    private final Setting<Boolean> signedOnly = sgGeneral.add(new BoolSetting.Builder()
        .name("signed-containers-only").description("Only take shulkers from containers that have a kit sign next to them.")
        .defaultValue(false).visible(useSigns::get).build());
    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug").description("Prints in chat what the bot understood from every message that contains !kit.")
        .defaultValue(false).build());
    private final Setting<Integer> maxPerOrder = sgGeneral.add(new IntSetting.Builder()
        .name("max-shulkers-per-order").defaultValue(5).range(1, 36).sliderRange(1, 36).build());
    private final Setting<String> tpCommand = sgGeneral.add(new StringSetting.Builder()
        .name("tp-command").defaultValue("/tpa {player}").build());
    private final Setting<String> homeCommand = sgGeneral.add(new StringSetting.Builder()
        .name("home-command").defaultValue("/home stash").build());
    private final Setting<String> killCommand = sgGeneral.add(new StringSetting.Builder()
        .name("kill-command").defaultValue("/kill").build());
    private final Setting<ReturnMode> returnMode = sgGeneral.add(new EnumSetting.Builder<ReturnMode>()
        .name("return-mode").description("KILL: drop everything by dying, then respawn. DROP_AND_HOME: throw the shulkers on the ground and use the home command, no death.")
        .defaultValue(ReturnMode.KILL).build());
    private final Setting<Double> homeProtectRadius = sgGeneral.add(new DoubleSetting.Builder()
        .name("home-protect-radius").description("Never use the kill command within this many blocks of the spot where the module was turned on (your home). 0 = off.")
        .defaultValue(32).min(0).sliderRange(0, 200).build());
    private final Setting<Boolean> saveCoords = sgGeneral.add(new BoolSetting.Builder()
        .name("save-coordinates").description("Append every delivery (player, kits, dimension, x/y/z) to a text file.")
        .defaultValue(true).build());
    private final Setting<String> coordsFile = sgGeneral.add(new StringSetting.Builder()
        .name("coordinates-file").description("File name inside your .minecraft folder.")
        .defaultValue("kitbot-coordinates.txt").visible(saveCoords::get).build());
    private final Setting<Double> tpDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("teleport-distance-threshold").defaultValue(24).min(8).sliderRange(8, 100).build());
    private final Setting<Double> dropRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("drop-range").description("The requester must be this close before the bot drops.")
        .defaultValue(6).min(1).sliderRange(1, 16).build());

    private final Setting<String> messageRegex = sgControl.add(new StringSetting.Builder()
        .name("whisper-regex").description("Group 1 = player, group 2 = message. Match it to your server.")
        .defaultValue("^(\\w{3,16}) whispers(?: to you)?: (.+)$").build());
    private final Setting<Boolean> fallbackDetection = sgControl.add(new BoolSetting.Builder()
        .name("fallback-detection").description("If the whisper-regex does not match, accept any chat line where an online player's name comes before !kit.")
        .defaultValue(true).build());
    private final Setting<String> replyCommand = sgControl.add(new StringSetting.Builder()
        .name("reply-command").defaultValue("/msg {player} {message}").build());
    private final Setting<Boolean> whitelistOnly = sgControl.add(new BoolSetting.Builder()
        .name("whitelist-only").defaultValue(false).build());
    private final Setting<List<String>> whitelist = sgControl.add(new StringListSetting.Builder()
        .name("whitelist").defaultValue().visible(whitelistOnly::get).build());
    private final Setting<Integer> cooldown = sgControl.add(new IntSetting.Builder()
        .name("cooldown-seconds").defaultValue(60).min(0).sliderRange(0, 600).build());

    private final Setting<Integer> clickDelay = sgTiming.add(new IntSetting.Builder()
        .name("click-delay-ticks").defaultValue(4).range(1, 40).sliderRange(1, 40).build());
    private final Setting<Integer> commandDelay = sgTiming.add(new IntSetting.Builder()
        .name("command-delay-ticks").defaultValue(40).range(10, 200).sliderRange(10, 200).build());
    private final Setting<Integer> timeout = sgTiming.add(new IntSetting.Builder()
        .name("timeout-ticks").description("How long to wait for a teleport, chest or death.")
        .defaultValue(600).range(100, 2400).sliderRange(100, 2400).build());

    private final Setting<Double> minHealth = sgSafety.add(new DoubleSetting.Builder()
        .name("low-health-stop").description("Disables the bot at or below this health. 0 = off.")
        .defaultValue(8).min(0).sliderRange(0, 20).build());

    private final Deque<Order> queue = new ArrayDeque<>();
    private final Map<String, Long> lastOrder = new HashMap<>();
    private final Deque<BlockPos> chests = new ArrayDeque<>();
    private final Map<BlockPos, String> signKit = new HashMap<>();
    private State state = State.IDLE;
    private Order order;
    private Map<String, Integer> needed;
    private boolean stashing;
    private int ticks, delay, taken;
    private Vec3d startPos, homePos;
    private Object homeDimension;
    private Object startDimension;

    public KitBotModule() {
        super(KitBotAddon.CATEGORY, "kit-bot", "Delivers kit shulkers to players. Made by MRNPC_120.");
    }

    @Override
    public void onActivate() {
        if (mc.player != null && mc.world != null) {
            homePos = mc.player.getEntityPos();
            homeDimension = mc.world.getRegistryKey();
            info("Home position saved: %.0f %.0f %.0f", homePos.x, homePos.y, homePos.z);
        }
        info("Kit Bot is on. Listening for !kit. Whitelist-only: %s (%d names).", whitelistOnly.get() ? "ON" : "off", whitelist.get().size());
        if (whitelistOnly.get() && whitelist.get().isEmpty()) warning("Whitelist-only is ON and the whitelist is empty, so everyone is ignored!");
        queue.clear();
        reset();
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        queue.clear();
        reset();
    }

    private void reset() {
        state = State.IDLE;
        order = null;
        ticks = delay = 0;
    }

    private void setState(State next, int wait) {
        state = next;
        ticks = 0;
        delay = wait;
    }

    // Requests

    @EventHandler
    private void onMessage(ReceiveMessageEvent event) {
        if (mc.player == null) return;
        String line = event.getMessage().getString();
        String[] parsed = parse(line);
        if (debug.get() && line.toLowerCase(Locale.ROOT).contains("!kit")) {
            info("Chat line: %s | understood: %s", line, parsed == null ? "NOT understood" : parsed[0] + " -> " + parsed[1]);
        }
        if (parsed == null) return;

        String player = parsed[0];
        String[] args = parsed[1].trim().toLowerCase(Locale.ROOT).split("\\s+");
        if (player.equalsIgnoreCase(mc.player.getGameProfile().name())) return;
        if (!args[0].equals("!kit") && !args[0].equals("!kits")) return;
        if (whitelistOnly.get() && whitelist.get().stream().noneMatch(player::equalsIgnoreCase)) {
            if (debug.get()) info("Ignored %s: whitelist-only is on and they are not on the whitelist.", player);
            return;
        }

        if (args[0].equals("!kits") || args.length == 1) {
            reply(player, "Kits: " + String.join(", ", kitNames.get()) + " | Use: !kit <name> [amount]");
            return;
        }

        LinkedHashMap<String, Integer> kits = new LinkedHashMap<>();
        int total = 0;
        for (int i = 1; i < args.length; i++) {
            String requested = args[i];
            String kit = kitNames.get().stream().filter(requested::equalsIgnoreCase).findFirst().orElse(null);
            if (kit == null) {
                reply(player, "Unknown kit: " + requested);
                return;
            }
            int amount = 1;
            if (i + 1 < args.length && args[i + 1].matches("\\d{1,2}")) amount = Integer.parseInt(args[++i]);
            if (amount < 1) return;
            kits.merge(kit, amount, Integer::sum);
            total += amount;
        }
        if (total > maxPerOrder.get()) {
            reply(player, "Maximum " + maxPerOrder.get() + " shulkers per order.");
            return;
        }
        if ((order != null && order.player.equalsIgnoreCase(player)) || queue.stream().anyMatch(o -> o.player.equalsIgnoreCase(player))) {
            reply(player, "You already have an order.");
            return;
        }
        long wait = lastOrder.getOrDefault(player.toLowerCase(Locale.ROOT), 0L) + cooldown.get() * 1000L - System.currentTimeMillis();
        if (wait > 0) {
            reply(player, "Please wait " + (wait / 1000 + 1) + " seconds.");
            return;
        }
        queue.add(new Order(player, kits));
        reply(player, "Order accepted. Position in queue: " + queue.size());
    }

    private final Deque<String> recentReplies = new ArrayDeque<>();

    /** Returns {player, message} or null. */
    private String[] parse(String line) {
        // Never react to the echo of our own replies.
        for (String r : recentReplies) if (line.contains(r)) return null;
        String lower = line.toLowerCase(Locale.ROOT);
        if (lower.startsWith("you whisper") || lower.startsWith("to ")) return null;

        try {
            Matcher m = Pattern.compile(messageRegex.get()).matcher(line);
            if (m.find() && m.groupCount() >= 2) return new String[]{m.group(1), m.group(2)};
        } catch (java.util.regex.PatternSyntaxException ignored) {}

        int at = lower.indexOf("!kit");
        if (!fallbackDetection.get() || at < 0 || mc.getNetworkHandler() == null) return null;
        String before = line.substring(0, at);
        String best = null;
        int bestPos = Integer.MAX_VALUE;
        for (PlayerListEntry e : mc.getNetworkHandler().getPlayerList()) {
            String name = e.getProfile().name();
            Matcher w = Pattern.compile("(?<!\\w)" + Pattern.quote(name) + "(?!\\w)").matcher(before);
            if (w.find() && w.start() < bestPos) {
                best = name;
                bestPos = w.start();
            }
        }
        return best == null ? null : new String[]{best, line.substring(at)};
    }

    private void reply(String player, String message) {
        recentReplies.add(message);
        while (recentReplies.size() > 20) recentReplies.poll();
        ChatUtils.sendPlayerMsg(replyCommand.get().replace("{player}", player).replace("{message}", message));
    }

    // Main loop

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        if (mc.player.isDead()) {
            if (state != State.WAIT_DEATH && state != State.RESPAWN) reset();
            if (state == State.WAIT_DEATH) setState(State.RESPAWN, commandDelay.get());
            else if (delay-- <= 0) {
                mc.player.requestRespawn();
                delay = commandDelay.get();
            }
            return;
        }

        if (minHealth.get() > 0 && mc.player.getHealth() <= minHealth.get()) {
            error("Low health, stopping.");
            disable();
            return;
        }

        ticks++;
        if (delay > 0) {
            delay--;
            return;
        }

        switch (state) {
            case IDLE -> startNext();
            case OPEN -> openChest();
            case TRANSFER -> transfer();
            case TELEPORT -> checkTeleport();
            case WAIT_TARGET -> checkTarget();
            case DROP -> dropShulkers();
            case WAIT_DEATH -> {
                // Another auto-respawn may have handled the death already.
                if (!hasShulker()) setState(State.RESPAWN, commandDelay.get());
                else if (ticks > timeout.get()) {
                    error("Kill command did not work, stopping.");
                    disable();
                }
            }
            case RESPAWN -> {
                ChatUtils.sendPlayerMsg(homeCommand.get());
                setState(State.HOME, commandDelay.get() * 3);
            }
            case HOME -> reset();
        }
    }

    private void startNext() {
        order = queue.poll();
        if (order == null) return;
        needed = new LinkedHashMap<>(order.kits);
        taken = 0;
        // Anything left from a failed order goes back first, so it is never given to someone else.
        stashing = hasShulker();
        scanChests();
        setState(State.OPEN, 0);
    }

    private boolean hasShulker() {
        for (int i = 0; i < 36; i++) {
            if (Utils.isShulker(mc.player.getInventory().getStack(i).getItem())) return true;
        }
        return Utils.isShulker(mc.player.getOffHandStack().getItem());
    }

    private boolean isContainer(BlockPos pos) {
        var block = mc.world.getBlockState(pos);
        return block.isOf(Blocks.CHEST) || block.isOf(Blocks.TRAPPED_CHEST) || block.isOf(Blocks.BARREL);
    }

    /** Returns the kit named on a sign, or null. Reads both sides, all four lines. */
    private String kitOnSign(SignBlockEntity sign) {
        for (boolean front : new boolean[]{true, false}) {
            var text = front ? sign.getFrontText() : sign.getBackText();
            for (int i = 0; i < 4; i++) {
                String line = text.getMessage(i, false).getString().trim().toLowerCase(Locale.ROOT);
                if (line.isEmpty()) continue;
                for (String kit : kitNames.get()) {
                    if (line.equals(kit.toLowerCase(Locale.ROOT))) return kit;
                }
            }
        }
        return null;
    }

    private void scanChests() {
        chests.clear();
        signKit.clear();
        BlockPos center = mc.player.getBlockPos();

        if (useSigns.get()) {
            for (BlockPos pos : BlockPos.iterate(center.add(-7, -6, -7), center.add(7, 7, 7))) {
                BlockEntity be = mc.world.getBlockEntity(pos);
                if (!(be instanceof SignBlockEntity sign)) continue;
                String kit = kitOnSign(sign);
                if (kit == null) continue;
                for (Direction d : Direction.values()) {
                    BlockPos next = pos.offset(d);
                    if (isContainer(next)) signKit.put(next.toImmutable(), kit);
                }
            }
        }

        for (BlockPos pos : BlockPos.iterate(center.add(-5, -4, -5), center.add(5, 5, 5))) {
            if (!isContainer(pos) || mc.player.getEyePos().distanceTo(Vec3d.ofCenter(pos)) > 4.5) continue;
            if (!stashing && useSigns.get()) {
                String kit = signKit.get(pos);
                if (kit == null && signedOnly.get()) continue;
                // A container signed for a kit that is not part of this order is skipped.
                if (kit != null && needed.getOrDefault(kit, 0) <= 0) continue;
            }
            chests.add(pos.toImmutable());
        }
    }

    private void openChest() {
        BlockPos pos = chests.peek();
        if (pos == null) {
            finishCollecting();
            return;
        }
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) mc.player.closeHandledScreen();
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(Vec3d.ofCenter(pos), Direction.UP, pos, false));
        setState(State.TRANSFER, clickDelay.get() + 6);
    }

    private void transfer() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler menu)) {
            if (ticks > 60) nextChest();
            return;
        }
        int size = menu.getRows() * 9;
        int from = stashing ? size : 0;
        int to = stashing ? menu.slots.size() : size;

        for (int i = from; i < to && ticks < timeout.get(); i++) {
            ItemStack stack = menu.slots.get(i).getStack();
            if (stack.isEmpty() || !Utils.isShulker(stack.getItem())) continue;

            String kit = null;
            if (!stashing) {
                BlockPos current = chests.peek();
                String signed = useSigns.get() && current != null ? signKit.get(current) : null;
                if (signed != null) {
                    // Signed container: every shulker in it is that kit.
                    if (needed.getOrDefault(signed, 0) <= 0) continue;
                    kit = signed;
                } else {
                String name = stack.getName().getString().toLowerCase(Locale.ROOT);
                for (var entry : needed.entrySet()) {
                    if (entry.getValue() > 0 && name.contains(entry.getKey().toLowerCase(Locale.ROOT))) {
                        kit = entry.getKey();
                        break;
                    }
                }
                }
                if (kit == null) continue;
                needed.merge(kit, -1, Integer::sum);
                taken++;
            } else if (menu.slots.subList(0, size).stream().allMatch(s -> s.hasStack())) {
                break; // chest is full
            }

            mc.interactionManager.clickSlot(menu.syncId, i, 0, SlotActionType.QUICK_MOVE, mc.player);
            delay = clickDelay.get();
            return; // one click at a time
        }
        nextChest();
    }

    private void nextChest() {
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) mc.player.closeHandledScreen();
        chests.poll();
        boolean done = stashing ? !hasShulker() : needed.values().stream().allMatch(n -> n <= 0);
        if (done) finishCollecting();
        else setState(State.OPEN, clickDelay.get());
    }

    private void finishCollecting() {
        if (stashing) {
            if (hasShulker()) {
                error("No room to put old shulkers back, stopping.");
                disable();
                return;
            }
            stashing = false;
            scanChests();
            setState(State.OPEN, clickDelay.get());
            return;
        }
        if (taken == 0 || !hasShulker()) {
            reply(order.player, "Sorry, that kit is out of stock.");
            reset();
            return;
        }
        int missing = needed.values().stream().mapToInt(n -> Math.max(n, 0)).sum();
        reply(order.player, (missing > 0 ? missing + " shulker(s) out of stock. " : "") + "Accept my teleport request.");
        startPos = mc.player.getEntityPos();
        startDimension = mc.world.getRegistryKey();
        ChatUtils.sendPlayerMsg(tpCommand.get().replace("{player}", order.player));
        setState(State.TELEPORT, commandDelay.get());
    }

    private void checkTeleport() {
        boolean moved = mc.world.getRegistryKey() != startDimension || mc.player.getEntityPos().distanceTo(startPos) > tpDistance.get();
        if (moved) setState(State.WAIT_TARGET, commandDelay.get());
        else if (ticks > timeout.get()) {
            reply(order.player, "Teleport timed out, order cancelled.");
            reset();
        }
    }

    private void dropShulkers() {
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) mc.player.closeHandledScreen();
        for (int i = 9; i <= 45; i++) {
            ItemStack stack = mc.player.playerScreenHandler.getSlot(i).getStack();
            if (!stack.isEmpty() && Utils.isShulker(stack.getItem())) {
                mc.interactionManager.clickSlot(0, i, 1, SlotActionType.THROW, mc.player);
                delay = clickDelay.get();
                return;
            }
        }
        // Everything dropped: go home.
        setState(State.RESPAWN, commandDelay.get());
    }

    private void saveCoordinates() {
        if (!saveCoords.get()) return;
        try {
            var pos = mc.player.getEntityPos();
            String server = mc.getCurrentServerEntry() != null ? mc.getCurrentServerEntry().address : "singleplayer";
            String line = String.format(Locale.ROOT, "%s | server=%s | player=%s | kits=%s | dimension=%s | x=%.1f y=%.1f z=%.1f%n",
                java.time.LocalDateTime.now().withNano(0), server, order.player, order.kits,
                mc.world.getRegistryKey().getValue(), pos.x, pos.y, pos.z);
            java.nio.file.Files.writeString(mc.runDirectory.toPath().resolve(coordsFile.get()), line,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            info("Saved delivery position: %.0f %.0f %.0f", pos.x, pos.y, pos.z);
        } catch (Exception e) {
            error("Could not save coordinates: " + e.getMessage());
        }
    }

    private void checkTarget() {
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p.getGameProfile().name().equalsIgnoreCase(order.player) && p.distanceTo(mc.player) <= dropRange.get()) {
                lastOrder.put(order.player.toLowerCase(Locale.ROOT), System.currentTimeMillis());
                saveCoordinates();
                boolean nearHome = homePos != null && homeProtectRadius.get() > 0 && mc.world.getRegistryKey() == homeDimension
                    && mc.player.getEntityPos().distanceTo(homePos) <= homeProtectRadius.get();
                if (returnMode.get() == ReturnMode.KILL && !nearHome) {
                    ChatUtils.sendPlayerMsg(killCommand.get());
                    setState(State.WAIT_DEATH, 0);
                } else {
                    setState(State.DROP, 0);
                }
                return;
            }
        }
        if (ticks > timeout.get()) {
            // Not near the requester: go home without dropping anything.
            ChatUtils.sendPlayerMsg(homeCommand.get());
            setState(State.HOME, commandDelay.get() * 3);
        }
    }
}
