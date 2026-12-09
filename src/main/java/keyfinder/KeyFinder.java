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
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.tag.FluidTags;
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
import net.minecraft.world.RaycastContext;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
    static final int TOGGLE_KEY = GLFW.GLFW_KEY_K; // вкл/выкл
    static final int RESET_KEY = GLFW.GLFW_KEY_J;  // стереть память
    static final int FULLBRIGHT_KEY = GLFW.GLFW_KEY_L;
    static final int PLAYER_RADIUS = 65;
    static final int STUCK_TICKS = 300; // 15 сек
    static final float MIN_HP = 6.0f;   // 3 сердца: идём лечиться
    static final float OK_HP = 18.0f;   // 9 сердец: возвращаемся
    static final int TW = 124, TH = 18; // панель таймера
    static final int IW = 104, IH = 16; // индикатор ВКЛ/ВЫКЛ
    static final String HOME_NAME = "kordi";
    static final String S_SEARCH = "Долбоёб, он ищет...";
    static final String S_GO = "Да блять, я иду к нему";
    static final String S_OPEN = "Гандон, я его уже открыл";
    static final Set<net.minecraft.item.Item> TRASH = Set.of(
        Items.COBBLESTONE, Items.STONE, Items.COBBLED_DEEPSLATE, Items.DEEPSLATE, Items.GRAVEL,
        Items.DIRT, Items.COARSE_DIRT, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
        Items.TUFF, Items.NETHERRACK);

    static final int RED = 0xFFFF5555, YELLOW = 0xFFFFFF55, GREEN = 0xFF55FF55, GOLD = 0xFFFFAA00,
        AQUA = 0xFF55FFFF, WHITE = 0xFFFFFFFF, PURPLE = 0xFFFF55FF, BLUE = 0xFF5599FF;

    enum St { SEARCH, GO, OPEN, LOOT, EC, SPAWNER, EAT, ESC, LEAVE, SWAP, SHORE, HEAL }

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
    static BlockPos tPos, spawnerPos, leaveTo, shoreTo;
    static final Set<BlockPos> visBlocks = new HashSet<>();
    static final Set<BlockPos> noSpawner = new HashSet<>();
    static final Set<UUID> visEnts = new HashSet<>();
    static final Set<String> friends = new HashSet<>();
    static final Map<String, Long> banned = new HashMap<>();
    static final List<Zone> zones = new ArrayList<>();
    static final ArrayDeque<BlockPos> trail = new ArrayDeque<>();
    static final List<Notice> notices = new ArrayList<>();

    static int cBlue, cGreen, cRed, cOther, cGapple, cChapple;
    static String status = "";
    static int statusColor = WHITE;
    static long greenUntil, lastEat, lastPrivTick, stuckAt, lastProgress, expTick, returnAt;
    static boolean privHit, lootTook, pendingLoot, escRepeat, spPathed, spBroke, exploring, breakSeen;
    static boolean eatSwapped, toggleDown, resetDown, fullbright, fbDown, healing;
    static int lootGuard, ecStep, ecGuard, escStep, eatStep, eatTicks, eatPrev = -1, mainPick = -1, eatTries, healStep;
    static int glitch, swapStep, swapPrev, brkTicks, waterTicks, regoto, spPhase, spPrev, swimTicks, nullTicks;
    static float eatPitch;
    static BlockPos brkPos;
    static Vec3d stuckPos = Vec3d.ZERO, lastPos = Vec3d.ZERO, expPos = Vec3d.ZERO;

    static int hudX = 6, hudY = 40, timerX = 6, timerY = 130, indX = 6, indY = 6, dragDX, dragDY, dragId;
    static boolean wasDown;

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
        for (int i = size; i < size + 27 && i < h.slots.size(); i++)
            if (isTrash(h.getSlot(i).getStack())) return i;
        return -1;
    }

    // ===== УТИЛИТЫ =====
    static void say(MinecraftClient mc, String m) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[KeyFinder] " + m), false);
    }

    static void log(String s) {
        try {
            Files.writeString(FabricLoader.getInstance().getConfigDir().resolve("keyfinder_log.txt"),
                java.time.LocalDateTime.now().withNano(0) + " " + s + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) {}
    }

    static void baritone(MinecraftClient mc, String cmd) { mc.player.networkHandler.sendChatMessage(cmd); }

    static void cmd(MinecraftClient mc, String c) { mc.player.networkHandler.sendChatCommand(c); }

    static void releaseKeys(MinecraftClient mc) {
        mc.options.useKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.attackKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
    }

    // клавиша F: обмен рук
    static void swapHands(MinecraftClient mc) {
        mc.player.networkHandler.sendPacket(new PlayerActionC2SPacket(
            PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
    }

    static Vec3d pos(MinecraftClient mc) {
        return new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
    }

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

    // нет ли блоков между нами и целью
    static boolean canSee(MinecraftClient mc, Vec3d to, boolean block) {
        var hit = mc.world.raycast(new RaycastContext(
            mc.player.getEyePos(), to,
            block ? RaycastContext.ShapeType.OUTLINE : RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE, mc.player));
        if (hit.getType() == HitResult.Type.MISS) return true;
        return block && tPos != null && hit.getBlockPos().equals(tPos);
    }

    static boolean inReach(MinecraftClient mc) {
        Vec3d eye = mc.player.getEyePos();
        if (tEnt != null) {
            Vec3d p = closest(tEnt.getBoundingBox(), eye);
            return p.squaredDistanceTo(eye) <= 2.8 * 2.8 && canSee(mc, p, false);
        }
        if (tPos != null) {
            return closest(new Box(tPos), eye).squaredDistanceTo(eye) <= 4.0 * 4.0
                && canSee(mc, Vec3d.ofCenter(tPos), true);
        }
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

    // куда идти: на сам сундук сверху, иначе рядом с ним
    static BlockPos approach(MinecraftClient mc) {
        BlockPos g = goal();
        if (g == null || tEnt != null) return g;
        if (mc.world.getBlockState(g.up()).isAir()) return g.up();
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos n = g.offset(d);
            if (mc.world.getBlockState(n).isAir() && mc.world.getBlockState(n.up()).isAir()) return n;
        }
        return g.up();
    }

    static void goTo(MinecraftClient mc) {
        BlockPos g = approach(mc);
        if (g != null) baritone(mc, "#goto " + g.getX() + " " + g.getY() + " " + g.getZ());
    }

    static void beginGo(MinecraftClient mc) {
        st = St.GO; timeout = 0; glitch = 0; waterTicks = 0; brkTicks = 0; regoto = 0; breakSeen = false;
        stuckAt = tick; stuckPos = pos(mc); lastPos = stuckPos; lastProgress = tick;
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
        releaseKeys(mc);
        st = St.SEARCH;
        wait = 10;
    }

    static boolean playerNear(MinecraftClient mc) {
        for (var p : mc.world.getPlayers()) {
            if (p == mc.player || p.isSpectator()) continue;
            if (friends.contains(p.getName().getString().toLowerCase())) continue;
            if (p.distanceTo(mc.player) <= PLAYER_RADIUS) return true;
        }
        return false;
    }

    // есть ли вода над целью (океан, озеро)
    static boolean waterAbove(MinecraftClient mc, BlockPos p) {
        for (int dy = 1; dy <= 64; dy++) {
            BlockPos q = p.up(dy);
            if (q.getY() > 319) break;
            if (mc.world.getFluidState(q).isIn(FluidTags.WATER)) return true;
        }
        return false;
    }
        // ближайший берег (твёрдый блок с воздухом над ним)
    static BlockPos findShore(MinecraftClient mc) {
        BlockPos me = mc.player.getBlockPos();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int dx = -40; dx <= 40; dx += 2)
            for (int dz = -40; dz <= 40; dz += 2)
                for (int y = me.getY() + 8; y >= me.getY() - 10; y--) {
                    BlockPos p = new BlockPos(me.getX() + dx, y, me.getZ() + dz);
                    if (mc.world.getBlockState(p).getCollisionShape(mc.world, p).isEmpty()) continue;
                    if (!mc.world.getBlockState(p.up()).isAir() || !mc.world.getBlockState(p.up(2)).isAir()) continue;
                    double d = dx * dx + dz * dz + (y - me.getY()) * (y - me.getY());
                    if (d < bd) { bd = d; best = p; }
                    break;
                }
        return best;
    }

    // ещё один непосещённый сундук или вагонетка рядом со спавнером
    static boolean nextNear(MinecraftClient mc) {
        if (spawnerPos == null) return false;
        Vec3d sc = Vec3d.ofCenter(spawnerPos);
        Entity be = null;
        BlockPos bp = null;
        double bd = Double.MAX_VALUE;
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof ChestMinecartEntity) || visEnts.contains(e.getUuid())) continue;
            double d = e.squaredDistanceTo(sc);
            if (d <= 100 && d < bd) { bd = d; be = e; }
        }
        for (BlockPos q : BlockPos.iterate(spawnerPos.add(-8, -8, -8), spawnerPos.add(8, 8, 8))) {
            if (!mc.world.getBlockState(q).isOf(Blocks.CHEST) || visBlocks.contains(q)) continue;
            double d = Vec3d.ofCenter(q).squaredDistanceTo(sc);
            if (d < bd) { bd = d; be = null; bp = q.toImmutable(); }
        }
        if (be == null && bp == null) return false;
        tEnt = be;
        tPos = be != null ? be.getBlockPos() : bp;
        return true;
    }

    // ===== СТАТИСТИКА / УВЕДОМЛЕНИЯ =====
    static void resetStats() {
        cBlue = cGreen = cRed = cOther = cGapple = cChapple = 0;
        notices.clear();
    }

    static void notice(String t, int c, long ms) { notices.add(new Notice(t, c, System.currentTimeMillis() + ms)); }

    static void recordLoot(MinecraftClient mc, ItemStack s, int n) {
        String name = s.getName().getString();
        int t = cardType(s);
        if (isChapple(s)) { cChapple += n; notice("Нашёл ЧАРКУ x" + n, PURPLE, 10000); }
        else if (isGapple(s)) { cGapple += n; notice("Нашёл ГЕПЛ x" + n, GOLD, 10000); }
        else if (t == 1) { cBlue += n; notice("Нашёл СИНЮЮ ключ-карту x" + n, BLUE, 10000); }
        else if (t == 2) { cGreen += n; notice("Нашёл ЗЕЛЁНУЮ ключ-карту x" + n, GREEN, 10000); }
        else if (t == 3) { cRed += n; notice("Нашёл КРАСНУЮ ключ-карту x" + n, RED, 10000); }
        else { cOther += n; notice("Нашёл: " + name + " x" + n, AQUA, 10000); }
        log(name + " x" + n + (tPos != null ? " @ " + tPos.toShortString() : ""));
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
            case ESC -> { status = "Игрок рядом, прячусь на /home"; statusColor = RED; }
            case LEAVE -> { status = "Приват, ухожу"; statusColor = RED; }
            case SHORE -> { status = "Тону, плыву к берегу"; statusColor = RED; }
            case HEAL -> { status = "Лечусь на спавне"; statusColor = AQUA; }
        }
    }

    // ===== КОМАНДЫ =====
    static void stopAll(MinecraftClient mc, String msg) {
        enabled = false;
        healing = false;
        if (mc.player != null) { baritone(mc, "#stop"); say(mc, msg); }
        releaseKeys(mc);
        log("СТОП: " + msg);
        resetStats();
    }

    static void friendCmd(MinecraftClient mc, String[] a) {
        String act = a.length > 1 ? a[1] : "";
        String name = a.length > 2 ? a[2].toLowerCase() : "";
        switch (act) {
            case "add" -> {
                if (name.isEmpty()) { say(mc, "напиши ник: friend add Ник"); return; }
                friends.add(name); saveFriends();
                say(mc, "друг добавлен: " + a[2]);
            }
            case "remove" -> {
                if (name.isEmpty()) { say(mc, "напиши ник: friend remove Ник"); return; }
                friends.remove(name); saveFriends();
                say(mc, "друг убран: " + a[2]);
            }
            case "list" -> say(mc, friends.isEmpty() ? "друзей нет" : "друзья: " + String.join(", ", friends));
            default -> say(mc, "friend add Ник / friend remove Ник / friend list");
        }
    }

    static void handle(String... a) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        String arg = a.length > 0 ? a[0] : "";
        switch (arg) {
            case "start" -> {
                resetStats();
                enabled = true; st = St.SEARCH; wait = 0; privHit = false; escRepeat = false;
                exploring = false; pendingLoot = false; lootTook = false; swimTicks = 0; shoreTo = null;
                healing = false;
                trail.clear();
                int sel = mc.player.getInventory().getSelectedSlot();
                mainPick = -1;
                if (mc.player.getInventory().getStack(sel).isIn(ItemTags.PICKAXES)) mainPick = sel;
                else for (int i = 0; i < 9; i++)
                    if (mc.player.getInventory().getStack(i).isIn(ItemTags.PICKAXES)) { mainPick = i; break; }
                baritone(mc, "#set allowBreak true");
                baritone(mc, "#set allowPlace true");
                baritone(mc, "#set assumeWalkOnWater false");
                log("СТАРТ");
                say(mc, "ВКЛ");
            }
            case "stop" -> stopAll(mc, "ВЫКЛ");
            case "reset" -> {
                visBlocks.clear(); visEnts.clear(); banned.clear(); zones.clear(); noSpawner.clear();
                say(mc, "память очищена");
            }
            case "friend" -> friendCmd(mc, a);
            default -> say(mc, "команды: start, stop, reset, friend add/remove/list");
        }
    }

    // ===== ЛУТ =====
    // после сундука: ещё сундук рядом -> /ec (если был лут) -> спавнер
    static void afterTarget(MinecraftClient mc) {
        if (lootTook) { pendingLoot = true; lootTook = false; }
        wait = 10;
        if (nextNear(mc)) {
            say(mc, "рядом ещё один, иду к нему");
            goTo(mc);
            beginGo(mc);
            return;
        }
        if (pendingLoot) { st = St.EC; ecStep = 0; ecGuard = 0; }
        else toSpawnerOrSearch();
    }

    static void finishLoot(MinecraftClient mc) {
        mc.player.closeHandledScreen();
        markVisited(mc);
        greenUntil = tick + 80;
        afterTarget(mc);
    }

    static void toSpawnerOrSearch() {
        pendingLoot = false;
        if (spawnerPos != null) { st = St.SPAWNER; spPathed = false; spBroke = false; spPhase = 0; timeout = 0; }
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
                mc.interactionManager.clickSlot(h.syncId, t, 0, SlotActionType.QUICK_MOVE, mc.player);
            else
                mc.interactionManager.clickSlot(h.syncId, t, 1, SlotActionType.THROW, mc.player);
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
    static boolean inBox(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    static void renderHud(DrawContext ctx, MinecraftClient mc) {
        if (mc.player == null) return;
        var tr = mc.textRenderer;
        int sw = ctx.getScaledWindowWidth(), sh = ctx.getScaledWindowHeight();
        boolean chat = mc.currentScreen instanceof ChatScreen;

        String[] lines = {"KeyFinder", "Синие: " + cBlue, "Зелёные: " + cGreen, "Красные: " + cRed,
            "Прочие ключи: " + cOther, "Гепл: " + cGapple, "Чарка: " + cChapple};
        int[] cols = {GOLD, BLUE, GREEN, RED, WHITE, GOLD, PURPLE};
        int pw = 118, ph = lines.length * 11 + 6;
        boolean timerOn = enabled && st == St.ESC && escStep >= 2;

        if (chat) {
            var win = mc.getWindow();
            double mx = mc.mouse.getX() * win.getScaledWidth() / (double) win.getWidth();
            double my = mc.mouse.getY() * win.getScaledHeight() / (double) win.getHeight();
            boolean down = GLFW.glfwGetMouseButton(win.getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            if (down && !wasDown) {
                if (inBox(mx, my, hudX, hudY, pw, ph)) {
                    dragId = 1; dragDX = (int) mx - hudX; dragDY = (int) my - hudY;
                } else if (inBox(mx, my, timerX, timerY, TW, TH)) {
                    dragId = 2; dragDX = (int) mx - timerX; dragDY = (int) my - timerY;
                } else if (inBox(mx, my, indX, indY, IW, IH)) {
                    dragId = 3; dragDX = (int) mx - indX; dragDY = (int) my - indY;
                }
            }
            if (dragId == 1 && down) {
                hudX = MathHelper.clamp((int) mx - dragDX, 0, sw - pw);
                hudY = MathHelper.clamp((int) my - dragDY, 0, sh - ph);
            }
            if (dragId == 2 && down) {
                timerX = MathHelper.clamp((int) mx - dragDX, 0, sw - TW);
                timerY = MathHelper.clamp((int) my - dragDY, 0, sh - TH);
            }
            if (dragId == 3 && down) {
                indX = MathHelper.clamp((int) mx - dragDX, 0, sw - IW);
                indY = MathHelper.clamp((int) my - dragDY, 0, sh - IH);
            }
            if (!down && dragId != 0) { dragId = 0; saveHud(); }
            wasDown = down;
        } else { dragId = 0; wasDown = false; }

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

        // индикатор ВКЛ / ВЫКЛ (всегда виден)
        ctx.fill(indX, indY, indX + IW, indY + IH, 0xAA000000);
        ctx.drawTextWithShadow(tr, "KeyFinder: " + (enabled ? "ВКЛ" : "ВЫКЛ"), indX + 5, indY + 4, enabled ? GREEN : RED);

        if (!(enabled || chat)) return;

        ctx.fill(hudX, hudY, hudX + pw, hudY + ph, 0xAA000000);
        for (int i = 0; i < lines.length; i++)
            ctx.drawTextWithShadow(tr, lines[i], hudX + 5, hudY + 4 + i * 11, cols[i]);
        if (chat) ctx.drawTextWithShadow(tr, "тяни мышкой", hudX, hudY + ph + 2, 0xFFAAAAAA);

        if (timerOn || chat) {
            String tt;
            if (!timerOn) tt = "Таймер возврата";
            else if (escStep == 2) tt = "Возврат через: " + Math.max(0, (returnAt - tick) / 20) + " с";
            else tt = "Возвращаюсь...";
            ctx.fill(timerX, timerY, timerX + TW, timerY + TH, 0xAA000000);
            ctx.drawTextWithShadow(tr, tt, timerX + 5, timerY + 5, timerOn ? YELLOW : 0xFFAAAAAA);
        }
    }

    // ===== КОНФИГ И ДРУЗЬЯ =====
    static Path cfgPath() { return FabricLoader.getInstance().getConfigDir().resolve("keyfinder.txt"); }
    static Path friendsPath() { return FabricLoader.getInstance().getConfigDir().resolve("keyfinder_friends.txt"); }

    static void saveHud() {
        try {
            Files.writeString(cfgPath(), hudX + "," + hudY + "," + timerX + "," + timerY + "," + indX + "," + indY);
        } catch (Exception ignored) {}
    }

    static void loadHud() {
        try {
            String[] p = Files.readString(cfgPath()).trim().split(",");
            hudX = Integer.parseInt(p[0]); hudY = Integer.parseInt(p[1]);
            if (p.length >= 4) { timerX = Integer.parseInt(p[2]); timerY = Integer.parseInt(p[3]); }
            if (p.length >= 6) { indX = Integer.parseInt(p[4]); indY = Integer.parseInt(p[5]); }
        } catch (Exception ignored) {}
    }

    static void saveFriends() {
        try { Files.write(friendsPath(), friends); } catch (Exception ignored) {}
    }

    static void loadFriends() {
        try {
            for (String l : Files.readAllLines(friendsPath()))
                if (!l.isBlank()) friends.add(l.trim().toLowerCase());
        } catch (Exception ignored) {}
            }
        // ===== ИНИЦИАЛИЗАЦИЯ =====
    public void onInitializeClient() {
        loadHud();
        loadFriends();

        ClientSendMessageEvents.ALLOW_CHAT.register(msg -> {
            String m = msg.trim();
            if (m.startsWith("#keyfinder")) {
                String[] p = m.split("\\s+");
                String[] a = new String[p.length - 1];
                System.arraycopy(p, 1, a, 0, a.length);
                handle(a);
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
                    }))
                .then(ClientCommandManager.literal("friend")
                    .then(ClientCommandManager.literal("add")
                        .then(ClientCommandManager.argument("name", StringArgumentType.word())
                            .executes(ctx -> {
                                handle("friend", "add", StringArgumentType.getString(ctx, "name"));
                                return 1;
                            })))
                    .then(ClientCommandManager.literal("remove")
                        .then(ClientCommandManager.argument("name", StringArgumentType.word())
                            .executes(ctx -> {
                                handle("friend", "remove", StringArgumentType.getString(ctx, "name"));
                                return 1;
                            })))
                    .then(ClientCommandManager.literal("list")
                        .executes(ctx -> {
                            handle("friend", "list");
                            return 1;
                        })))));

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
            if (tick % 6000 == 0) noSpawner.clear();

            // вылетели с сервера больше чем на 5 секунд: выключаемся
            if (mc.player == null || mc.world == null) {
                if (enabled && ++nullTicks > 100) { enabled = false; healing = false; }
            } else nullTicks = 0;

            // бинды: K вкл/выкл, J стереть память, L фулбрайт
            if (mc.player != null && mc.currentScreen == null) {
                long wh = mc.getWindow().getHandle();
                boolean k = GLFW.glfwGetKey(wh, TOGGLE_KEY) == GLFW.GLFW_PRESS;
                if (k && !toggleDown) handle(enabled ? "stop" : "start");
                toggleDown = k;
                boolean r = GLFW.glfwGetKey(wh, RESET_KEY) == GLFW.GLFW_PRESS;
                if (r && !resetDown) handle("reset");
                resetDown = r;
                boolean f = GLFW.glfwGetKey(wh, FULLBRIGHT_KEY) == GLFW.GLFW_PRESS;
                if (f && !fbDown) {
                    fullbright = !fullbright;
                    if (!fullbright) mc.player.removeStatusEffect(StatusEffects.NIGHT_VISION);
                    say(mc, "фулбрайт " + (fullbright ? "ВКЛ" : "ВЫКЛ"));
                }
                fbDown = f;
            }
            if (mc.player != null && fullbright && tick % 40 == 0
                && !mc.player.hasStatusEffect(StatusEffects.NIGHT_VISION)) {
                mc.player.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, 1000000, 0, false, false));
            }

            if (!enabled || mc.player == null || mc.world == null || mc.interactionManager == null) return;
            if (!mc.player.isAlive()) { stopAll(mc, "умер, выключаюсь"); return; }
            updateStatus();
            if (mc.player.isTouchingWater()) swimTicks++; else swimTicks = 0;

            // защита: мало здоровья -> /sethome kordi, /spawn, ждём, /home kordi
            if (!healing && st != St.ESC && st != St.SHORE && mc.player.getHealth() <= MIN_HP) {
                baritone(mc, "#stop");
                releaseKeys(mc);
                if (mc.currentScreen != null) mc.player.closeHandledScreen();
                healing = true; healStep = 0; timeout = 0; wait = 0; privHit = false;
                st = St.HEAL;
                say(mc, "мало HP, иду лечиться на /spawn");
                return;
            }
            // защита: кирка почти сломана
            if (tick % 20 == 0 && mainPick >= 0) {
                ItemStack pk = mc.player.getInventory().getStack(mainPick);
                if (pk.isIn(ItemTags.PICKAXES) && pk.isDamageable() && pk.getMaxDamage() - pk.getDamage() <= 20) {
                    cmd(mc, "home 1");
                    stopAll(mc, "кирка почти сломана, /home 1, выключаюсь");
                    return;
                }
            }

            if (tick % 40 == 0) {
                trail.addLast(mc.player.getBlockPos());
                if (trail.size() > 25) trail.removeFirst();
            }
            if (mc.currentScreen != null && st != St.OPEN && st != St.LOOT && st != St.EC) return;
            if (wait > 0) { wait--; return; }

            if (mc.currentScreen == null) {
                if (privHit && !healing && st != St.ESC && st != St.EAT && st != St.LEAVE && st != St.SHORE) {
                    privHit = false; releaseKeys(mc); startLeave(mc); return;
                }
                if (healing && st == St.SEARCH) st = St.HEAL;
                boolean free = !healing && (st == St.SEARCH || st == St.GO || st == St.SPAWNER);
                if (free) {
                    if (swimTicks > 100 || (mc.player.isTouchingWater() && mc.player.getAir() < 150)) {
                        baritone(mc, "#stop");
                        releaseKeys(mc);
                        st = St.SHORE; shoreTo = null; timeout = 0;
                        say(mc, "в воде, плыву к берегу");
                        return;
                    }
                    if (playerNear(mc)) {
                        log("игрок рядом, ухожу на /home 1");
                        baritone(mc, "#stop");
                        releaseKeys(mc);
                        st = St.ESC; escStep = 0; escRepeat = false;
                        return;
                    }
                    if (mc.player.getHungerManager().getFoodLevel() < 20 && tick - lastEat > 100) {
                        baritone(mc, "#stop");
                        releaseKeys(mc);
                        st = St.EAT; eatStep = 0;
                        return;
                    }
                }
            }

            switch (st) {
                case SEARCH -> {
                    tEnt = null; tPos = null; spawnerPos = null;
                    Vec3d me = pos(mc);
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
                        if (visBlocks.contains(q) || noSpawner.contains(q)) continue;
                        if (isBanned("b" + q.asLong()) || inZone(q)) continue;
                        BlockPos sp = findSpawner(mc, q, 5);
                        if (sp == null) { noSpawner.add(q.toImmutable()); continue; }
                        double d = Vec3d.ofCenter(q).squaredDistanceTo(me);
                        if (d < best) { best = d; tEnt = null; tPos = q.toImmutable(); foundSp = sp; }
                        break;
                    }
                    if (tEnt == null && tPos == null) {
                        if (!exploring) {
                            baritone(mc, "#explore");
                            exploring = true; expPos = me; expTick = tick;
                        } else if (tick - expTick > 100) {
                            if (me.distanceTo(expPos) < 3.0) baritone(mc, "#explore");
                            expPos = me; expTick = tick;
                        }
                        wait = 30;
                        return;
                    }
                    exploring = false;
                    if (tEnt != null) tPos = tEnt.getBlockPos();
                    spawnerPos = foundSp;
                    if (waterAbove(mc, tPos)) {
                        banTarget(1000000);
                        say(mc, "цель под водой, пропускаю: " + tPos.toShortString());
                        tEnt = null; tPos = null; spawnerPos = null;
                        wait = 5;
                        return;
                    }
                    say(mc, (tEnt != null ? "вагонетка: " : "сундук: ") + tPos.toShortString());
                    goTo(mc);
                    beginGo(mc);
                }
                case GO -> {
                    if (tEnt != null && tEnt.isRemoved()) { markVisited(mc); st = St.SEARCH; return; }
                    if (inReach(mc)) { baritone(mc, "#stop"); st = St.OPEN; attempts = 0; wait = 3; return; }
                    timeout++;
                    if (mc.player.isTouchingWater()) waterTicks++; else waterTicks = 0;
                    if (waterTicks > 400) { giveUp(mc, "долго в воде, меняю цель", 12000); return; }
                    if (timeout > 3600) { giveUp(mc, "не дошёл, меняю цель", 12000); return; }
                    Vec3d pn = pos(mc);
                    if (mc.interactionManager.isBreakingBlock()) { breakSeen = true; lastProgress = tick; }
                    if (pn.distanceTo(lastPos) > 0.2) { lastPos = pn; lastProgress = tick; }
                    if (watchBreak(mc)) return;
                    if (tick - lastProgress > 80) {
                        if (++regoto > 3) { giveUp(mc, "стою на месте, меняю цель", 6000); return; }
                        goTo(mc);
                        lastProgress = tick;
                    }
                    if (tick - stuckAt >= STUCK_TICKS) {
                        double moved = pn.distanceTo(stuckPos);
                        boolean br = breakSeen;
                        stuckPos = pn; stuckAt = tick; breakSeen = false;
                        if (moved < 3.0 && !br) { giveUp(mc, "застрял, ищу другой путь", 6000); return; }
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
                        st = St.GO; stuckAt = tick; stuckPos = pos(mc); lastPos = stuckPos; lastProgress = tick;
                    }
                                      }
                                    case OPEN -> {
                    if (mc.currentScreen instanceof GenericContainerScreen) {
                        st = St.LOOT; lootGuard = 0; lootTook = false; greenUntil = tick + 80;
                        return;
                    }
                    if (attempts++ < 8) { interact(mc); wait = 8; }
                    else { say(mc, "не открылось, пропускаю"); markVisited(mc); afterTarget(mc); }
                }
                case LOOT -> {
                    if (mc.currentScreen instanceof GenericContainerScreen scr) lootStep(mc, scr);
                    else { markVisited(mc); afterTarget(mc); }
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
                                toSpawnerOrSearch(); wait = 10;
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
                        mc.options.attackKey.setPressed(false);
                        wait = spBroke ? 40 : 5;
                        spawnerPos = null; st = St.SEARCH;
                        return;
                    }
                    timeout++;
                    Vec3d eye = mc.player.getEyePos();
                    double dist = closest(new Box(spawnerPos), eye).distanceTo(eye);
                    if (dist <= 2.2) {
                        if (spPhase == 0) { // подошли вплотную: берём другой слот
                            baritone(mc, "#stop");
                            spPrev = mc.player.getInventory().getSelectedSlot();
                            int other = ((mainPick >= 0 ? mainPick : spPrev) + 1) % 9;
                            mc.player.getInventory().setSelectedSlot(other);
                            spPhase = 1; wait = 8;
                        } else if (spPhase == 1) { // возвращаем кирку
                            mc.player.getInventory().setSelectedSlot(mainPick >= 0 ? mainPick : spPrev);
                            spPhase = 2; wait = 6;
                        } else { // копаем: держим левую кнопку
                            lookAt(mc, Vec3d.ofCenter(spawnerPos));
                            mc.options.attackKey.setPressed(true);
                            spBroke = true;
                        }
                    } else {
                        mc.options.attackKey.setPressed(false);
                        spPhase = 0;
                        if (!spPathed || tick % 100 == 0) {
                            BlockPos n = spawnerPos.up();
                            for (Direction d : Direction.Type.HORIZONTAL) {
                                BlockPos q = spawnerPos.offset(d);
                                if (mc.world.getBlockState(q).isAir() && mc.world.getBlockState(q.up()).isAir()) { n = q; break; }
                            }
                            baritone(mc, "#goto " + n.getX() + " " + n.getY() + " " + n.getZ());
                            spPathed = true;
                        }
                    }
                    if (timeout > 1200) {
                        mc.options.attackKey.setPressed(false);
                        baritone(mc, "#stop"); spawnerPos = null; st = St.SEARCH;
                    }
                }
                case EAT -> {
                    switch (eatStep) {
                        case 0 -> {
                            eatPrev = -1; eatSwapped = false; eatTries = 0;
                            eatPitch = mc.player.getPitch();
                            if (isFood(mc.player.getOffHandStack())) { eatStep = 3; return; }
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
                            eatStep = 1; wait = 3;
                        }
                        case 1 -> { // F: еда в левую руку
                            swapHands(mc);
                            eatSwapped = true;
                            eatStep = 2; wait = 8;
                        }
                        case 2 -> {
                            if (isFood(mc.player.getOffHandStack())) eatStep = 3;
                            else if (++eatTries > 3) {
                                if (eatPrev >= 0) mc.player.getInventory().setSelectedSlot(eatPrev);
                                lastEat = tick; exploring = false; st = St.SEARCH; wait = 5;
                            } else wait = 5;
                        }
                        case 3 -> {
                            mc.player.setPitch(-90.0f); // смотрим в небо, чтобы не тыкать в блоки
                            mc.options.useKey.setPressed(true);
                            eatTicks = 0; eatStep = 4; wait = 3;
                        }
                        case 4 -> {
                            eatTicks++;
                            if ((eatTicks > 6 && !mc.player.isUsingItem()) || eatTicks > 120) {
                                mc.options.useKey.setPressed(false);
                                if (eatSwapped) { swapHands(mc); wait = 8; } // F назад
                                eatStep = 5;
                            }
                        }
                        case 5 -> {
                            if (eatPrev >= 0) mc.player.getInventory().setSelectedSlot(eatPrev);
                            mc.player.setPitch(eatPitch);
                            lastEat = tick; exploring = false; st = St.SEARCH; wait = 5;
                        }
                        default -> { exploring = false; st = St.SEARCH; }
                    }
                }
                case ESC -> {
                    if (escStep == 0) {
                        if (!escRepeat) cmd(mc, "sethome " + HOME_NAME);
                        escStep = 1; wait = 40;
                    } else if (escStep == 1) {
                        cmd(mc, "home 1");
                        escStep = 2; wait = 1200; returnAt = tick + 1200;
                    } else if (escStep == 2) {
                        cmd(mc, "home " + HOME_NAME);
                        escStep = 3; wait = 120;
                    } else {
                        if (playerNear(mc)) { escRepeat = true; escStep = 1; wait = 20; }
                        else { escRepeat = false; exploring = false; st = St.SEARCH; wait = 20; }
                    }
                }
                case LEAVE -> {
                    timeout++;
                    if (Math.hypot(mc.player.getX() - leaveTo.getX(), mc.player.getZ() - leaveTo.getZ()) < 4 || timeout > 900) {
                        baritone(mc, "#stop"); exploring = false; st = St.SEARCH; wait = 10;
                    }
                }
                case HEAL -> {
                    switch (healStep) {
                        case 0 -> { cmd(mc, "sethome " + HOME_NAME); healStep = 1; wait = 40; }
                        case 1 -> { cmd(mc, "spawn"); healStep = 2; timeout = 0; wait = 100; }
                        case 2 -> {
                            if (mc.player.getHealth() >= OK_HP) {
                                say(mc, "здоровье восстановилось, возвращаюсь");
                                cmd(mc, "home " + HOME_NAME);
                                healStep = 3; wait = 120;
                            } else if (mc.player.getHungerManager().getFoodLevel() < 18 && tick - lastEat > 100) {
                                st = St.EAT; eatStep = 0;
                            } else if (++timeout > 300) {
                                stopAll(mc, "здоровье не восстанавливается, выключаюсь");
                            } else wait = 20;
                        }
                        default -> { healing = false; exploring = false; st = St.SEARCH; wait = 20; }
                    }
                }
                case SHORE -> {
                    timeout++;
                    boolean wet = mc.player.isTouchingWater();
                    mc.options.jumpKey.setPressed(wet); // всплываем
                    if (!wet && mc.player.isOnGround()) {
                        mc.options.jumpKey.setPressed(false);
                        baritone(mc, "#stop");
                        exploring = false; swimTicks = 0;
                        st = St.SEARCH; wait = 10;
                        return;
                    }
                    if (shoreTo == null || timeout % 100 == 0) {
                        BlockPos s = findShore(mc);
                        if (s != null && !s.equals(shoreTo)) {
                            shoreTo = s;
                            baritone(mc, "#goto " + s.getX() + " " + (s.getY() + 1) + " " + s.getZ());
                        }
                    }
                    if (mc.player.getAir() < 40 || timeout > 1200 || (shoreTo == null && timeout > 200)) {
                        cmd(mc, "home 1");
                        stopAll(mc, "тону, телепорт на /home 1, выключаюсь");
                    }
                }
            }
        });
    }
                                    }
