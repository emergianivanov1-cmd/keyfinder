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
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.SculkShriekerBlockEntity;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.ingame.GrindstoneScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.command.CommandSource;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.WardenEntity;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.Item;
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
import net.minecraft.world.biome.BiomeKeys;
import net.minecraft.world.chunk.WorldChunk;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;

public class KeyFinder implements ClientModInitializer {

    // ===== НАСТРОЙКИ =====
    static final int PLAYER_RADIUS = 65, STUCK_TICKS = 300, MIN_EFF = 1;
    static final int MAX_DIST = 500;    // цели дальше этого игнорируем
    static final int LIM = 15900;       // граница: бартер начинается с 16000 по X или Z
    static final int SHRIEK_R = 16;     // зона вокруг крикуна, где цели пропускаем
    static final int DANGER_R = 20;     // ближе этого к крикуну: стоп и назад
    static final int SNEAK_R = 32;      // ближе этого к крикуну: крадёмся
    static final float MIN_HP = 6.0f, OK_HP = 18.0f;      // 3 сердца: лечиться, 9 сердец: назад
    static final double PICK_LOW = 0.15, PICK_OK = 0.75;  // запасная кирка: уходим на 15%, возвращаем на 75%
    static final double SWITCH_GAP = 6.0;                 // насколько ближе должна быть новая цель
    static final int TW = 124, TH = 18, IW = 104, IH = 16;
    static final String HOME_NAME = "kordi";
    static final String S_SEARCH = "Долбоёб, он ищет...";
    static final String S_GO = "Да блять, я иду к нему";
    static final String S_OPEN = "Гандон, я его уже открыл";
    static final String[] ACTIONS = {"off_on", "fullbright", "reset", "grind"};
    static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
    static final Set<Item> TRASH = Set.of(
        Items.COBBLESTONE, Items.STONE, Items.COBBLED_DEEPSLATE, Items.DEEPSLATE, Items.GRAVEL,
        Items.DIRT, Items.COARSE_DIRT, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
        Items.TUFF, Items.NETHERRACK);

    static final int RED = 0xFFFF5555, YELLOW = 0xFFFFFF55, GREEN = 0xFF55FF55, GOLD = 0xFFFFAA00,
        AQUA = 0xFF55FFFF, WHITE = 0xFFFFFFFF, PURPLE = 0xFFFF55FF, BLUE = 0xFF5599FF;

    enum St { SEARCH, GO, OPEN, LOOT, EC, SPAWNER, EAT, ESC, LEAVE, SWAP, SHORE, HEAL, SPARE, GRIND }

    record Notice(String text, int color, long until) {}
    record Tgt(BlockPos pos, Entity ent, BlockPos sp, double d, boolean cart, UUID uuid) {}

    static class Zone {
        BlockPos c; int r; boolean v; // v = считать и по высоте (крикуны)
        Zone(BlockPos c, int r, boolean v) { this.c = c; this.r = r; this.v = v; }
    }

    // запомненная цель (сундук у спавнера или вагонетка)
    static class Mem {
        BlockPos pos, sp;
        boolean cart;
        UUID uuid;
        int tries, miss;
    }

    // ===== СОСТОЯНИЕ =====
    static boolean enabled, privHit, lootTook, pendingLoot, escRepeat, spPathed, spBroke, breakSeen, eatSwapped;
    static boolean fullbright, healing, grindMode, spareMode, spareBack, wasDown, tCart, spMine, sneaking;
    static St st = St.SEARCH;
    static long tick, greenUntil, lastEat, lastPrivTick, stuckAt, lastProgress, returnAt, spareFail,
        exploreAt, workTicks, baseSecs, switchCool, dangerCool, awayCool;
    static int wait, timeout, attempts, lootGuard, ecStep, ecGuard, escStep, eatStep, eatTicks, eatTries, healStep;
    static int eatPrev = -1, mainPick = -1, spareSlot = -1;
    static int glitch, swapStep, swapPrev, brkTicks, waterTicks, regoto, spPhase, spPrev, swimTicks, nullTicks;
    static int spStep, gStep, gTries, gGuard, gSub, gEmpty, gNone, gCount, goneTicks, dlCache;
    static int statusColor = WHITE;
    static int hudX = 6, hudY = 40, timerX = 6, timerY = 150, indX = 6, indY = 6, dragDX, dragDY, dragId;
    static float eatPitch;
    static String status = "", capture, leaveText = "Приват, ухожу";
    static Entity tEnt;
    static UUID tUuid;
    static BlockPos tPos, spawnerPos, leaveTo, shoreTo, brkPos, gPos;
    static Item gCur;
    static Vec3d stuckPos = Vec3d.ZERO, lastPos = Vec3d.ZERO, exploreFrom = Vec3d.ZERO;
    static int[] exploreTo;

    static final Set<BlockPos> visBlocks = new HashSet<>(), noSpawner = new HashSet<>(), shriekers = new HashSet<>();
    static final Set<UUID> visEnts = new HashSet<>();
    static final Set<String> friends = new HashSet<>();
    static final Set<Long> cells = new HashSet<>();
    static final Set<Item> gTypes = new HashSet<>(), gBad = new HashSet<>();
    static final Map<String, Long> banned = new HashMap<>();
    static final Map<String, Mem> mem = new LinkedHashMap<>();
    static final Map<String, Integer> binds = new LinkedHashMap<>(), KEYS = new LinkedHashMap<>();
    static final Map<String, Boolean> bindDown = new HashMap<>();
    static final List<Zone> zones = new ArrayList<>();
    static final List<Notice> notices = new ArrayList<>();
    static final List<Tgt> tgts = new ArrayList<>();
    static final ArrayDeque<BlockPos> trail = new ArrayDeque<>();
    static final long[] cnt = new long[7], tot = new long[7]; // синие, зелёные, красные, др.ключи, гепл, чарка, эфф.

    static {
        for (char ch = 'A'; ch <= 'Z'; ch++) KEYS.put(String.valueOf(ch), (int) ch);
        for (int i = 0; i <= 9; i++) { KEYS.put(String.valueOf(i), 48 + i); KEYS.put("NUM" + i, 320 + i); }
        for (int i = 1; i <= 12; i++) KEYS.put("F" + i, 289 + i);
        KEYS.put("UP", 265); KEYS.put("DOWN", 264); KEYS.put("LEFT", 263); KEYS.put("RIGHT", 262);
        KEYS.put("INSERT", 260); KEYS.put("DELETE", 261); KEYS.put("HOME", 268); KEYS.put("END", 269);
        KEYS.put("PAGEUP", 266); KEYS.put("PAGEDOWN", 267);
    }

    // ===== ПРЕДМЕТЫ =====
    static boolean isGapple(ItemStack s) { return s.isOf(Items.GOLDEN_APPLE); }
    static boolean isChapple(ItemStack s) { return s.isOf(Items.ENCHANTED_GOLDEN_APPLE); }

    static boolean isEff(ItemStack s) {
        if (!s.isOf(Items.ENCHANTED_BOOK)) return false;
        ItemEnchantmentsComponent c = s.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (c == null) return false;
        for (var e : c.getEnchantments())
            if (e.matchesKey(Enchantments.EFFICIENCY) && c.getLevel(e) >= MIN_EFF) return true;
        return false;
    }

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
        return isGapple(s) || isChapple(s) || cardType(s) > 0 || isEff(s);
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

    static double dur(ItemStack s) {
        if (!s.isDamageable() || s.getMaxDamage() <= 0) return 1.0;
        return 1.0 - s.getDamage() / (double) s.getMaxDamage();
    }

    // зачарованный предмет (книги не считаются, у них свой компонент)
    static boolean enchanted(ItemStack s) {
        ItemEnchantmentsComponent e = s.get(DataComponentTypes.ENCHANTMENTS);
        return e != null && !e.isEmpty();
    }

    // что точим: зачарованное, без прочности (кирки и броня не трогаются)
    static boolean grindable(ItemStack s) {
        return !s.isEmpty() && !s.isDamageable() && !s.isOf(Items.ENCHANTED_BOOK)
            && !gBad.contains(s.getItem()) && enchanted(s);
    }

    // что выкидываем: тот же вид, уже без зачарований
    static boolean droppable(ItemStack s) {
        return !s.isEmpty() && gTypes.contains(s.getItem()) && !gBad.contains(s.getItem())
            && !s.isDamageable() && !enchanted(s);
    }
        // ===== УТИЛИТЫ =====
    static Path cfg(String n) { return FabricLoader.getInstance().getConfigDir().resolve(n); }

        static void say(MinecraftClient mc, String m) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[RWCore client] " + m), false);
        }

    static void log(String s) {
        try {
            Files.writeString(cfg("keyfinder_log.txt"),
                java.time.LocalDateTime.now().withNano(0) + " " + s + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) {}
    }

    static void baritone(MinecraftClient mc, String c) { mc.player.networkHandler.sendChatMessage(c); }
    static void cmd(MinecraftClient mc, String c) { mc.player.networkHandler.sendChatCommand(c); }

    static void releaseKeys(MinecraftClient mc) {
        mc.options.useKey.setPressed(false);
        mc.options.sneakKey.setPressed(sneaking); // крадёмся, пока рядом крикун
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

    // между нами и блоком нет других блоков
    static boolean canSeeBlock(MinecraftClient mc, BlockPos p) {
        var hit = mc.world.raycast(new RaycastContext(mc.player.getEyePos(), Vec3d.ofCenter(p),
            RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(p);
    }

    static boolean reach(MinecraftClient mc, BlockPos p) {
        Vec3d eye = mc.player.getEyePos();
        return closest(new Box(p), eye).squaredDistanceTo(eye) <= 16.0 && canSeeBlock(mc, p);
    }

    static boolean inReach(MinecraftClient mc) {
        Vec3d eye = mc.player.getEyePos();
        if (tCart) {
            if (tEnt == null || tEnt.isRemoved()) return false;
            Vec3d p = closest(tEnt.getBoundingBox(), eye);
            if (p.squaredDistanceTo(eye) > 2.8 * 2.8) return false;
            var hit = mc.world.raycast(new RaycastContext(eye, p, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, mc.player));
            return hit.getType() == HitResult.Type.MISS;
        }
        return tPos != null && reach(mc, tPos);
    }

    static void useBlock(MinecraftClient mc, BlockPos p) {
        Vec3d eye = mc.player.getEyePos(), c = Vec3d.ofCenter(p);
        lookAt(mc, c);
        Direction side = Direction.getFacing(eye.x - c.x, eye.y - c.y, eye.z - c.z);
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(c, side, p, false));
    }

    static void interact(MinecraftClient mc) {
        if (tCart) {
            if (tEnt == null || tEnt.isRemoved()) return;
            Vec3d hit = closest(tEnt.getBoundingBox(), mc.player.getEyePos());
            lookAt(mc, hit);
            mc.interactionManager.interactEntityAtLocation(mc.player, tEnt, new EntityHitResult(tEnt, hit), Hand.MAIN_HAND);
            mc.interactionManager.interactEntity(mc.player, tEnt, Hand.MAIN_HAND);
        } else if (tPos != null) useBlock(mc, tPos);
    }

    static BlockPos goal() { return (tEnt != null && !tEnt.isRemoved()) ? tEnt.getBlockPos() : tPos; }

    static boolean air(MinecraftClient mc, BlockPos p) { return mc.world.getBlockState(p).isAir(); }

    // граница мира: бартер начинается с 16000 по X или Z
    static int cl(double v) { return (int) Math.max(-LIM, Math.min(LIM, v)); }
    static boolean outside(double x, double z) { return Math.abs(x) > LIM || Math.abs(z) > LIM; }

    // куда встать рядом с блоком (сверху или сбоку)
    static BlockPos near(MinecraftClient mc, BlockPos g, boolean upFirst) {
        if (upFirst && air(mc, g.up())) return g.up();
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos n = g.offset(d);
            if (air(mc, n) && air(mc, n.up())) return n;
        }
        return g.up();
    }

    static void goTo(MinecraftClient mc) {
        BlockPos g = tCart ? goal() : near(mc, tPos, true);
        if (g != null) baritone(mc, "#goto " + g.getX() + " " + g.getY() + " " + g.getZ());
    }

    static void beginGo(MinecraftClient mc) {
        st = St.GO; timeout = 0; glitch = 0; waterTicks = 0; brkTicks = 0; regoto = 0; goneTicks = 0; breakSeen = false;
        stuckAt = tick; stuckPos = pos(mc); lastPos = stuckPos; lastProgress = tick;
    }

    static String tkey() { return tCart && tUuid != null ? "e" + tUuid : "b" + (tPos == null ? 0 : tPos.asLong()); }
    static void banTarget(long ticks) { banned.put(tkey(), tick + ticks); }
    static boolean isBanned(String k) { return banned.getOrDefault(k, 0L) > tick; }

    static boolean inZone(BlockPos p) {
        for (Zone z : zones) {
            double dx = p.getX() - z.c.getX(), dz = p.getZ() - z.c.getZ();
            double dy = z.v ? p.getY() - z.c.getY() : 0;
            if (Math.sqrt(dx * dx + dy * dy + dz * dz) <= z.r) return true;
        }
        return false;
    }

    // ===== КРИКУНЫ И ГЛУБОКАЯ ТЬМА =====
    static BlockPos nearestShrieker(Vec3d p) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos s : shriekers) {
            double dx = s.getX() + 0.5 - p.x, dy = s.getY() + 0.5 - p.y, dz = s.getZ() + 0.5 - p.z;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bd) { bd = d; best = s; }
        }
        return best;
    }

    static double shriekDist(Vec3d p) {
        BlockPos s = nearestShrieker(p);
        if (s == null) return Double.MAX_VALUE;
        return Math.sqrt(Vec3d.ofCenter(s).squaredDistanceTo(p));
    }

    // биом глубокой тьмы (там древний город)
    static boolean deepDark(MinecraftClient mc, BlockPos p) {
        return mc.world.getBiome(p).matchesKey(BiomeKeys.DEEP_DARK);
    }

    // прямая линия от a до b проходит рядом с крикуном
    static boolean lineRisky(Vec3d a, Vec3d b) {
        if (shriekers.isEmpty()) return false;
        int n = (int) (a.distanceTo(b) / 6.0) + 1;
        for (int i = 0; i <= n; i++)
            if (shriekDist(a.lerp(b, i / (double) n)) <= DANGER_R + 4) return true;
        return false;
    }

    // 2 = стоп и назад, 1 = красться, 0 = спокойно
    static int dangerLevel(MinecraftClient mc) {
        double d = shriekDist(pos(mc));
        if (d <= DANGER_R || deepDark(mc, mc.player.getBlockPos())) return 2;
        return d <= SNEAK_R ? 1 : 0;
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

    static void forget(String key) { mem.remove(key); }

    static void setTarget(Tgt t) {
        tEnt = t.ent(); tPos = t.pos(); spawnerPos = t.sp(); tCart = t.cart(); tUuid = t.uuid();
    }

    static void clearTarget() {
        tEnt = null; tPos = null; spawnerPos = null; tCart = false; tUuid = null;
    }

    static void markVisited(MinecraftClient mc) {
        if (tCart) {
            if (tUuid != null) visEnts.add(tUuid);
            forget(tkey());
            saveMem();
            return;
        }
        if (tPos == null) return;
        visBlocks.add(tPos);
        forget(tkey());
        BlockState bs = mc.world.getBlockState(tPos);
        if (bs.isOf(Blocks.CHEST) && bs.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos n = tPos.offset(d);
                if (mc.world.getBlockState(n).isOf(Blocks.CHEST)) { visBlocks.add(n); forget("b" + n.asLong()); }
            }
        }
        saveMem();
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

    // над целью есть вода (океан, озеро)
    static boolean waterAbove(MinecraftClient mc, BlockPos p) {
        for (int dy = 1; dy <= 64; dy++) {
            BlockPos q = p.up(dy);
            if (q.getY() > 319) break;
            if (mc.world.getFluidState(q).isIn(FluidTags.WATER)) return true;
        }
        return false;
    }

    // чем копаем: запасная кирка или основная
    static int digSlot() { return spareMode ? spareSlot : mainPick; }

    static int findSpare(MinecraftClient mc) {
        for (int i = 0; i < 9; i++) {
            if (i == mainPick) continue;
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isIn(ItemTags.PICKAXES) && s.isDamageable() && s.getMaxDamage() - s.getDamage() > 30) return i;
        }
        return -1;
    }
        // ===== ПАМЯТЬ ЦЕЛЕЙ И ПОИСК =====
    static boolean chunkLoaded(MinecraftClient mc, BlockPos p) {
        return mc.world.getChunkManager().getWorldChunk(p.getX() >> 4, p.getZ() >> 4) != null;
    }

    static String tgtKey(Tgt t) { return t.cart() ? "e" + t.uuid() : "b" + t.pos().asLong(); }

    // видим новые цели -> в память; исчезнувшие -> забываем; крикунов запоминаем; собираем список по близости
    static void scan(MinecraftClient mc) {
        Vec3d me = pos(mc);
        Map<UUID, Entity> live = new HashMap<>();
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof ChestMinecartEntity) || visEnts.contains(e.getUuid())) continue;
            live.put(e.getUuid(), e);
            Mem m = mem.computeIfAbsent("e" + e.getUuid(), k -> new Mem());
            m.cart = true; m.uuid = e.getUuid(); m.pos = e.getBlockPos(); m.miss = 0;
            if (m.sp == null && m.tries < 3) { m.tries++; m.sp = findSpawner(mc, m.pos, 8); }
        }
        int cx = mc.player.getBlockX() >> 4, cz = mc.player.getBlockZ() >> 4;
        for (int dx = -10; dx <= 10; dx++)
            for (int dz = -10; dz <= 10; dz++) {
                WorldChunk ch = mc.world.getChunkManager().getWorldChunk(cx + dx, cz + dz);
                if (ch == null) continue;
                for (BlockEntity be : ch.getBlockEntities().values()) {
                    if (be instanceof SculkShriekerBlockEntity) {
                        BlockPos s0 = be.getPos().toImmutable();
                        if (shriekers.add(s0)) {
                            zones.add(new Zone(s0, SHRIEK_R, true));
                            log("крикун @ " + s0.toShortString());
                            notice("Крикун: " + s0.toShortString() + ", обхожу", RED, 6000);
                            saveMem();
                        }
                        continue;
                    }
                    if (!(be instanceof ChestBlockEntity)) continue;
                    BlockPos q = be.getPos();
                    if (visBlocks.contains(q) || noSpawner.contains(q)) continue;
                    String k = "b" + q.asLong();
                    if (mem.containsKey(k)) continue;
                    BlockPos sp = findSpawner(mc, q, 5);
                    if (sp == null) { noSpawner.add(q.toImmutable()); continue; }
                    Mem m = new Mem();
                    m.pos = q.toImmutable(); m.sp = sp;
                    mem.put(k, m);
                }
            }
        // забываем то, чего уже нет (только там, где мир прогружен; вагонетку после 3 проверок подряд вплотную)
        for (Iterator<Map.Entry<String, Mem>> it = mem.entrySet().iterator(); it.hasNext(); ) {
            Mem m = it.next().getValue();
            if (!chunkLoaded(mc, m.pos)) continue;
            if (!m.cart) {
                if (!mc.world.getBlockState(m.pos).isOf(Blocks.CHEST)) it.remove();
            } else if (live.containsKey(m.uuid)) {
                m.miss = 0;
            } else if (Math.hypot(me.x - m.pos.getX(), me.z - m.pos.getZ()) < 10 && Math.abs(me.y - m.pos.getY()) < 8) {
                if (++m.miss >= 3) it.remove();
            } else m.miss = 0;
        }
        tgts.clear();
        for (Mem m : mem.values()) {
            String k = m.cart ? "e" + m.uuid : "b" + m.pos.asLong();
            if (isBanned(k) || inZone(m.pos)) continue;
            Entity e = m.cart ? live.get(m.uuid) : null;
            BlockPos p = e != null ? e.getBlockPos() : m.pos;
            Vec3d c = Vec3d.ofCenter(p);
            double d = Math.sqrt(c.squaredDistanceTo(me));
            // дальше 500, за границей 16к, в глубокой тьме или путь мимо крикуна: игнорируем
            if (d > MAX_DIST || outside(p.getX(), p.getZ()) || deepDark(mc, p) || lineRisky(me, c)) continue;
            tgts.add(new Tgt(p, e, m.sp, d, m.cart, m.uuid));
        }
        tgts.sort(Comparator.comparingDouble(Tgt::d));
    }

    // вагонетку по памяти нашли глазами: берём живой объект
    static void resolveCart(MinecraftClient mc) {
        if (!tCart || tUuid == null) return;
        if (tEnt != null && !tEnt.isRemoved()) return;
        tEnt = null;
        for (Entity e : mc.world.getEntities())
            if (e instanceof ChestMinecartEntity && e.getUuid().equals(tUuid)) {
                tEnt = e; tPos = e.getBlockPos();
                break;
            }
    }

    // увидели цель заметно ближе: идём к ней, старая остаётся в памяти
    static boolean trySwitch(MinecraftClient mc) {
        if (tick < switchCool || tgts.isEmpty() || tPos == null) return false;
        BlockPos cur = goal();
        double curD = Math.sqrt(Vec3d.ofCenter(cur).squaredDistanceTo(pos(mc)));
        if (curD < 10) return false;
        String ck = tkey();
        for (Tgt t : tgts) {
            if (tgtKey(t).equals(ck)) continue;
            if (t.d() >= curD - SWITCH_GAP) return false;
            if (waterAbove(mc, t.pos())) continue;
            say(mc, "вижу ближе (" + (int) t.d() + " м), старую запомнил: " + cur.toShortString());
            setTarget(t);
            switchCool = tick + 60;
            goTo(mc);
            beginGo(mc);
            return true;
        }
        return false;
    }

    // умное исследование: карта клеток 64x64, идём в ближайшую безопасную непосещённую
    static long cellKey(int cx, int cz) { return ((long) cx << 32) ^ (cz & 0xffffffffL); }
    static int cellOf(double v) { return Math.floorDiv((int) Math.floor(v), 64); }

    // клетка опасна: за границей 16к, рядом крикун, глубокая тьма или путь к ней идёт мимо крикуна
    static boolean cellBad(MinecraftClient mc, int cx, int cz, Vec3d me) {
        double x = cx * 64 + 32, z = cz * 64 + 32;
        if (outside(x, z)) return true;
        for (BlockPos s : shriekers)
            if (Math.hypot(s.getX() - x, s.getZ() - z) < 64) return true;
        if (deepDark(mc, new BlockPos((int) x, (int) me.y, (int) z))) return true;
        return lineRisky(me, new Vec3d(x, me.y, z));
    }

    static void explore(MinecraftClient mc) {
        Vec3d me = pos(mc);
        int cx = cellOf(me.x), cz = cellOf(me.z);
        cells.add(cellKey(cx, cz));
        if (exploreTo != null) {
            double d = Math.hypot(me.x - (exploreTo[0] * 64 + 32), me.z - (exploreTo[1] * 64 + 32));
            boolean stuck = tick - exploreAt > 200 && me.distanceTo(exploreFrom) < 3.0;
            if (d > 12 && tick - exploreAt < 3000 && !stuck) return;
            cells.add(cellKey(exploreTo[0], exploreTo[1]));
            exploreTo = null;
        }
        for (int r = 1; r <= 12 && exploreTo == null; r++) {
            double bd = Double.MAX_VALUE;
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    if (cells.contains(cellKey(cx + dx, cz + dz)) || cellBad(mc, cx + dx, cz + dz, me)) continue;
                    double d = dx * dx + dz * dz;
                    if (d < bd) { bd = d; exploreTo = new int[]{cx + dx, cz + dz}; }
                }
        }
        if (exploreTo == null) {
            cells.clear();
            BlockPos ns = nearestShrieker(me);
            if (ns != null && tick >= awayCool) { // всё вокруг опасно: уходим от ближайшего крикуна
                double vx = me.x - ns.getX(), vz = me.z - ns.getZ();
                double l = Math.max(1.0, Math.hypot(vx, vz));
                baritone(mc, "#goto " + cl(me.x + vx / l * 60) + " " + cl(me.z + vz / l * 60));
                awayCool = tick + 600;
            }
            return;
        }
        exploreAt = tick; exploreFrom = me;
        baritone(mc, "#goto " + (exploreTo[0] * 64 + 32) + " " + (exploreTo[1] * 64 + 32));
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
                    if (!air(mc, p.up()) || !air(mc, p.up(2))) continue;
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
        tEnt = be; tCart = be != null; tUuid = be != null ? be.getUuid() : null;
        tPos = be != null ? be.getBlockPos() : bp;
        return true;
    }

    // ===== СТАТИСТИКА =====
    static String fmt(long[] v) {
        return "синие " + v[0] + ", зелёные " + v[1] + ", красные " + v[2] + ", др.ключи " + v[3]
            + ", гепл " + v[4] + ", чарка " + v[5] + ", эфф. " + v[6];
    }

    static String hm(long secs) { return (secs / 3600) + " ч " + (secs / 60 % 60) + " м"; }

    static void showStats(MinecraftClient mc) {
        say(mc, "Сессия: " + fmt(cnt) + ", время " + hm(workTicks / 20));
        say(mc, "Всего: " + fmt(tot) + ", время " + hm(baseSecs + workTicks / 20));
        say(mc, "В памяти целей: " + mem.size() + ", крикунов: " + shriekers.size());
    }

    static void saveStats() {
        try {
            StringBuilder sb = new StringBuilder();
            for (long v : tot) sb.append(v).append(',');
            sb.append(baseSecs + workTicks / 20);
            Files.writeString(cfg("keyfinder_stats.txt"), sb.toString());
        } catch (Exception ignored) {}
    }

    static void loadStats() {
        try {
            String[] p = Files.readString(cfg("keyfinder_stats.txt")).trim().split(",");
            for (int i = 0; i < 7 && i < p.length; i++) tot[i] = Long.parseLong(p[i]);
            if (p.length > 7) baseSecs = Long.parseLong(p[7]);
        } catch (Exception ignored) {}
    }

    static void endSession() { baseSecs += workTicks / 20; workTicks = 0; saveStats(); }

    static void resetStats() { Arrays.fill(cnt, 0); gCount = 0; notices.clear(); }

    static void notice(String t, int c, long ms) { notices.add(new Notice(t, c, System.currentTimeMillis() + ms)); }

    static void recordLoot(MinecraftClient mc, ItemStack s, int n) {
        String name = s.getName().getString();
        int t = cardType(s), i, col;
        String msg;
        if (isEff(s)) { i = 6; msg = "КНИГУ НА ЭФФЕКТИВНОСТЬ"; col = AQUA; }
        else if (isChapple(s)) { i = 5; msg = "ЧАРКУ"; col = PURPLE; }
        else if (isGapple(s)) { i = 4; msg = "ГЕПЛ"; col = GOLD; }
        else if (t == 1) { i = 0; msg = "СИНЮЮ ключ-карту"; col = BLUE; }
        else if (t == 2) { i = 1; msg = "ЗЕЛЁНУЮ ключ-карту"; col = GREEN; }
        else if (t == 3) { i = 2; msg = "КРАСНУЮ ключ-карту"; col = RED; }
        else { i = 3; msg = name; col = AQUA; }
        cnt[i] += n; tot[i] += n;
        saveStats();
        notice("Нашёл " + msg + " x" + n, col, 10000);
        log(name + " x" + n + (tPos != null ? " @ " + tPos.toShortString() : ""));
        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0F, 1.0F));
    }

    static void updateStatus() {
        if (tick < greenUntil) { status = S_OPEN; statusColor = GREEN; return; }
        if (sneaking && (st == St.SEARCH || st == St.GO || st == St.SPAWNER)) {
            status = "Крадусь: крикун рядом"; statusColor = AQUA; return;
        }
        switch (st) {
            case SEARCH -> { status = S_SEARCH; statusColor = RED; }
            case GO, OPEN, SWAP -> { status = S_GO; statusColor = YELLOW; }
            case LOOT -> { status = S_OPEN; statusColor = GREEN; }
            case EC -> { status = "Прячу лут в /ec"; statusColor = AQUA; }
            case SPAWNER -> { status = "Ломаю спавнер ради опыта"; statusColor = YELLOW; }
            case EAT -> { status = "Ем"; statusColor = WHITE; }
            case ESC -> { status = "Игрок рядом, прячусь на /home"; statusColor = RED; }
            case LEAVE -> { status = leaveText; statusColor = RED; }
            case SHORE -> { status = "Тону, плыву к берегу"; statusColor = RED; }
            case HEAL -> { status = "Лечусь на спавне"; statusColor = AQUA; }
            case SPARE -> { status = "Меняю кирку"; statusColor = YELLOW; }
            case GRIND -> { status = "Точу печки на опыт"; statusColor = AQUA; }
        }
                        }
        // ===== КОМАНДЫ =====
    static void stopAll(MinecraftClient mc, String msg) {
        if (enabled) endSession();
        enabled = false; healing = false; grindMode = false; sneaking = false; spMine = false;
        if (mc.player != null) { baritone(mc, "#stop"); say(mc, msg); }
        releaseKeys(mc);
        saveMem();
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

    static String alias(String s) {
        s = s.toLowerCase();
        return switch (s) {
            case "toggle", "on_off", "onoff", "off_on" -> "off_on";
            case "fb", "fullbrith", "fullbright" -> "fullbright";
            default -> s;
        };
    }

    static String keyName(int code) {
        for (var e : KEYS.entrySet()) if (e.getValue() == code) return e.getKey();
        return "?" + code;
    }

    static void bindCmd(MinecraftClient mc, String[] a) {
        String sub = a.length > 1 ? a[1] : "";
        String act = a.length > 2 ? alias(a[2]) : "";
        switch (sub) {
            case "add" -> {
                if (!Arrays.asList(ACTIONS).contains(act)) { say(mc, "действия: " + String.join(", ", ACTIONS)); return; }
                if (a.length > 3) {
                    Integer k = KEYS.get(a[3].toUpperCase());
                    if (k == null) { say(mc, "нет такой клавиши, жми Tab"); return; }
                    binds.put(act, k); saveBinds();
                    say(mc, act + " = " + a[3].toUpperCase());
                } else {
                    capture = act;
                    say(mc, "жми любую клавишу для " + act + " (Esc - отмена)");
                }
            }
            case "remove" -> { binds.remove(act); saveBinds(); say(mc, "бинд убран: " + act); }
            case "list" -> {
                if (binds.isEmpty()) say(mc, "биндов нет");
                for (var e : binds.entrySet()) say(mc, e.getKey() + " = " + keyName(e.getValue()));
            }
            default -> say(mc, "bind add <действие> [клавиша] / bind remove <действие> / bind list");
        }
    }

    static void toggleFb(MinecraftClient mc) {
        fullbright = !fullbright;
        if (!fullbright) mc.player.removeStatusEffect(StatusEffects.NIGHT_VISION);
        say(mc, "фулбрайт " + (fullbright ? "ВКЛ" : "ВЫКЛ"));
    }

    static void runAction(MinecraftClient mc, String a) {
        switch (a) {
            case "off_on" -> handle(enabled ? "stop" : "start");
            case "fullbright" -> toggleFb(mc);
            case "reset" -> handle("reset");
            case "grind" -> handle("grind");
            default -> {}
        }
    }

    static void pollBinds(MinecraftClient mc) {
        long wh = mc.getWindow().getHandle();
        if (capture != null) {
            if (GLFW.glfwGetKey(wh, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) { capture = null; say(mc, "отмена"); return; }
            for (var e : KEYS.entrySet())
                if (GLFW.glfwGetKey(wh, e.getValue()) == GLFW.GLFW_PRESS) {
                    binds.put(capture, e.getValue()); saveBinds();
                    say(mc, capture + " = " + e.getKey());
                    bindDown.put(capture, true);
                    capture = null;
                    return;
                }
            return;
        }
        for (var e : binds.entrySet()) {
            boolean d = GLFW.glfwGetKey(wh, e.getValue()) == GLFW.GLFW_PRESS;
            boolean was = bindDown.getOrDefault(e.getKey(), false);
            bindDown.put(e.getKey(), d);
            if (d && !was) { runAction(mc, e.getKey()); break; }
        }
    }

    static void startGrind(MinecraftClient mc) {
        if (grindMode) { stopAll(mc, "точило ВЫКЛ"); return; }
        if (!enabled) handle("start");
        grindMode = true; gPos = null; gStep = 0; gTries = 0; gNone = 0;
        gBad.clear(); gTypes.clear();
        baritone(mc, "#stop");
        releaseKeys(mc);
        st = St.GRIND;
        say(mc, "точу печки на опыт (повтори бинд, чтобы выключить)");
    }

    static void handle(String... a) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        switch (a.length > 0 ? a[0] : "") {
            case "start" -> {
                resetStats();
                enabled = true; grindMode = false; st = St.SEARCH; wait = 0; privHit = false; escRepeat = false;
                pendingLoot = false; lootTook = false; swimTicks = 0; shoreTo = null; healing = false;
                exploreTo = null; spareMode = false; workTicks = 0; switchCool = 0; dangerCool = 0; dlCache = 0;
                sneaking = false; spMine = false;
                clearTarget(); trail.clear();
                int sel = mc.player.getInventory().getSelectedSlot();
                mainPick = -1;
                if (mc.player.getInventory().getStack(sel).isIn(ItemTags.PICKAXES)) mainPick = sel;
                else for (int i = 0; i < 9; i++)
                    if (mc.player.getInventory().getStack(i).isIn(ItemTags.PICKAXES)) { mainPick = i; break; }
                mc.options.pauseOnLostFocus = false;
                baritone(mc, "#set allowBreak true");
                baritone(mc, "#set allowPlace true");
                baritone(mc, "#set assumeWalkOnWater false");
                baritone(mc, "#set blocksToAvoid sculk_shrieker,sculk_sensor,calibrated_sculk_sensor");
                baritone(mc, "#set blocksToDisallowBreaking sculk_shrieker,sculk_sensor,calibrated_sculk_sensor");
                log("СТАРТ");
                say(mc, "ВКЛ");
            }
            case "stop" -> stopAll(mc, "ВЫКЛ");
            case "reset" -> {
                visBlocks.clear(); visEnts.clear(); banned.clear(); zones.clear(); noSpawner.clear();
                shriekers.clear(); mem.clear(); cells.clear(); exploreTo = null;
                saveMem();
                say(mc, "память очищена");
            }
            case "stats" -> showStats(mc);
            case "grind" -> startGrind(mc);
            case "friend" -> friendCmd(mc, a);
            case "bind" -> bindCmd(mc, a);
            default -> say(mc, "команды: start, stop, reset, stats, grind, friend ..., bind ...");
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
        if (spawnerPos != null) {
            st = St.SPAWNER; spPathed = false; spBroke = false; spPhase = 0; timeout = 0; spMine = false;
        } else st = St.SEARCH;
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
            if (!z.v && Math.hypot(me.getX() - z.c.getX(), me.getZ() - z.c.getZ()) <= z.r) { hit = z; break; }
        if (hit != null) hit.r = Math.min(80, hit.r + 8); else zones.add(new Zone(me, 20, false));
        if (tPos != null) banTarget(12000);
        spawnerPos = null; spMine = false;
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
        st = St.LEAVE; timeout = 0; leaveText = "Приват, ухожу";
        say(mc, "приват, ухожу");
    }

    // ===== КРИКУНЫ: СТОП И НАЗАД =====
    static void startAvoid(MinecraftClient mc) {
        Vec3d me = pos(mc);
        BlockPos here = mc.player.getBlockPos();
        BlockPos ns = nearestShrieker(me);
        if (tPos != null) banTarget(36000); // цель, к которой шли, откладываем на 30 минут
        clearTarget();
        spMine = false;
        baritone(mc, "#stop");
        releaseKeys(mc);
        // чтобы исследование не вернулось в то же место: клетки вокруг опасности считаем посещёнными
        if (exploreTo != null) { cells.add(cellKey(exploreTo[0], exploreTo[1])); exploreTo = null; }
        BlockPos c0 = ns != null ? ns : here;
        int ccx = cellOf(c0.getX()), ccz = cellOf(c0.getZ());
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) cells.add(cellKey(ccx + dx, ccz + dz));
        // назад по своему следу до безопасной точки
        leaveTo = null;
        Iterator<BlockPos> it = trail.descendingIterator();
        while (it.hasNext()) {
            BlockPos p = it.next();
            if (shriekDist(Vec3d.ofCenter(p)) > DANGER_R + 8 && !deepDark(mc, p)) { leaveTo = p; break; }
        }
        if (leaveTo == null) {
            if (ns != null) {
                double vx = me.x - ns.getX(), vz = me.z - ns.getZ();
                double l = Math.max(1.0, Math.hypot(vx, vz));
                leaveTo = here.add((int) (vx / l * 36), 0, (int) (vz / l * 36));
            } else leaveTo = here.add(0, 0, -36);
        }
        baritone(mc, "#goto " + leaveTo.getX() + " " + leaveTo.getY() + " " + leaveTo.getZ());
        st = St.LEAVE; timeout = 0; dangerCool = tick + 200; leaveText = "Опасность (крикун или город), ухожу тихо";
        log("опасность @ " + here.toShortString() + (ns != null ? ", крикун " + ns.toShortString() : ", глубокая тьма"));
        say(mc, "опасность (крикун или глубокая тьма), отхожу назад");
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

    static String arrow(MinecraftClient mc, BlockPos p) {
        double dx = p.getX() + 0.5 - mc.player.getX(), dz = p.getZ() + 0.5 - mc.player.getZ();
        double rel = MathHelper.wrapDegrees(Math.toDegrees(Math.atan2(-dx, dz)) - mc.player.getYaw());
        return ARROWS[Math.floorMod((int) Math.round(rel / 45.0), 8)];
    }

    static void renderHud(DrawContext ctx, MinecraftClient mc) {
        if (mc.player == null) return;
        var tr = mc.textRenderer;
        int sw = ctx.getScaledWindowWidth(), sh = ctx.getScaledWindowHeight();
        boolean chat = mc.currentScreen instanceof ChatScreen;

        String[] lines = {"KeyFinder", "Синие: " + cnt[0], "Зелёные: " + cnt[1], "Красные: " + cnt[2],
            "Прочие ключи: " + cnt[3], "Гепл: " + cnt[4], "Чарка: " + cnt[5], "Эффективность: " + cnt[6],
            "Точило: " + gCount};
        int[] cols = {GOLD, BLUE, GREEN, RED, WHITE, GOLD, PURPLE, AQUA, AQUA};
        int pw = 118, ph = lines.length * 11 + 6;
        boolean timerOn = enabled && st == St.ESC && escStep >= 2;

        if (chat) {
            var win = mc.getWindow();
            double mx = mc.mouse.getX() * win.getScaledWidth() / (double) win.getWidth();
            double my = mc.mouse.getY() * win.getScaledHeight() / (double) win.getHeight();
            boolean down = GLFW.glfwGetMouseButton(win.getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            if (down && !wasDown) {
                if (inBox(mx, my, hudX, hudY, pw, ph)) { dragId = 1; dragDX = (int) mx - hudX; dragDY = (int) my - hudY; }
                else if (inBox(mx, my, timerX, timerY, TW, TH)) { dragId = 2; dragDX = (int) mx - timerX; dragDY = (int) my - timerY; }
                else if (inBox(mx, my, indX, indY, IW, IH)) { dragId = 3; dragDX = (int) mx - indX; dragDY = (int) my - indY; }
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

        // индикатор ВКЛ / ВЫКЛ
        ctx.fill(indX, indY, indX + IW, indY + IH, 0xAA000000);
        ctx.drawTextWithShadow(tr, "KeyFinder: " + (enabled ? "ВКЛ" : "ВЫКЛ"), indX + 5, indY + 4, enabled ? GREEN : RED);

        if (!(enabled || chat)) return;

        ctx.fill(hudX, hudY, hudX + pw, hudY + ph, 0xAA000000);
        for (int i = 0; i < lines.length; i++)
            ctx.drawTextWithShadow(tr, lines[i], hudX + 5, hudY + 4 + i * 11, cols[i]);
        if (chat) ctx.drawTextWithShadow(tr, "тяни мышкой", hudX, hudY + ph + 2, 0xFFAAAAAA);

        // подсветка: цели до 500 блоков со стрелкой и расстоянием
        if (enabled && !tgts.isEmpty()) {
            int ty = hudY + ph + 16, n = 0;
            Vec3d me = pos(mc);
            for (Tgt t : tgts) {
                if (n++ >= 6) break;
                int d = (int) Math.sqrt(Vec3d.ofCenter(t.pos()).squaredDistanceTo(me));
                int col = d <= 20 ? GREEN : d <= 40 ? YELLOW : RED;
                String name = (t.cart() ? "вагонетка" : "сундук") + (t.cart() && t.ent() == null ? " (помню)" : "");
                ctx.drawTextWithShadow(tr, arrow(mc, t.pos()) + " " + d + "м " + name, hudX + 2, ty, col);
                ty += 11;
            }
        }

        if (timerOn || chat) {
            String tt;
            if (!timerOn) tt = "Таймер возврата";
            else if (escStep == 2) tt = "Возврат через: " + Math.max(0, (returnAt - tick) / 20) + " с";
            else tt = "Возвращаюсь...";
            ctx.fill(timerX, timerY, timerX + TW, timerY + TH, 0xAA000000);
            ctx.drawTextWithShadow(tr, tt, timerX + 5, timerY + 5, timerOn ? YELLOW : 0xFFAAAAAA);
        }
    }

    // ===== КОНФИГ =====
    static void saveHud() {
        try {
            Files.writeString(cfg("keyfinder.txt"), hudX + "," + hudY + "," + timerX + "," + timerY + "," + indX + "," + indY);
        } catch (Exception ignored) {}
    }

    static void loadHud() {
        try {
            String[] p = Files.readString(cfg("keyfinder.txt")).trim().split(",");
            hudX = Integer.parseInt(p[0]); hudY = Integer.parseInt(p[1]);
            if (p.length >= 4) { timerX = Integer.parseInt(p[2]); timerY = Integer.parseInt(p[3]); }
            if (p.length >= 6) { indX = Integer.parseInt(p[4]); indY = Integer.parseInt(p[5]); }
        } catch (Exception ignored) {}
    }

    static void saveFriends() {
        try { Files.write(cfg("keyfinder_friends.txt"), friends); } catch (Exception ignored) {}
    }

    static void loadFriends() {
        try {
            for (String l : Files.readAllLines(cfg("keyfinder_friends.txt")))
                if (!l.isBlank()) friends.add(l.trim().toLowerCase());
        } catch (Exception ignored) {}
    }

    static void saveBinds() {
        try {
            List<String> l = new ArrayList<>();
            for (var e : binds.entrySet()) l.add(e.getKey() + "=" + e.getValue());
            Files.write(cfg("keyfinder_binds.txt"), l);
        } catch (Exception ignored) {}
    }

    static void loadBinds() {
        binds.put("off_on", GLFW.GLFW_KEY_K);
        binds.put("fullbright", GLFW.GLFW_KEY_L);
        binds.put("reset", GLFW.GLFW_KEY_J);
        binds.put("grind", GLFW.GLFW_KEY_G);
        try {
            List<String> ls = Files.readAllLines(cfg("keyfinder_binds.txt"));
            binds.clear();
            for (String l : ls) {
                String[] p = l.split("=");
                if (p.length == 2 && Arrays.asList(ACTIONS).contains(p[0])) binds.put(p[0], Integer.parseInt(p[1].trim()));
            }
        } catch (Exception ignored) {}
    }

    // память целей, посещённых сундуков и крикунов: переживает перезапуск игры
    static String ps(BlockPos p) { return p.getX() + "," + p.getY() + "," + p.getZ(); }

    static BlockPos parsePos(String s) {
        String[] p = s.split(",");
        return new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
    }

    static void saveMem() {
        try {
            List<String> l = new ArrayList<>();
            for (Mem m : mem.values()) {
                String sp = m.sp == null ? "n" : ps(m.sp);
                l.add((m.cart ? "C|" + m.uuid : "B|0") + "|" + ps(m.pos) + "|" + sp);
            }
            for (BlockPos p : visBlocks) l.add("VB|" + ps(p));
            for (UUID u : visEnts) l.add("VE|" + u);
            for (BlockPos p : shriekers) l.add("S|" + ps(p));
            Files.write(cfg("keyfinder_mem.txt"), l);
        } catch (Exception ignored) {}
    }

    static void loadMem() {
        try {
            for (String line : Files.readAllLines(cfg("keyfinder_mem.txt"))) {
                String[] p = line.split("\\|");
                switch (p[0]) {
                    case "C", "B" -> {
                        Mem m = new Mem();
                        m.cart = p[0].equals("C");
                        if (m.cart) m.uuid = UUID.fromString(p[1]);
                        m.pos = parsePos(p[2]);
                        m.sp = p[3].equals("n") ? null : parsePos(p[3]);
                        mem.put(m.cart ? "e" + m.uuid : "b" + m.pos.asLong(), m);
                    }
                    case "VB" -> visBlocks.add(parsePos(p[1]));
                    case "VE" -> visEnts.add(UUID.fromString(p[1]));
                    case "S" -> {
                        BlockPos s = parsePos(p[1]);
                        shriekers.add(s);
                        zones.add(new Zone(s, SHRIEK_R, true));
                    }
                    default -> {}
                }
            }
        } catch (Exception ignored) {}
        }
        // ===== ИНИЦИАЛИЗАЦИЯ =====
    public void onInitializeClient() {
        loadHud(); loadFriends(); loadBinds(); loadStats(); loadMem();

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
                    .suggests((ctx, b) -> CommandSource.suggestMatching(new String[]{"start", "stop", "reset", "stats", "grind"}, b))
                    .executes(ctx -> { handle(StringArgumentType.getString(ctx, "action")); return 1; }))
                .then(ClientCommandManager.literal("friend")
                    .then(ClientCommandManager.literal("add")
                        .then(ClientCommandManager.argument("name", StringArgumentType.word())
                            .executes(ctx -> { handle("friend", "add", StringArgumentType.getString(ctx, "name")); return 1; })))
                    .then(ClientCommandManager.literal("remove")
                        .then(ClientCommandManager.argument("name", StringArgumentType.word())
                            .executes(ctx -> { handle("friend", "remove", StringArgumentType.getString(ctx, "name")); return 1; })))
                    .then(ClientCommandManager.literal("list")
                        .executes(ctx -> { handle("friend", "list"); return 1; })))
                .then(ClientCommandManager.literal("bind")
                    .then(ClientCommandManager.literal("add")
                        .then(ClientCommandManager.argument("act", StringArgumentType.word())
                            .suggests((ctx, b) -> CommandSource.suggestMatching(ACTIONS, b))
                            .executes(ctx -> { handle("bind", "add", StringArgumentType.getString(ctx, "act")); return 1; })
                            .then(ClientCommandManager.argument("key", StringArgumentType.word())
                                .suggests((ctx, b) -> CommandSource.suggestMatching(KEYS.keySet(), b))
                                .executes(ctx -> {
                                    handle("bind", "add", StringArgumentType.getString(ctx, "act"), StringArgumentType.getString(ctx, "key"));
                                    return 1;
                                }))))
                    .then(ClientCommandManager.literal("remove")
                        .then(ClientCommandManager.argument("act", StringArgumentType.word())
                            .suggests((ctx, b) -> CommandSource.suggestMatching(ACTIONS, b))
                            .executes(ctx -> { handle("bind", "remove", StringArgumentType.getString(ctx, "act")); return 1; })))
                    .then(ClientCommandManager.literal("list")
                        .executes(ctx -> { handle("bind", "list"); return 1; })))));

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
            if (tick % 6000 == 0) { noSpawner.clear(); saveStats(); saveMem(); }

            // вылетели с сервера больше чем на 5 секунд: выключаемся
            if (mc.player == null || mc.world == null) {
                if (enabled && ++nullTicks > 100) {
                    endSession(); enabled = false; healing = false; grindMode = false; sneaking = false;
                }
            } else nullTicks = 0;

            if (mc.player != null && mc.currentScreen == null) pollBinds(mc);
            if (mc.player != null && fullbright && tick % 40 == 0 && !mc.player.hasStatusEffect(StatusEffects.NIGHT_VISION))
                mc.player.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, 1000000, 0, false, false));

            if (!enabled || mc.player == null || mc.world == null || mc.interactionManager == null) return;
            if (!mc.player.isAlive()) { stopAll(mc, "умер, выключаюсь"); return; }
            workTicks++;
            updateStatus();
            if (mc.player.isTouchingWater()) swimTicks++; else swimTicks = 0;
            if (tick % 20 == 0 && !grindMode) scan(mc);
            if (tick % 40 == 0) {
                trail.addLast(mc.player.getBlockPos());
                if (trail.size() > 60) trail.removeFirst();
                cells.add(cellKey(cellOf(mc.player.getX()), cellOf(mc.player.getZ())));
            }

            boolean uiBusy = mc.currentScreen instanceof HandledScreen<?>;

            // Варден рядом: аварийно уходим
            if (tick % 10 == 0 && !healing) {
                for (Entity ew : mc.world.getEntities())
                    if (ew instanceof WardenEntity && ew.isAlive() && ew.distanceTo(mc.player) < 40) {
                        cmd(mc, "home 1");
                        stopAll(mc, "ВАРДЕН рядом, /home 1, выключаюсь");
                        return;
                    }
            }

            // крикуны и глубокая тьма: проверяем раньше любых пауз, каждые 2 тика
            if (tick % 2 == 0) dlCache = (grindMode || healing) ? 0 : dangerLevel(mc);
            boolean wantSneak = dlCache >= 1 && !uiBusy && st != St.EAT && st != St.ESC && st != St.HEAL;
            if (wantSneak != sneaking) { sneaking = wantSneak; mc.options.sneakKey.setPressed(sneaking); }
            else if (sneaking) mc.options.sneakKey.setPressed(true);
            if (dlCache == 2 && !uiBusy && tick >= dangerCool && !healing && !grindMode
                && (st == St.SEARCH || st == St.GO || st == St.SPAWNER || st == St.OPEN || st == St.SWAP)) {
                startAvoid(mc);
                return;
            }

            // мало здоровья: /sethome kordi, /spawn, ждём, /home kordi
            if (!healing && st != St.ESC && st != St.SHORE && mc.player.getHealth() <= MIN_HP) {
                baritone(mc, "#stop");
                releaseKeys(mc);
                if (mc.currentScreen != null) mc.player.closeHandledScreen();
                healing = true; healStep = 0; timeout = 0; wait = 0; privHit = false;
                st = St.HEAL;
                say(mc, "мало HP, иду лечиться на /spawn");
                return;
            }
            // кирка почти сломана и запасной нет
            if (tick % 20 == 0 && digSlot() >= 0) {
                ItemStack pk = mc.player.getInventory().getStack(digSlot());
                if (pk.isIn(ItemTags.PICKAXES) && pk.isDamageable() && pk.getMaxDamage() - pk.getDamage() <= 20) {
                    cmd(mc, "home 1");
                    stopAll(mc, "кирка почти сломана, /home 1, выключаюсь");
                    return;
                }
            }

            // ждём только если открыт инвентарь или контейнер; меню паузы и чат не мешают
            if (uiBusy && st != St.OPEN && st != St.LOOT && st != St.EC && st != St.GRIND) return;
            if (wait > 0) { wait--; return; }

            if (!uiBusy) {
                if (privHit && !healing && st != St.ESC && st != St.EAT && st != St.LEAVE && st != St.SHORE && st != St.GRIND) {
                    privHit = false; releaseKeys(mc); startLeave(mc); return;
                }
                if (healing && st == St.SEARCH) st = St.HEAL;
                boolean free = !healing && !grindMode && (st == St.SEARCH || st == St.GO || st == St.SPAWNER);
                if (free) {
                    // вышли за границу 16к (бартер): возвращаемся на линию
                    if (outside(mc.player.getX(), mc.player.getZ())) {
                        baritone(mc, "#stop"); releaseKeys(mc);
                        clearTarget();
                        leaveTo = new BlockPos(cl(mc.player.getX()), mc.player.getBlockY(), cl(mc.player.getZ()));
                        baritone(mc, "#goto " + leaveTo.getX() + " " + leaveTo.getZ());
                        st = St.LEAVE; timeout = 0; leaveText = "За границей 16к, возвращаюсь";
                        say(mc, "за границей " + LIM + ", возвращаюсь");
                        return;
                    }
                    if (swimTicks > 100 || (mc.player.isTouchingWater() && mc.player.getAir() < 150)) {
                        baritone(mc, "#stop"); releaseKeys(mc);
                        st = St.SHORE; shoreTo = null; timeout = 0;
                        say(mc, "в воде, плыву к берегу");
                        return;
                    }
                    if (playerNear(mc)) {
                        log("игрок рядом, ухожу на /home 1");
                        baritone(mc, "#stop"); releaseKeys(mc);
                        st = St.ESC; escStep = 0; escRepeat = false;
                        return;
                    }
                    if (mc.player.getHungerManager().getFoodLevel() < 20 && tick - lastEat > 100) {
                        baritone(mc, "#stop"); releaseKeys(mc);
                        st = St.EAT; eatStep = 0;
                        return;
                    }
                    if (mainPick >= 0 && tick >= spareFail) {
                        if (!spareMode) {
                            ItemStack mp = mc.player.getInventory().getStack(mainPick);
                            if (mp.isIn(ItemTags.PICKAXES) && mp.isDamageable() && dur(mp) < PICK_LOW) {
                                int sp = findSpare(mc);
                                if (sp >= 0) {
                                    spareSlot = sp; spareBack = false; spStep = 0;
                                    baritone(mc, "#stop"); releaseKeys(mc);
                                    st = St.SPARE;
                                    return;
                                }
                            }
                        } else {
                            ItemStack op = mc.player.getOffHandStack();
                            if (!op.isIn(ItemTags.PICKAXES) || dur(op) >= PICK_OK) {
                                spareBack = true; spStep = 0;
                                baritone(mc, "#stop"); releaseKeys(mc);
                                st = St.SPARE;
                                return;
                            }
                        }
                    }
                }
            }

            switch (st) {
                case SEARCH -> {
                    if (grindMode) { st = St.GRIND; gStep = 0; gTries = 0; return; }
                    clearTarget();
                    scan(mc);
                    if (tgts.isEmpty()) { explore(mc); wait = 30; return; }
                    setTarget(tgts.get(0));
                    exploreTo = null;
                    if (spawnerPos == null && tEnt != null) spawnerPos = findSpawner(mc, tEnt.getBlockPos(), 8);
                    if (waterAbove(mc, tPos)) {
                        banTarget(1000000);
                        say(mc, "цель под водой, пропускаю: " + tPos.toShortString());
                        clearTarget();
                        wait = 5;
                        return;
                    }
                    say(mc, (tCart ? "вагонетка: " : "сундук: ") + tPos.toShortString()
                        + (tCart && tEnt == null ? " (по памяти)" : ""));
                    goTo(mc);
                    beginGo(mc);
                }
                case GO -> {
                    if (tCart) {
                        if (tEnt != null && tEnt.isRemoved()) tEnt = null;
                        if (tEnt == null && tick % 10 == 0) resolveCart(mc);
                        if (tEnt == null) {
                            double hd = Math.hypot(mc.player.getX() - (tPos.getX() + 0.5), mc.player.getZ() - (tPos.getZ() + 0.5));
                            if (hd < 6 && ++goneTicks > 60) {
                                say(mc, "вагонетки там уже нет, забываю");
                                forget(tkey());
                                baritone(mc, "#stop");
                                clearTarget(); st = St.SEARCH; wait = 10;
                                return;
                            }
                        } else goneTicks = 0;
                    }
                    if (inReach(mc)) { baritone(mc, "#stop"); st = St.OPEN; attempts = 0; wait = 3; return; }
                    if (tick % 20 == 0) {
                        // новый крикун на пути: цель пропускаем
                        if (lineRisky(pos(mc), Vec3d.ofCenter(goal()))) {
                            giveUp(mc, "путь рядом с крикуном, пропускаю цель", 36000);
                            return;
                        }
                        if (trySwitch(mc)) return;
                    }
                    timeout++;
                    if (mc.player.isTouchingWater()) waterTicks++; else waterTicks = 0;
                    if (waterTicks > 400) { giveUp(mc, "долго в воде, меняю цель", 12000); return; }
                    if (timeout > 7200) { giveUp(mc, "не дошёл, меняю цель", 12000); return; }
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
                        if (spMine) { baritone(mc, "#stop"); spMine = false; }
                        wait = spBroke ? 40 : 5;
                        spawnerPos = null; st = St.SEARCH;
                        return;
                    }
                    timeout++;
                    boolean canClick = mc.currentScreen == null && mc.isWindowFocused();
                    if (!canClick) {
                        // окно свёрнуто или открыто меню: мышь не работает, спавнер ломает сам Баритон
                        mc.options.attackKey.setPressed(false);
                        if (!spMine) {
                            baritone(mc, "#mine spawner");
                            spMine = true; spBroke = true;
                            say(mc, "окно свёрнуто или меню: спавнер ломает Баритон");
                        }
                    } else {
                        if (spMine) { baritone(mc, "#stop"); spMine = false; spPathed = false; spPhase = 0; }
                        Vec3d eye = mc.player.getEyePos();
                        double dist = closest(new Box(spawnerPos), eye).distanceTo(eye);
                        int ds = digSlot();
                        if (dist <= 2.2) {
                            if (spPhase == 0) { // вплотную: берём другой слот
                                baritone(mc, "#stop");
                                spPrev = mc.player.getInventory().getSelectedSlot();
                                mc.player.getInventory().setSelectedSlot(((ds >= 0 ? ds : spPrev) + 1) % 9);
                                spPhase = 1; wait = 8;
                            } else if (spPhase == 1) { // возвращаем кирку
                                mc.player.getInventory().setSelectedSlot(ds >= 0 ? ds : spPrev);
                                spPhase = 2; wait = 6;
                            } else { // копаем: зажимаем левую кнопку
                                Vec3d sc = Vec3d.ofCenter(spawnerPos);
                                Direction face = Direction.getFacing(eye.x - sc.x, eye.y - sc.y, eye.z - sc.z);
                                lookAt(mc, sc);
                                spBroke = true;
                                mc.crosshairTarget = new BlockHitResult(sc, face, spawnerPos, false);
                                mc.options.attackKey.setPressed(true);
                            }
                        } else {
                            mc.options.attackKey.setPressed(false);
                            spPhase = 0;
                            if (!spPathed || tick % 100 == 0) {
                                BlockPos n = near(mc, spawnerPos, false);
                                baritone(mc, "#goto " + n.getX() + " " + n.getY() + " " + n.getZ());
                                spPathed = true;
                            }
                        }
                    }
                    if (timeout > 1800) {
                        mc.options.attackKey.setPressed(false);
                        spMine = false;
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
                                lastEat = tick; exploreTo = null; st = St.SEARCH; wait = 5;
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
                            lastEat = tick; exploreTo = null; st = St.SEARCH; wait = 5;
                        }
                        default -> { exploreTo = null; st = St.SEARCH; }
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
                        else { escRepeat = false; exploreTo = null; st = St.SEARCH; wait = 20; }
                    }
                }
                case LEAVE -> {
                    timeout++;
                    if (Math.hypot(mc.player.getX() - leaveTo.getX(), mc.player.getZ() - leaveTo.getZ()) < 4 || timeout > 900) {
                        baritone(mc, "#stop"); exploreTo = null; st = St.SEARCH; wait = 10;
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
                        default -> { healing = false; exploreTo = null; st = St.SEARCH; wait = 20; }
                    }
                }
                case SHORE -> {
                    timeout++;
                    boolean wet = mc.player.isTouchingWater();
                    mc.options.jumpKey.setPressed(wet); // всплываем
                    if (!wet && mc.player.isOnGround()) {
                        mc.options.jumpKey.setPressed(false);
                        baritone(mc, "#stop");
                        exploreTo = null; swimTicks = 0;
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
                                    case SPARE -> {
                    switch (spStep) {
                        case 0 -> { mc.player.getInventory().setSelectedSlot(mainPick); spStep = 1; wait = 5; }
                        case 1 -> { swapHands(mc); spStep = 2; wait = 10; }
                        default -> {
                            boolean has = mc.player.getOffHandStack().isIn(ItemTags.PICKAXES);
                            if (spareBack) {
                                spareMode = false;
                                mc.player.getInventory().setSelectedSlot(mainPick);
                                say(mc, "основная кирка снова в руке");
                            } else if (has) {
                                spareMode = true;
                                mc.player.getInventory().setSelectedSlot(spareSlot);
                                say(mc, "копаю запасной, основная чинится в левой руке");
                            } else {
                                spareFail = tick + 6000;
                                say(mc, "не получилось поменять кирку");
                            }
                            st = St.SEARCH; wait = 10;
                        }
                    }
                }
                case GRIND -> {
                    switch (gStep) {
                        case 0 -> { // найти точило и подойти
                            if (gPos == null || !mc.world.getBlockState(gPos).isOf(Blocks.GRINDSTONE)) {
                                gPos = null;
                                for (BlockPos q : BlockPos.iterateOutwards(mc.player.getBlockPos(), 24, 8, 24))
                                    if (mc.world.getBlockState(q).isOf(Blocks.GRINDSTONE)) { gPos = q.toImmutable(); break; }
                                if (gPos == null) { stopAll(mc, "рядом нет точильного камня (24 блока)"); return; }
                            }
                            if (reach(mc, gPos)) { baritone(mc, "#stop"); gStep = 1; gTries = 0; wait = 3; }
                            else {
                                if (gTries++ % 100 == 0) {
                                    BlockPos n = near(mc, gPos, false);
                                    baritone(mc, "#goto " + n.getX() + " " + n.getY() + " " + n.getZ());
                                }
                                if (gTries > 900) { stopAll(mc, "не дошёл до точила"); return; }
                                wait = 5;
                            }
                        }
                        case 1 -> { // открыть точило
                            if (mc.currentScreen instanceof GrindstoneScreen) {
                                gStep = 2; gSub = 0; gGuard = 0; gEmpty = 0; wait = 3;
                                return;
                            }
                            if (gTries++ > 8) { stopAll(mc, "точило не открывается"); return; }
                            useBlock(mc, gPos);
                            wait = 12;
                        }
                        case 2 -> { // по одному в точило и обратно
                            if (!(mc.currentScreen instanceof GrindstoneScreen scr)) { gStep = 1; gTries = 0; return; }
                            var h = scr.getScreenHandler();
                            int total = h.slots.size();
                            if (++gGuard > 600) { mc.player.closeHandledScreen(); gStep = 3; return; }
                            if (gSub == 0) {
                                int pick = -1;
                                for (int i = 3; i < total; i++)
                                    if (grindable(h.getSlot(i).getStack())) { pick = i; break; }
                                if (pick == -1) { mc.player.closeHandledScreen(); gStep = 3; wait = 5; return; }
                                gCur = h.getSlot(pick).getStack().getItem();
                                gTypes.add(gCur);
                                mc.interactionManager.clickSlot(h.syncId, pick, 0, SlotActionType.QUICK_MOVE, mc.player);
                                gSub = 1; gEmpty = 0; wait = 3;
                            } else {
                                ItemStack out = h.getSlot(2).getStack();
                                if (!out.isEmpty()) {
                                    gCount += out.getCount();
                                    mc.interactionManager.clickSlot(h.syncId, 2, 0, SlotActionType.QUICK_MOVE, mc.player);
                                    gSub = 0; wait = 3;
                                } else if (++gEmpty > 4) { // не принялось: возвращаем и больше не трогаем этот вид
                                    mc.interactionManager.clickSlot(h.syncId, 0, 0, SlotActionType.QUICK_MOVE, mc.player);
                                    mc.interactionManager.clickSlot(h.syncId, 1, 0, SlotActionType.QUICK_MOVE, mc.player);
                                    gBad.add(gCur);
                                    gSub = 0; wait = 3;
                                } else wait = 3;
                            }
                        }
                        case 3 -> { // смотрим вниз и выкидываем незачарованные
                            mc.player.setPitch(90.0f);
                            var ph = mc.player.playerScreenHandler;
                            int slot = -1;
                            for (int i = 9; i <= 44; i++)
                                if (droppable(ph.getSlot(i).getStack())) { slot = i; break; }
                            if (slot == -1) { gStep = 4; wait = 70; return; }
                            mc.interactionManager.clickSlot(0, slot, 1, SlotActionType.THROW, mc.player);
                            wait = 2;
                        }
                        default -> { // подобрали обратно: если опять зачарованные, точим снова
                            var ph = mc.player.playerScreenHandler;
                            boolean any = false;
                            for (int i = 9; i <= 44; i++)
                                if (grindable(ph.getSlot(i).getStack())) { any = true; break; }
                            if (any) { gNone = 0; gStep = 1; gTries = 0; }
                            else if (++gNone > 2) stopAll(mc, "печки не зачаровываются обратно, стоп");
                            else wait = 40;
                        }
                    }
                }
            }
        });
    }
                                    }
