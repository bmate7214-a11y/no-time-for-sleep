package com.mrnpc120.kitbot;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Kit Bot, made by MRNPC_120. */
public class KitBotModule extends Module {
    private enum State { IDLE, OPEN, TRANSFER, TELEPORT, WAIT_TARGET, WAIT_DEATH, RESPAWN, HOME }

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
    private final Setting<Double> tpDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("teleport-distance-threshold").defaultValue(24).min(8).sliderRange(8, 100).build());
    private final Setting<Double> dropRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("drop-range").description("The requester must be this close before the bot drops.")
        .defaultValue(6).min(1).sliderRange(1, 16).build());

    private final Setting<String> messageRegex = sgControl.add(new StringSetting.Builder()
        .name("whisper-regex").description("Group 1 = player, group 2 = message. Match it to your server.")
        .defaultValue("^(\\w{3,16}) whispers(?: to you)?: (.+)$").build());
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
    private Vec3 startPos;
    private Object startDimension;

    public KitBotModule() {
        super(KitBotAddon.CATEGORY, "kit-bot", "Delivers kit shulkers to players. Made by MRNPC_120.");
    }

    @Override
    public void onActivate() {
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
        Matcher m;
        String line = event.getMessage().getString();
        try {
            m = Pattern.compile(messageRegex.get()).matcher(line);
        } catch (java.util.regex.PatternSyntaxException e) {
            return;
        }
        boolean found = m.find() && m.groupCount() >= 2;
        if (debug.get() && line.toLowerCase(Locale.ROOT).contains("!kit")) {
            info("Chat line: %s | whisper-regex matched: %s", line, found);
        }
        if (!found) return;

        String player = m.group(1);
        String[] args = m.group(2).trim().toLowerCase(Locale.ROOT).split("\\s+");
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

    private void reply(String player, String message) {
        ChatUtils.sendPlayerMsg(replyCommand.get().replace("{player}", player).replace("{message}", message));
    }

    // Main loop

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        if (mc.player.isDeadOrDying()) {
            if (state != State.WAIT_DEATH && state != State.RESPAWN) reset();
            if (state == State.WAIT_DEATH) setState(State.RESPAWN, commandDelay.get());
            else if (delay-- <= 0) {
                mc.player.respawn();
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
            if (Utils.isShulker(mc.player.getInventory().getItem(i).getItem())) return true;
        }
        return Utils.isShulker(mc.player.getOffhandItem().getItem());
    }

    private boolean isContainer(BlockPos pos) {
        var block = mc.level.getBlockState(pos);
        return block.is(Blocks.CHEST) || block.is(Blocks.TRAPPED_CHEST) || block.is(Blocks.BARREL);
    }

    /** Returns the kit named on a sign, or null. Reads both sides, all four lines. */
    private String kitOnSign(SignBlockEntity sign) {
        try {
            // The sign side argument changed between versions, so it is looked up at runtime.
            java.lang.reflect.Method getText = null;
            for (var m : SignBlockEntity.class.getMethods()) {
                if (m.getName().equals("getText") && m.getParameterCount() == 1) getText = m;
            }
            if (getText == null) return null;
            for (Object side : getText.getParameterTypes()[0].isEnum() ? getText.getParameterTypes()[0].getEnumConstants() : new Object[]{true, false}) {
                Object text = getText.invoke(sign, side);
                var getMessage = text.getClass().getMethod("getMessage", int.class, boolean.class);
                for (int i = 0; i < 4; i++) {
                    String line = ((net.minecraft.network.chat.Component) getMessage.invoke(text, i, false)).getString().trim().toLowerCase(Locale.ROOT);
                    if (line.isEmpty()) continue;
                    for (String kit : kitNames.get()) {
                        if (line.equals(kit.toLowerCase(Locale.ROOT))) return kit;
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            KitBotAddon.LOG.warn("Could not read sign text", e);
        }
        return null;
    }

    private void scanChests() {
        chests.clear();
        signKit.clear();
        BlockPos center = mc.player.blockPosition();

        if (useSigns.get()) {
            for (BlockPos pos : BlockPos.betweenClosed(center.offset(-7, -6, -7), center.offset(7, 7, 7))) {
                BlockEntity be = mc.level.getBlockEntity(pos);
                if (!(be instanceof SignBlockEntity sign)) continue;
                String kit = kitOnSign(sign);
                if (kit == null) continue;
                for (Direction d : Direction.values()) {
                    BlockPos next = pos.relative(d);
                    if (isContainer(next)) signKit.put(next.immutable(), kit);
                }
            }
        }

        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-5, -4, -5), center.offset(5, 5, 5))) {
            if (!isContainer(pos) || mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) > 4.5) continue;
            if (!stashing && useSigns.get()) {
                String kit = signKit.get(pos);
                if (kit == null && signedOnly.get()) continue;
                // A container signed for a kit that is not part of this order is skipped.
                if (kit != null && needed.getOrDefault(kit, 0) <= 0) continue;
            }
            chests.add(pos.immutable());
        }
    }

    private void openChest() {
        BlockPos pos = chests.peek();
        if (pos == null) {
            finishCollecting();
            return;
        }
        if (mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
        setState(State.TRANSFER, clickDelay.get() + 6);
    }

    private void transfer() {
        if (!(mc.player.containerMenu instanceof ChestMenu menu)) {
            if (ticks > 60) nextChest();
            return;
        }
        int size = menu.getRowCount() * 9;
        int from = stashing ? size : 0;
        int to = stashing ? menu.slots.size() : size;

        for (int i = from; i < to && ticks < timeout.get(); i++) {
            ItemStack stack = menu.slots.get(i).getItem();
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
                    String name = stack.getHoverName().getString().toLowerCase(Locale.ROOT);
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
            } else if (menu.slots.subList(0, size).stream().allMatch(s -> s.hasItem())) {
                break; // chest is full
            }

            mc.gameMode.handleContainerInput(menu.containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
            delay = clickDelay.get();
            return; // one click at a time
        }
        nextChest();
    }

    private void nextChest() {
        if (mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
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
        startPos = mc.player.position();
        startDimension = mc.level.dimension();
        ChatUtils.sendPlayerMsg(tpCommand.get().replace("{player}", order.player));
        setState(State.TELEPORT, commandDelay.get());
    }

    private void checkTeleport() {
        boolean moved = mc.level.dimension() != startDimension || mc.player.position().distanceTo(startPos) > tpDistance.get();
        if (moved) setState(State.WAIT_TARGET, commandDelay.get());
        else if (ticks > timeout.get()) {
            reply(order.player, "Teleport timed out, order cancelled.");
            reset();
        }
    }

    private void checkTarget() {
        for (Player p : mc.level.players()) {
            if (p.getGameProfile().name().equalsIgnoreCase(order.player) && p.distanceTo(mc.player) <= dropRange.get()) {
                lastOrder.put(order.player.toLowerCase(Locale.ROOT), System.currentTimeMillis());
                ChatUtils.sendPlayerMsg(killCommand.get());
                setState(State.WAIT_DEATH, 0);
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
