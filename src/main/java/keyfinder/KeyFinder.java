package keyfinder;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class KeyFinder implements ClientModInitializer {

    // ===== НАСТРОЙКИ =====
    static final int PLAYER_RADIUS = 65;
    static final double PICK_LOW = 0.15, PICK_OK = 0.90;
    static final int STUCK_TICKS = 300; // 15 сек
    static final String HOME_NAME = "kordi";
    static final String S_SEARCH = "Долбоёб, он ищет...";
    static final String S_GO = "Да блять, я иду к нему";
    static final String S_OPEN = "Гандон, я его уже открыл";
    static final String ORES = "coal_ore deepslate_coal_ore lapis_ore deepslate_lapis_ore redstone_ore deepslate_redstone_ore diamond_ore deepslate_diamond_ore emerald_ore deepslate_emerald_ore nether_quartz_ore";
    static final Set<net.minecraft.item.Item> TRASH = Set.of(
        Items.COBBLESTONE, Items.STONE, Items.COBBLED_DEEPSLATE, Items.DEEPSLATE, Items.GRAVEL,
        Items.DIRT, Items.COARSE_DIRT, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
        Items.TUFF, Items.NETHERRACK);

    static final int RED = 0xFFFF5555, YELLOW = 0xFFFFFF55, GREEN = 0xFF55FF55, GOLD = 0xFFFFAA00,
        AQUA = 0xFF55FFFF, WHITE = 0xFFFFFFFF, PURPLE = 0xFFFF55FF, BLUE = 0xFF5599FF;

    enum St { SEARCH, GO, OPEN, LOOT, EC, SPAWNER, EAT, REPAIR, ESC, LEAVE, SWAP }

    record Notice(String text, int color, long until) {}

    static class Zone {
        BlockPos c; int r;
        Zone(BlockPos c, int r) { this.c = c; this.r = r; }
    }

    // ===== СОСТОЯНИЕ =====
    static boolean enabled;
    static St st = St.SEARCH;
    static long tick;
    static int wait, timeout, attempts;
    static Entity tEnt;
    static BlockPos tPos, spawnerPos, leaveTo;
    static final Set<BlockPos> visBlocks = new HashSet<>();
    static final Set<UUID> visEnts = new HashSet<>();
    static final Map<String, Long> banned = new HashMap<>();
    static final List<Zone> zones = new ArrayList<>();
    static final ArrayDeque<BlockPos> trail = new ArrayDeque<>();
    static final List<Notice> notices = new ArrayList<>();

    static int cBlue, cGreen, cRed, cOther, cGapple, cChapple;
    static String status = "";
    static int statusColor = WHITE;
    static long greenUntil, lastEat, repairBanUntil, lastExplore, lastPrivTick, stuckAt, repLastGain;
    static boolean privHit, lootTook, escRepeat, spPathed, spStopped, spBroke;
    static int lootGuard, ecStep, ecGuard, escStep, eatStep, eatTicks, eatPrev = -1, repStep, mainPick = -1;
    static int glitch, swapStep, swapPrev, brkTicks, waterTicks;
    static double repBest;
    static BlockPos brkPos;
    static Vec3d stuckPos = Vec3d.ZERO;

    static int hudX = 6, hudY = 40, dragDX, dragDY;
    static boolean dragging, wasDown;

    // ===== ПРЕДМЕТЫ =====
    static boolean isGapple(ItemStack s) { return s.isOf(Items.GOLDEN_APPLE); }
    static boolean isChapple(ItemStack s) { return s.isOf(Items.ENCHANTED_GOLDEN_APPLE); }

    static int cardType(ItemStack s) {
        if (s.isEmpty()) return 0;
        String n = s.getName().getString().toLowerCase();
        if (!(n.contains("ключ") || n.contains("key") || n.contains("карта доступа"))) return 0;
        if (n.contains("син") || n.contains("blue")) return 1;
        if (n.contains("зел") || n.contains("green")) return 2;
        if (n.contains("крас") || n.contains("red")) return 3;
        return 4;
    }

    static boolean want(ItemStack s) {
        if (s.isEmpty()) return false;
        return isGapple(s) || isChapple(s) || cardType(s) > 0;
    }

    static boolean isTrash(ItemStack s) { return !s.isEmpty() && TRASH.contains(s.getItem()); }

    static boolean isFood(ItemStack s) {
        if (s.isEmpty() || !s.contains(DataComponentTypes.FOOD)) return false;
        return !(isGapple(s) || isChapple(s) || s.isOf(Items.ROTTEN_FLESH) || s.isOf(Items.SPIDER_EYE)
            || s.isOf(Items.PUFFERFISH) || s.isOf(Items.POISONOUS_POTATO) || s.isOf(Items.CHORUS_FRUIT));
    }

    static boolean same(ItemStack a, ItemStack b) {
        return a.isOf(b.getItem()) && a.getName().getString().equals(b.getName().getString());
    }

    static boolean roomFor(GenericContainerScreenHandler h, int from, int to, ItemStack s) {
        for (int i = from; i < to; i++) {
            ItemStack t = h.getSlot(i).getStack();
            if (t.isEmpty()) return true;
            if (same(t, s) && t.getCount() < t.getMaxCount()) return true;
        }
        return false;
    }

    static int trashSlot(GenericContainerScreenHandler h, int size) {
        // только основной инвентарь (27), хотбар не трогаем
        for (int i = size; i < size + 27 && i < h.slots.size(); i++)
            if (isTrash(h.getSlot(i).getStack())) return i;
        return -1;
    }

    static double dur(ItemStack s) {
        if (!s.isDamageable() || s.getMaxDamage() <= 0) return 1.0;
        return 1.0 - s.getDamage() / (double) s.getMaxDamage();
    }

    // ===== УТИЛИТЫ =====
    static void say(MinecraftClient mc, String m) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[KeyFinder] " + m), false);
    }

    static void baritone(MinecraftClient mc, String cmd) { mc.player.networkHandler.sendChatMessage(cmd); }

    static void cmd(MinecraftClient mc, String c) { mc.player.networkHandler.sendChatCommand(c); }

    static Vec3d closest(Box b, Vec3d p) {
        return new Vec3d(MathHelper.clamp(p.x, b.minX, b.maxX), MathHelper.clamp(p.y, b.minY, b.maxY),
            MathHelper.clamp(p.z, b.minZ, b.maxZ));
    }

    static void lookAt(MinecraftClient mc, Vec3d t) {
        Vec3d e = mc.player.getEyePos();
        double dx = t.x - e.x, dy = t.y - e.y, dz = t.z - e.z;
        double h = Math.sqrt(dx * dx + dz * dz);
        mc.player.setYaw((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
        mc.player.setPitch((float) -Math.toDegrees(Math.atan2(dy, h)));
    }

    static boolean inReach(MinecraftClient mc) {
        Vec3d eye = mc.player.getEyePos();
        if (tEnt != null) return closest(tEnt.getBoundingBox(), eye).squaredDistanceTo(eye) <= 2.8 * 2.8;
        if (tPos != null) return closest(new Box(tPos), eye).squaredDistanceTo(eye) <= 4.0 * 4.0;
        return false;
    }

    static void interact(MinecraftClient mc) {
        Vec3d eye = mc.player.getEyePos();
        if (tEnt != null) {
            Vec3d hit = closest(tEnt.getBoundingBox(), eye);
            lookAt(mc, hit);
            mc.interactionManager.interactEntityAtLocation(mc.player, tEnt, new EntityHitResult(tEnt, hit), Hand.MAIN_HAND);
            mc.interactionManager.interactEntity(mc.player, tEnt, Hand.MAIN_HAND);
        } else if (tPos != null) {
            Vec3d c = Vec3d.ofCenter(tPos);
            lookAt(mc, c);
            Direction side = Direction.getFacing(eye.x - c.x, eye.y - c.y, eye.z - c.z);
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(c, side, tPos, false));
        }
    }

    static BlockPos goal() { return tEnt != null ? tEnt.getBlockPos() : tPos; }

    static void goTo(MinecraftClient mc) {
        BlockPos g = goal();
        if (g != null) baritone(mc, "#goto " + g.getX() + " " + g.getY() + " " + g.getZ());
    }

    static String tkey() { return tEnt != null ? "e" + tEnt.getUuid() : "b" + (tPos == null ? 0 : tPos.asLong()); }
    static void banTarget(long ticks) { banned.put(tkey(), tick + ticks); }
    static boolean isBanned(String k) { return banned.getOrDefault(k, 0L) > tick; }

    static boolean inZone(BlockPos p) {
        for (Zone z : zones)
            if (Math.hypot(p.getX() - z.c.getX(), p.getZ() - z.c.getZ()) <= z.r) return true;
        return false;
    }

    static BlockPos findSpawner(MinecraftClient mc, BlockPos c, int r) {
        for (int dx = -r; dx <= r; dx++)
            for (int dy = -r; dy <= r; dy++)
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos n = c.add(dx, dy, dz);
                    if (mc.world.getBlockState(n).isOf(Blocks.SPAWNER)) return n;
                }
        return null;
    }

    static void markVisited(MinecraftClient mc) {
        if (tEnt != null) { visEnts.add(tEnt.getUuid()); return; }
        if (tPos == null) return;
        visBlocks.add(tPos);
        BlockState bs = mc.world.getBlockState(tPos);
        if (bs.isOf(Blocks.CHEST) && bs.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos n = tPos.offset(d);
                if (mc.world.getBlockState(n).isOf(Blocks.CHEST)) visBlocks.add(n);
            }
        }
    }

    static void giveUp(MinecraftClient mc, String why, long banTicks) {
        say(mc, why);
        banTarget(banTicks);
        baritone(mc, "#stop");
        st = St.SEARCH;
        wait = 10;
    }

    static boolean playerNear(MinecraftClient mc) {
        for (var p : mc.world.getPlayers()) {
            if (p == mc.player || p.isSpectator()) continue;
            if (p.distanceTo(mc.player) <= PLAYER_RADIUS) return true;
        }
        return false;
    }

    // ===== СТАТИСТИКА / УВЕДОМЛЕНИЯ =====
    static void resetStats() {
        cBlue = cGreen = cRed = cOther = cGapple = cChapple = 0;
        notices.clear();
    }

    static void notice(String t, int c) { notices.add(new Notice(t, c, System.currentTimeMillis() + 10000)); }

    static void recordLoot(MinecraftClient mc, ItemStack s, int n) {
        if (isChapple(s)) { cChapple += n; notice("Нашёл ЧАРКУ x" + n, PURPLE); }
        else if (isGapple(s)) { cGapple += n; notice("Нашёл ГЕПЛ x" + n, GOLD); }
        else {
            int t = cardType(s);
            if (t == 1) { cBlue += n; notice("Нашёл СИНЮЮ ключ-карту x" + n, BLUE); }
            else if (t == 2) { cGreen += n; notice("Нашёл ЗЕЛЁНУЮ ключ-карту x" + n, GREEN); }
            else if (t == 3) { cRed += n; notice("Нашёл КРАСНУЮ ключ-карту x" + n, RED); }
            else { cOther += n; notice("Нашёл: " + s.getName().getString() + " x" + n, AQUA); }
        }
        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0F, 1.0F));
    }

    static void updateStatus() {
        if (tick < greenUntil) { status = S_OPEN; statusColor = GREEN; return; }
        switch (st) {
            case SEARCH -> { status = S_SEARCH; statusColor = RED; }
            case GO, OPEN, SWAP -> { status = S_GO; statusColor = YELLOW; }
            case LOOT -> { status = S_OPEN; statusColor = GREEN; }
            case EC -> { status = "Прячу лут в /ec"; statusColor = AQUA; }
            case SPAWNER -> { status = "Ломаю спавнер ради опыта"; statusColor = YELLOW; }
            case EAT -> { status = "Ем"; statusColor = WHITE; }
            case REPAIR -> { status = "Чиню кирку (копаю руду)"; statusColor = YELLOW; }
            case ESC -> { status = "Игрок рядом, прячусь на /home"; statusColor = RED; }
            case LEAVE -> { status = "Приват, ухожу"; statusColor = RED; }
        }
    }

    // ===== КОМАНДЫ =====
    static void stopAll(MinecraftClient mc, String msg) {
        enabled = false;
        if (mc.player != null) { baritone(mc, "#stop"); say(mc, msg); }
        mc.options.useKey.setPressed(false);
        resetStats();
    }

    static void handle(String arg) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        switch (arg) {
            case "start" -> {
                resetStats();
                enabled = true; st = St.SEARCH; wait = 0; privHit = false; escRepeat = false;
                lastExplore = -1000; trail.clear();
                int sel = mc.player.getInventory().getSelectedSlot();
                mainPick = -1;
                if (mc.player.getInventory().getStack(sel).isIn(ItemTags.PICKAXES)) mainPick = sel;
                else for (int i = 0; i < 9; i++)
                    if (mc.player.getInventory().getStack(i).isIn(ItemTags.PICKAXES)) { mainPick = i; break; }
                baritone(mc, "#set allowBreak true");
                baritone(mc, "#set allowPlace true");
                baritone(mc, "#set assumeWalkOnWater false");
                say(mc, "ВКЛ");
            }
            case "stop" -> stopAll(mc, "ВЫКЛ");
            case "reset" -> {
                visBlocks.clear(); visEnts.clear(); banned.clear(); zones.clear();
                say(mc, "память очищена");
            }
            default -> say(mc, "команды: start, stop, reset");
        }
    }

    // ===== ЛУТ =====
    static void finishLoot(MinecraftClient mc) {
        mc.player.closeHandledScreen();
        markVisited(mc);
        greenUntil = tick + 80;
        wait = 10;
        if (lootTook) { st = St.EC; ecStep = 0; ecGuard = 0; }
        else toSpawnerOrSearch();
    }

    static void toSpawnerOrSearch() {
        if (spawnerPos != null) { st = St.SPAWNER; spPathed = false; spStopped = false; spBroke = false; timeout = 0; }
        else st = St.SEARCH;
    }

    static void lootStep(MinecraftClient mc, GenericContainerScreen scr) {
        var h = scr.getScreenHandler();
        int size = h.getRows() * 9, total = h.slots.size();
        greenUntil = tick + 80;
        int w = -1;
        for (int i = 0; i < size; i++) if (want(h.getSlot(i).getStack())) { w = i; break; }
        if (w == -1 || ++lootGuard > 80) { finishLoot(mc); return; }

        ItemStack ws = h.getSlot(w).getStack();
        ItemStack copy = ws.copy();
        int before = ws.getCount();
        if (roomFor(h, size, total, ws)) {
            mc.interactionManager.clickSlot(h.syncId, w, 0, SlotActionType.QUICK_MOVE, mc.player);
            ItemStack now = h.getSlot(w).getStack();
            int got = before - (now.isEmpty() ? 0 : now.getCount());
            if (got > 0) { lootTook = true; recordLoot(mc, copy, got); }
        } else {
            int t = trashSlot(h, size);
            if (t == -1) { say(mc, "нет места в инвентаре"); finishLoot(mc); return; }
            if (roomFor(h, 0, size, h.getSlot(t).getStack()))
                mc.interactionManager.clickSlot(h.syncId, t, 0, SlotActionType.QUICK_MOVE, mc.player); // мусор в сундук
            else
                mc.interactionManager.clickSlot(h.syncId, t, 1, SlotActionType.THROW, mc.player);      // выкинуть стак
        }
        wait = 2;
    }

    // ===== ПРИВАТ =====
    static void startLeave(MinecraftClient mc) {
        BlockPos me = mc.player.getBlockPos();
        Zone hit = null;
        for (Zone z : zones)
            if (Math.hypot(me.getX() - z.c.getX(), me.getZ() - z.c.getZ()) <= z.r) { hit = z; break; }
        if (hit != null) hit.r = Math.min(80, hit.r + 8); else zones.add(new Zone(me, 20));
        if (tEnt != null || tPos != null) banTarget(12000);
        spawnerPos = null;
        baritone(mc, "#stop");
        leaveTo = null;
        for (BlockPos p : trail) if (!inZone(p)) { leaveTo = p; break; }
        if (leaveTo == null) {
            int dx = 35, dz = 0;
            if (tPos != null) {
                double vx = me.getX() - tPos.getX(), vz = me.getZ() - tPos.getZ();
                double l = Math.max(1.0, Math.hypot(vx, vz));
                dx = (int) (vx / l * 35); dz = (int) (vz / l * 35);
            }
            leaveTo = me.add(dx, 0, dz);
        }
        baritone(mc, "#goto " + leaveTo.getX() + " " + leaveTo.getZ());
        st = St.LEAVE; timeout = 0;
        say(mc, "приват, ухожу");
    }

    // ===== БЛОК НЕ ЛОМАЕТСЯ =====
    static boolean watchBreak(MinecraftClient mc) {
        HitResult hr = mc.crosshairTarget;
        if (mc.interactionManager.isBreakingBlock() && hr instanceof BlockHitResult b && hr.getType() == HitResult.Type.BLOCK) {
            BlockPos bp = b.getBlockPos();
            if (!bp.equals(brkPos)) { brkPos = bp.toImmutable(); brkTicks = 0; }
            brkTicks++;
            float d = mc.world.getBlockState(bp).calcBlockBreakingDelta(mc.player, mc.world, bp);
            if (d <= 0f) {
                if (brkTicks > 40) { giveUp(mc, "блок не ломается, меняю цель", 12000); return true; }
            } else if (brkTicks > Math.max(60.0, 2.5 / d)) {
                if (++glitch > 3) { giveUp(mc, "блок не ломается, меняю цель", 12000); return true; }
                baritone(mc, "#stop");
                st = St.SWAP; swapStep = 1; wait = 60; brkTicks = 0;
                return true;
            }
        } else { brkTicks = 0; brkPos = null; }
        return false;
    }

    // ===== HUD =====
    static void renderHud(DrawContext ctx, MinecraftClient mc) {
        if (mc.player == null) return;
        var tr = mc.textRenderer;
        int sw = ctx.getScaledWindowWidth(), sh = ctx.getScaledWindowHeight();
        boolean chat = mc.currentScreen instanceof ChatScreen;

        if (enabled && mc.currentScreen == null) {
            int w = tr.getWidth(status);
            ctx.drawTextWithShadow(tr, status, sw / 2 - w / 2, sh / 2 + 14, statusColor);
        }

        long now = System.currentTimeMillis();
        notices.removeIf(n -> n.until() < now);
        int ny = 24;
        for (Notice n : notices) {
            int w = tr.getWidth(n.text());
            ctx.drawTextWithShadow(tr, n.text(), sw / 2 - w / 2, ny, n.color());
            ny += 12;
        }

        if (!(enabled || chat)) return;
        String[] lines = {"KeyFinder", "Синие: " + cBlue, "Зелёные: " + cGreen, "Красные: " + cRed,
            "Прочие ключи: " + cOther, "Гепл: " + cGapple, "Чарка: " + cChapple};
        int[] cols = {GOLD, BLUE, GREEN, RED, WHITE, GOLD, PURPLE};
        int pw = 118, ph = lines.length * 11 + 6;

        if (chat) {
            var win = mc.getWindow();
            double mx = mc.mouse.getX() * win.getScaledWidth() / (double) win.getWidth();
            double my = mc.mouse.getY() * win.getScaledHeight() / (double) win.getHeight();
                        boolean down = GLFW.glfwGetMouseButton(win.getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            if (down && !wasDown && mx >= hudX && mx <= hudX + pw && my >= hudY && my <= hudY + ph) {
                dragging = true; dragDX = (int) mx - hudX; dragDY = (int) my - hudY;
            }
            if (dragging && down) {
                hudX = MathHelper.clamp((int) mx - dragDX, 0, sw - pw);
                hudY = MathHelper.clamp((int) my - dragDY, 0, sh - ph);
            }
            if (!down && dragging) { dragging = false; saveHud(); }
            wasDown = down;
        } else { dragging = false; wasDown = false; }

        ctx.fill(hudX, hudY, hudX + pw, hudY + ph, 0xAA000000);
        for (int i = 0; i < lines.length; i++)
            ctx.drawTextWithShadow(tr, lines[i], hudX + 5, hudY + 4 + i * 11, cols[i]);
        if (chat) ctx.drawTextWithShadow(tr, "тяни мышкой", hudX, hudY + ph + 2, 0xFFAAAAAA);
    }

    static Path cfgPath() { return FabricLoader.getInstance().getConfigDir().resolve("keyfinder.txt"); }

    static void saveHud() {
        try { Files.writeString(cfgPath(), hudX + "," + hudY); } catch (Exception ignored) {}
    }

    static void loadHud() {
        try {
            String[] p = Files.readString(cfgPath()).trim().split(",");
            hudX = Integer.parseInt(p[0]); hudY = Integer.parseInt(p[1]);
        } catch (Exception ignored) {}
    }

    // ===== ИНИЦИАЛИЗАЦИЯ =====
    public void onInitializeClient() {
        loadHud();

        ClientSendMessageEvents.ALLOW_CHAT.register(msg -> {
            String m = msg.trim();
            if (m.startsWith("#keyfinder")) {
                String[] p = m.split("\\s+");
                handle(p.length > 1 ? p[1] : "");
                return false;
            }
            return true;
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommandManager.literal("keyfinder")
                .then(ClientCommandManager.argument("action", StringArgumentType.word())
                    .executes(ctx -> {
                        handle(StringArgumentType.getString(ctx, "action"));
                        return 1;
                    }))));

        // приват (WorldGuard): "Hey! Sorry, but you can't break that block here."
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            if (!enabled) return;
            String t = msg.getString().toLowerCase().replace('’', '\'');
            if (t.contains("that block here")) {
                if (tick - lastPrivTick > 20) privHit = true;
                lastPrivTick = tick;
            }
        });

        HudRenderCallback.EVENT.register((ctx, tc) -> renderHud(ctx, MinecraftClient.getInstance()));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            tick++;
            if (!enabled || mc.player == null || mc.world == null || mc.interactionManager == null) return;
            if (!mc.player.isAlive()) { stopAll(mc, "умер, выключаюсь"); return; }
            updateStatus();
            if (tick % 40 == 0) {
                trail.addLast(mc.player.getBlockPos());
                if (trail.size() > 25) trail.removeFirst();
            }
            if (mc.currentScreen != null && st != St.OPEN && st != St.LOOT && st != St.EC) return;
            if (wait > 0) { wait--; return; }

            if (mc.currentScreen == null) {
                if (privHit && st != St.ESC && st != St.EAT && st != St.LEAVE) {
                    privHit = false; startLeave(mc); return;
                }
                boolean free = st == St.SEARCH || st == St.GO || st == St.REPAIR || st == St.SPAWNER;
                if (free) {
                    if (playerNear(mc)) {
                        baritone(mc, "#stop");
                        mc.options.useKey.setPressed(false);
                        st = St.ESC; escStep = 0; escRepeat = false;
                        return;
                    }
                    if (mc.player.getHungerManager().getFoodLevel() < 20 && tick - lastEat > 100) {
                        baritone(mc, "#stop");
                        st = St.EAT; eatStep = 0;
                        return;
                    }
                    if (st != St.REPAIR && tick >= repairBanUntil && mainPick >= 0) {
                        ItemStack p = mc.player.getInventory().getStack(mainPick);
                        if (p.isDamageable() && dur(p) < PICK_LOW) { st = St.REPAIR; repStep = 0; return; }
                    }
                }
            }

            switch (st) {
                case SEARCH -> {
                    tEnt = null; tPos = null; spawnerPos = null;
                    Vec3d me = mc.player.getPos();
                    double best = Double.MAX_VALUE;
                    BlockPos foundSp = null;
                    for (Entity e : mc.world.getEntities()) {
                        if (!(e instanceof ChestMinecartEntity) || visEnts.contains(e.getUuid())) continue;
                        if (isBanned("e" + e.getUuid()) || inZone(e.getBlockPos())) continue;
                        double d = e.squaredDistanceTo(me);
                        if (d < best) { best = d; tEnt = e; }
                    }
                    if (tEnt != null) foundSp = findSpawner(mc, tEnt.getBlockPos(), 8);
                    BlockPos pp = mc.player.getBlockPos();
                    for (BlockPos q : BlockPos.iterateOutwards(pp, 40, 20, 40)) {
                        if (!mc.world.getBlockState(q).isOf(Blocks.CHEST)) continue;
                        if (visBlocks.contains(q) || isBanned("b" + q.asLong()) || inZone(q)) continue;
                        BlockPos sp = findSpawner(mc, q, 5);
                        if (sp == null) continue;
                        double d = Vec3d.ofCenter(q).squaredDistanceTo(me);
                        if (d < best) { best = d; tEnt = null; tPos = q.toImmutable(); foundSp = sp; }
                        break;
                    }
                    if (tEnt == null && tPos == null) {
                        if (tick - lastExplore > 200) { baritone(mc, "#explore"); lastExplore = tick; }
                        wait = 20;
                        return;
                    }
                    if (tEnt != null) tPos = tEnt.getBlockPos();
                    spawnerPos = foundSp;
                    say(mc, (tEnt != null ? "вагонетка: " : "сундук: ") + tPos.toShortString());
                    goTo(mc);
                    st = St.GO; timeout = 0; glitch = 0; waterTicks = 0; brkTicks = 0;
                    stuckAt = tick; stuckPos = mc.player.getPos();
                }
                case GO -> {
                    if (tEnt != null && tEnt.isRemoved()) { markVisited(mc); st = St.SEARCH; return; }
                    if (inReach(mc)) { baritone(mc, "#stop"); st = St.OPEN; attempts = 0; wait = 3; return; }
                    timeout++;
                    if (mc.player.isTouchingWater()) waterTicks++; else waterTicks = 0;
                    if (waterTicks > 400) { giveUp(mc, "долго в воде, меняю цель", 12000); return; }
                    if (timeout > 3600) { giveUp(mc, "не дошёл, меняю цель", 12000); return; }
                    if (watchBreak(mc)) return;
                    if (tick - stuckAt >= STUCK_TICKS) {
                        double moved = mc.player.getPos().distanceTo(stuckPos);
                        stuckPos = mc.player.getPos(); stuckAt = tick;
                        if (moved < 3.0) { giveUp(mc, "застрял, ищу другой путь", 6000); return; }
                    }
                }
                case SWAP -> {
                    if (swapStep == 1) {
                        swapPrev = mc.player.getInventory().getSelectedSlot();
                        mc.player.getInventory().setSelectedSlot((swapPrev + 1) % 9);
                        swapStep = 2; wait = 6;
                    } else if (swapStep == 2) {
                        mc.player.getInventory().setSelectedSlot(swapPrev);
                        swapStep = 3; wait = 4;
                    } else {
                        goTo(mc);
                        st = St.GO; stuckAt = tick; stuckPos = mc.player.getPos();
                    }
                }
                case OPEN -> {
                    if (mc.currentScreen instanceof GenericContainerScreen) {
                        st = St.LOOT; lootGuard = 0; lootTook = false; greenUntil = tick + 80;
                        return;
                    }
                    if (attempts++ < 8) { interact(mc); wait = 8; }
                    else { say(mc, "не открылось, пропускаю"); markVisited(mc); st = St.SEARCH; }
                }
                case LOOT -> {
                    if (mc.currentScreen instanceof GenericContainerScreen scr) lootStep(mc, scr);
                    else { markVisited(mc); lootTook = false; st = St.SEARCH; }
                }
                case EC -> {
                    if (ecStep == 0) { cmd(mc, "ec"); ecStep = 1; timeout = 0; wait = 15; return; }
                    timeout++;
                    if (mc.currentScreen instanceof GenericContainerScreen scr) {
                        var h = scr.getScreenHandler();
                        int size = h.getRows() * 9, total = h.slots.size();
                        if (h.getRows() >= 4) {
                            int b = -1;
                            for (int i = 0; i < size; i++) {
                                ItemStack s = h.getSlot(i).getStack();
                                if (s.isEmpty()) continue;
                                String n = s.getName().getString().toLowerCase();
                                if (n.contains("эндер") || n.contains("ender")) { b = i; break; }
                            }
                            if (b != -1) {
                                mc.interactionManager.clickSlot(h.syncId, b, 0, SlotActionType.PICKUP, mc.player);
                                wait = 15;
                            } else if (timeout > 80) {
                                say(mc, "не нашёл кнопку эндер-сундука");
                                mc.player.closeHandledScreen();
                                st = St.SEARCH; toSpawnerOrSearch(); wait = 10;
                            }
                        } else {
                            int l = -1;
                            for (int i = size; i < total; i++) if (want(h.getSlot(i).getStack())) { l = i; break; }
                            if (l == -1 || ++ecGuard > 60) {
                                mc.player.closeHandledScreen();
                                toSpawnerOrSearch(); wait = 10;
                            } else {
                                mc.interactionManager.clickSlot(h.syncId, l, 0, SlotActionType.QUICK_MOVE, mc.player);
                                wait = 2;
                            }
                        }
                    } else if (timeout > 100) {
                        say(mc, "/ec не открылся");
                        toSpawnerOrSearch(); wait = 10;
                    }
                }
                case SPAWNER -> {
                    if (spawnerPos == null || !mc.world.getBlockState(spawnerPos).isOf(Blocks.SPAWNER)) {
                        wait = spBroke ? 40 : 5;
                        spawnerPos = null; st = St.SEARCH;
                        return;
                    }
                    timeout++;
                    Vec3d eye = mc.player.getEyePos();
                    Vec3d c = Vec3d.ofCenter(spawnerPos);
                    if (closest(new Box(spawnerPos), eye).squaredDistanceTo(eye) <= 4.2 * 4.2) {
                        if (!spStopped) { baritone(mc, "#stop"); spStopped = true; }
                        if (mainPick >= 0 && mc.player.getInventory().getSelectedSlot() != mainPick)
                            mc.player.getInventory().setSelectedSlot(mainPick);
                        lookAt(mc, c);
                        Direction face = Direction.getFacing(eye.x - c.x, eye.y - c.y, eye.z - c.z);
                        mc.interactionManager.updateBlockBreakingProgress(spawnerPos, face);
                        mc.player.swingHand(Hand.MAIN_HAND);
                        spBroke = true;
                    } else if (!spPathed) {
                        baritone(mc, "#goto " + spawnerPos.getX() + " " + spawnerPos.getY() + " " + spawnerPos.getZ());
                        spPathed = true;
                    }
                    if (timeout > 900) { baritone(mc, "#stop"); spawnerPos = null; st = St.SEARCH; }
                }
                case EAT -> {
                    if (eatStep == 0) {
                        eatPrev = -1;
                        if (!isFood(mc.player.getOffHandStack())) {
                            int slot = -1;
                            for (int i = 0; i < 9; i++)
                                if (isFood(mc.player.getInventory().getStack(i))) { slot = i; break; }
                            if (slot == -1) {
                                cmd(mc, "hub");
                                stopAll(mc, "еды нет, написал /hub, выключаюсь");
                                return;
                            }
                            eatPrev = mc.player.getInventory().getSelectedSlot();
                            mc.player.getInventory().setSelectedSlot(slot);
                        }
                        mc.options.useKey.setPressed(true);
                        eatTicks = 0; eatStep = 1; wait = 3;
                    } else {
                        eatTicks++;
                        if ((eatTicks > 6 && !mc.player.isUsingItem()) || eatTicks > 120) {
                            mc.options.useKey.setPressed(false);
                            if (eatPrev >= 0) mc.player.getInventory().setSelectedSlot(eatPrev);
                            lastEat = tick; st = St.SEARCH; wait = 5;
                        }
                    }
                }
                case REPAIR -> {
                    ItemStack p = mc.player.getInventory().getStack(mainPick);
                    double d = dur(p);
                    if (repStep == 0) {
                        mc.player.getInventory().setSelectedSlot(mainPick);
                        baritone(mc, "#mine " + ORES);
                        repStep = 1; repBest = d; repLastGain = tick;
                        return;
                    }
                    if (d >= PICK_OK) {
                        baritone(mc, "#stop"); say(mc, "кирка починена");
                        st = St.SEARCH; repStep = 0; return;
                    }
                    if (d > repBest + 0.002) { repBest = d; repLastGain = tick; }
                    if (tick - repLastGain > 6000) {
                        baritone(mc, "#stop");
                        say(mc, "кирка не чинится (нет Mending?), иду дальше");
                        repairBanUntil = tick + 24000; st = St.SEARCH; repStep = 0;
                        return;
                    }
                    wait = 10;
                }
                case ESC -> {
                    if (escStep == 0) {
                        if (!escRepeat) cmd(mc, "sethome " + HOME_NAME);
                        escStep = 1; wait = 40;
                    } else if (escStep == 1) {
                        cmd(mc, "home 1");
                        escStep = 2; wait = 1200;
                    } else if (escStep == 2) {
                        cmd(mc, "home " + HOME_NAME);
                        escStep = 3; wait = 120;
                    } else {
                        if (playerNear(mc)) { escRepeat = true; escStep = 1; wait = 20; }
                        else { escRepeat = false; st = St.SEARCH; wait = 20; }
                    }
                }
                case LEAVE -> {
                    timeout++;
                    if (Math.hypot(mc.player.getX() - leaveTo.getX(), mc.player.getZ() - leaveTo.getZ()) < 4 || timeout > 900) {
                        baritone(mc, "#stop"); st = St.SEARCH; wait = 10;
                    }
                }
            }
        });
    }
                        }
