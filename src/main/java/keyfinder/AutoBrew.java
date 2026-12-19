package keyfinder;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.potion.Potions;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.*;
import java.util.function.Supplier;

public class AutoBrew {
    interface Act { void run(MinecraftClient m); }
    interface Cond { boolean ok(MinecraftClient m); }
    interface Pick { boolean ok(ItemStack s); }

    static class Step {
        final Act a; final Cond c; final int d, to; final String msg;
        Step(Act a, Cond c, int d, int to, String msg) { this.a = a; this.c = c; this.d = d; this.to = to; this.msg = msg; }
    }

    record Rec(String name, Item[] ing, String[] term) {}

    static final Rec[] R = {
        new Rec("Сила II", new Item[]{Items.NETHER_WART, Items.BLAZE_POWDER, Items.GLOWSTONE_DUST}, new String[]{"адск", "огнен", "свет"}),
        new Rec("Скорость II", new Item[]{Items.NETHER_WART, Items.SUGAR, Items.GLOWSTONE_DUST}, new String[]{"адск", "сахар", "свет"}),
        new Rec("Огнестойкость", new Item[]{Items.NETHER_WART, Items.MAGMA_CREAM, Items.REDSTONE}, new String[]{"адск", "магм", "редст"})
    };
    static final int PRESSES = 15;
    static int key = 66; // клавиша B

    static void save() {
        try { java.nio.file.Files.writeString(KeyFinder.cfg("keyfinder_autobrew.txt"), key + "," + rec); } catch (Exception ignored) {}
    }

    static void load() {
        try {
            String[] p = java.nio.file.Files.readString(KeyFinder.cfg("keyfinder_autobrew.txt")).trim().split(",");
            key = Integer.parseInt(p[0]);
            rec = Math.max(0, Math.min(R.length - 1, Integer.parseInt(p[1])));
        } catch (Exception ignored) {}
    }

    static boolean on;
    static int rec, wait, curT, needBottles, fgLast = -1, fg, lastSlot = -1, lastCnt;
    static String status = "";
    static BlockPos start, cur, lever;
    static final BlockPos[] S = new BlockPos[6];
    static final List<BlockPos> top = new ArrayList<>(), bot = new ArrayList<>(), dump = new ArrayList<>();
    static final int[] needIng = new int[6], needFuel = new int[6];
    static final Set<Integer> skip = new HashSet<>();
    static final ArrayDeque<Step> q = new ArrayDeque<>();
    static List<Step> buf;

    // ===== ПЛАНИРОВЩИК =====
    static void add(Step s) { if (buf != null) buf.add(s); else q.addLast(s); }
    static void act(int d, Act a) { add(new Step(a, null, d, 0, null)); }
    static void until(Cond c, int to, String msg) { add(new Step(null, c, 0, to, msg)); }

    static void inject(Runnable gen) {
        List<Step> outer = buf;
        buf = new ArrayList<>();
        gen.run();
        List<Step> mine = buf;
        buf = outer;
        if (outer != null) { outer.addAll(mine); return; }
        for (int i = mine.size() - 1; i >= 0; i--) q.addFirst(mine.get(i));
    }

    static void tick(MinecraftClient m) {
        if (!on) return;
        if (m.player == null || m.world == null) { on = false; q.clear(); return; }
        if (KeyFinder.enabled) { stop(m, "включён RWCore client"); return; }
        if (wait > 0) { wait--; return; }
        Step s = q.peekFirst();
        if (s == null) { stop(m, "очередь пуста"); return; }
        if (s.a != null) {
            q.pollFirst(); curT = 0;
            try { s.a.run(m); } catch (Exception e) { stop(m, "ошибка: " + e); return; }
            wait = s.d;
        } else if (s.c.ok(m)) {
            q.pollFirst(); curT = 0;
        } else if (++curT > s.to) {
            stop(m, s.msg);
        }
    }

    static void stop(MinecraftClient m, String msg) {
        boolean was = on;
        on = false; q.clear(); buf = null;
        if (m != null && m.player != null) {
            KeyFinder.releaseKeys(m);
            if (hs(m) != null) m.player.closeHandledScreen();
            KeyFinder.baritone(m, "#stop");
            if (was && msg != null) KeyFinder.say(m, "Авто варка: " + msg);
        }
    }

    static void toggle(MinecraftClient m) {
        if (m.player == null) return;
        if (on) { stop(m, "выключена"); return; }
        if (KeyFinder.enabled) KeyFinder.handle("stop");
        start = m.player.getBlockPos();
        q.clear(); buf = null; wait = 0; curT = 0;
        on = true;
        KeyFinder.say(m, "Авто варка: " + R[rec].name() + ", старт " + start.toShortString());
        lap();
    }

    // ===== ОКНА И ПРЕДМЕТЫ =====
    static ScreenHandler hs(MinecraftClient m) { return m.currentScreen instanceof HandledScreen<?> s ? s.getScreenHandler() : null; }
    static boolean isStand(ScreenHandler h) { return h != null && h.slots.size() == 41; }
    static boolean isCont(ScreenHandler h) { return h != null && h.slots.size() >= 63; }
    static boolean isCraft(ScreenHandler h) { return h != null && h.slots.size() == 46 && h.syncId != 0; }

    static boolean isWater(ItemStack s) {
        if (!s.isOf(Items.POTION)) return false;
        PotionContentsComponent pc = s.get(DataComponentTypes.POTION_CONTENTS);
        return pc != null && pc.potion().isPresent() && pc.potion().get().equals(Potions.WATER);
    }
    static boolean isDone(ItemStack s) { return s.isOf(Items.POTION) && !isWater(s); }

    static int cnt(MinecraftClient m, Item it) {
        int n = 0;
        for (int i = 0; i < 36; i++) { ItemStack s = m.player.getInventory().getStack(i); if (s.isOf(it)) n += s.getCount(); }
        return n;
    }
    static int countWater(MinecraftClient m) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (isWater(m.player.getInventory().getStack(i))) n++;
        return n;
    }
    static boolean hasDone(MinecraftClient m) {
        for (int i = 0; i < 36; i++) if (isDone(m.player.getInventory().getStack(i))) return true;
        return false;
    }

    static boolean hold(MinecraftClient m, Item it) {
        var inv = m.player.getInventory();
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isOf(it)) { inv.setSelectedSlot(i); return true; }
        int hot = 8;
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isEmpty()) { hot = i; break; }
        for (int i = 9; i < 36; i++)
            if (inv.getStack(i).isOf(it)) {
                m.interactionManager.clickSlot(0, i, hot, SlotActionType.SWAP, m.player);
                inv.setSelectedSlot(hot);
                return true;
            }
        return false;
    }

    static void click(MinecraftClient m, ScreenHandler h, int slot, int btn, SlotActionType t) {
        m.interactionManager.clickSlot(h.syncId, slot, btn, t, m.player);
    }

    static Item ingFor(int i) { return R[rec].ing()[i / 2]; }

    // ===== ХОЖДЕНИЕ И ОТКРЫТИЕ =====
    static void goNear(Supplier<BlockPos> sp) {
        act(0, m -> {
            cur = sp.get();
            BlockPos n = KeyFinder.near(m, cur, false);
            KeyFinder.baritone(m, "#goto " + n.getX() + " " + n.getY() + " " + n.getZ());
        });
        until(m -> KeyFinder.reach(m, cur), 900, "не дошёл до цели");
        act(3, m -> KeyFinder.baritone(m, "#stop"));
    }

    static void toStart() {
        act(0, m -> KeyFinder.baritone(m, "#goto " + start.getX() + " " + start.getY() + " " + start.getZ()));
        until(m -> Math.hypot(m.player.getX() - (start.getX() + 0.5), m.player.getZ() - (start.getZ() + 0.5)) < 1.3
            && Math.abs(m.player.getY() - start.getY()) < 1.6, 900, "не вернулся на старт");
        act(3, m -> KeyFinder.baritone(m, "#stop"));
    }

    static void openBlock(Cond ready, String msg) {
        act(2, m -> KeyFinder.useBlock(m, cur));
        until(ready, 60, msg);
        act(2, m -> {});
    }

    static void closeScr() {
        act(4, m -> { if (hs(m) != null) m.player.closeHandledScreen(); });
    }

    // ===== ПОИСК СХЕМЫ =====
    static BlockPos partner(MinecraftClient m, BlockPos p) {
        BlockState bs = m.world.getBlockState(p);
        if (bs.get(ChestBlock.CHEST_TYPE) == ChestType.SINGLE) return null;
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos n = p.offset(d);
            if (m.world.getBlockState(n).isOf(Blocks.CHEST)) return n;
        }
        return null;
    }

    static boolean layout(MinecraftClient m) {
        List<BlockPos> st = new ArrayList<>();
        for (BlockPos p : BlockPos.iterateOutwards(start, 24, 14, 24))
            if (m.world.getBlockState(p).isOf(Blocks.BREWING_STAND)) st.add(p.toImmutable());
        if (st.size() < 6) { stop(m, "нашёл стоек " + st.size() + " из 6 (встань рядом с зельеваркой)"); return false; }
        st.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(start)));
        List<BlockPos> six = new ArrayList<>(st.subList(0, 6));
        six.sort((a, b) -> b.getY() != a.getY() ? Integer.compare(b.getY(), a.getY())
            : a.getX() != b.getX() ? Integer.compare(a.getX(), b.getX()) : Integer.compare(a.getZ(), b.getZ()));
        int maxY = six.get(0).getY(), minY = six.get(5).getY();
        if (maxY == minY) { stop(m, "стойки на одной высоте, не различаю ряды"); return false; }
        double sx = 0, sz = 0;
        for (BlockPos p : six) { sx += p.getX() + 0.5; sz += p.getZ() + 0.5; }
        final double cx = sx / 6, cz = sz / 6;

        top.clear(); bot.clear(); dump.clear();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos p : BlockPos.iterateOutwards(start, 30, 18, 30)) {
            if (!m.world.getBlockState(p).isOf(Blocks.CHEST)) continue;
            BlockPos q = p.toImmutable();
            if (seen.contains(q)) continue;
            seen.add(q);
            BlockPos pt = partner(m, q);
            if (pt != null) seen.add(pt);
            double dh = Math.hypot(q.getX() + 0.5 - cx, q.getZ() + 0.5 - cz);
            if (q.getY() > maxY && dh < 12) top.add(q);
            else if (q.getY() < minY && dh < 8) bot.add(q);
            else dump.add(q);
        }
        if (top.isEmpty()) { stop(m, "не нашёл верхний сундук (выше стоек)"); return false; }
        dump.sort(Comparator.comparingDouble(p -> Math.hypot(p.getX() - cx, p.getZ() - cz)));

        lever = null;
        for (BlockPos p : BlockPos.iterateOutwards(start, 32, 14, 32))
            if (m.world.getBlockState(p).isOf(Blocks.LEVER)) { lever = p.toImmutable(); break; }
        if (lever == null) { stop(m, "рядом нет рычага"); return false; }
        for (int i = 0; i < 6; i++) S[i] = six.get(i);
        KeyFinder.say(m, "Авто варка: стоек 6, верхних сундуков " + top.size() + ", нижних " + bot.size() + ", запасных " + dump.size());
        return true;
    }
        // ===== КРУГ =====
    static void lap() {
        act(0, m -> {
            status = "Проверка";
            if (!layout(m)) return;
            inject(AutoBrew::phase2);
        });
    }

    static void readStand(MinecraftClient m, int i) {
        ScreenHandler h = hs(m);
        if (!isStand(h)) return;
        ItemStack ing = h.getSlot(3).getStack(), fu = h.getSlot(4).getStack();
        if (!ing.isEmpty() && !ing.isOf(ingFor(i))) {
            click(m, h, 3, 0, SlotActionType.QUICK_MOVE);
            needIng[i] = 64;
        } else needIng[i] = 64 - ing.getCount();
        needFuel[i] = (fu.isEmpty() || fu.isOf(Items.BLAZE_POWDER)) ? 64 - fu.getCount() : 0;
    }

    static void moveLoop(boolean fromChest, Pick p, int g) {
        act(1, m -> {
            ScreenHandler h = hs(m);
            if (!isCont(h) || g > 400) return;
            int sz = h.slots.size() - 36;
            if (lastSlot >= 0 && lastSlot < h.slots.size()) {
                ItemStack ls = h.getSlot(lastSlot).getStack();
                if (!ls.isEmpty() && ls.getCount() == lastCnt) skip.add(lastSlot);
            }
            int a = fromChest ? 0 : sz, b = fromChest ? sz : h.slots.size();
            for (int i = a; i < b; i++) {
                ItemStack s = h.getSlot(i).getStack();
                if (!skip.contains(i) && p.ok(s)) {
                    lastSlot = i; lastCnt = s.getCount();
                    click(m, h, i, 0, SlotActionType.QUICK_MOVE);
                    inject(() -> moveLoop(fromChest, p, g + 1));
                    return;
                }
            }
        });
    }

    static void phase2() {
        for (int i = 0; i < 6; i++) {
            int ii = i;
            goNear(() -> S[ii]);
            openBlock(m -> isStand(hs(m)), "не открылась стойка " + (ii + 1));
            act(2, m -> readStand(m, ii));
            closeScr();
        }
        act(0, m -> needBottles = 0);
        for (int k = 0; k < top.size(); k++) {
            int kk = k;
            goNear(() -> top.get(kk));
            openBlock(m -> isCont(hs(m)), "не открылся верхний сундук");
            act(2, m -> {
                ScreenHandler h = hs(m);
                if (!isCont(h)) return;
                int sz = h.slots.size() - 36;
                for (int j = 0; j < sz; j++) if (h.getSlot(j).getStack().isEmpty()) needBottles++;
            });
            closeScr();
        }
        for (int k = 0; k < bot.size(); k++) {
            int kk = k;
            goNear(() -> bot.get(kk));
            openBlock(m -> isCont(hs(m)), "не открылся нижний сундук");
            act(0, m -> { skip.clear(); lastSlot = -1; });
            moveLoop(true, AutoBrew::isDone, 0);
            closeScr();
        }
        for (int k = 0; k < dump.size(); k++) {
            int kk = k;
            act(0, m -> {
                if (!hasDone(m)) return;
                inject(() -> {
                    goNear(() -> dump.get(kk));
                    openBlock(m2 -> isCont(hs(m2)), "не открылся сундук для зелий");
                    act(0, m2 -> { skip.clear(); lastSlot = -1; });
                    moveLoop(false, AutoBrew::isDone, 0);
                    closeScr();
                });
            });
        }
        act(0, m -> { if (hasDone(m)) KeyFinder.say(m, "Авто варка: некуда деть зелья, они остались в инвентаре"); });
        act(0, m -> inject(AutoBrew::phase3));
    }

    // ===== ПОКУПКА /market =====
    static int slotByName(ScreenHandler h, String part) {
        int n = Math.max(0, h.slots.size() - 36);
        for (int i = 0; i < n; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (!s.isEmpty() && s.getName().getString().toLowerCase().contains(part)) return i;
        }
        return -1;
    }
    static boolean buyOpen(MinecraftClient m) { ScreenHandler h = hs(m); return isCont(h) && slotByName(h, "больше") >= 0; }
    static void byName(MinecraftClient m, String part, SlotActionType t) {
        ScreenHandler h = hs(m);
        if (!isCont(h)) return;
        int i = slotByName(h, part);
        if (i >= 0) click(m, h, i, 0, t);
    }

    static void page(Item it, int pg) {
        act(8, m -> {
            ScreenHandler h = hs(m);
            if (!isCont(h)) { stop(m, "маркет закрылся"); return; }
            int n = h.slots.size() - 36;
            for (int i = 0; i < n; i++)
                if (h.getSlot(i).getStack().isOf(it)) { click(m, h, i, 0, SlotActionType.PICKUP); return; }
            int nx = -1;
            for (int i = Math.max(0, n - 9); i < n; i++) if (h.getSlot(i).getStack().isOf(Items.ARROW)) nx = i;
            if (pg >= 8 || nx < 0) { stop(m, "не нашёл в маркете: " + it.getName().getString()); return; }
            click(m, h, nx, 0, SlotActionType.PICKUP);
            inject(() -> page(it, pg + 1));
        });
    }

    static void buy(Item it, String term, int total, int prev, int fails) {
        act(0, m -> {
            int have = cnt(m, it);
            if (have >= total) return;
            int f = have > prev ? 0 : fails + 1;
            if (f > 3) { stop(m, "не купил: " + it.getName().getString()); return; }
            int per = Math.min(64, total - have);
            status = "Покупаю " + it.getName().getString() + " " + have + "/" + total;
            inject(() -> {
                act(0, m2 -> KeyFinder.cmd(m2, "market search " + term));
                until(m2 -> isCont(hs(m2)), 80, "маркет не открылся");
                act(12, m2 -> {});
                page(it, 0);
                until(AutoBrew::buyOpen, 100, "нет окна покупки: " + it.getName().getString());
                int extra = per - 1;
                for (int k = 0; k < extra / 16; k++) act(2, m2 -> byName(m2, "больше", SlotActionType.QUICK_MOVE));
                for (int k = 0; k < extra % 16; k++) act(2, m2 -> byName(m2, "больше", SlotActionType.PICKUP));
                act(6, m2 -> {
                    ScreenHandler h = hs(m2);
                    if (!isCont(h)) return;
                    int n = h.slots.size() - 36;
                    for (int i = 0; i < n; i++)
                        if (h.getSlot(i).getStack().isOf(it)) { click(m2, h, i, 0, SlotActionType.PICKUP); return; }
                });
                act(15, m2 -> { if (hs(m2) != null) m2.player.closeHandledScreen(); });
                buy(it, term, total, have, f);
            });
        });
    }

    // ===== БУТЫЛКИ: КРАФТ, ВОДА, СУНДУКИ =====
    static void craftLoop(int g) {
        act(1, m -> {
            ScreenHandler h = hs(m);
            if (!isCraft(h)) { stop(m, "верстак закрылся"); return; }
            int src = -1, total = 0;
            for (int i = 10; i < 46; i++) {
                ItemStack s = h.getSlot(i).getStack();
                if (s.isOf(Items.GLASS)) { total += s.getCount(); if (src < 0) src = i; }
            }
            if (total < 3 || g > 500) { m.player.closeHandledScreen(); return; }
            click(m, h, src, 0, SlotActionType.PICKUP);
            click(m, h, 1, 1, SlotActionType.PICKUP);
            click(m, h, 3, 1, SlotActionType.PICKUP);
            click(m, h, 5, 1, SlotActionType.PICKUP);
            click(m, h, src, 0, SlotActionType.PICKUP);
            click(m, h, 0, 0, SlotActionType.QUICK_MOVE);
            inject(() -> craftLoop(g + 1));
        });
    }

    static void craftAll() {
        act(0, m -> {
            if (cnt(m, Items.GLASS) < 3) return;
            status = "Крафчу бутылки";
            KeyFinder.cmd(m, "crafts");
            inject(() -> {
                until(m2 -> isCraft(hs(m2)), 80, "/crafts не открылся");
                act(3, m2 -> {});
                craftLoop(0);
            });
        });
    }

    static BlockPos water(MinecraftClient m) {
        Vec3d e = m.player.getEyePos();
        BlockPos b = new BlockPos((int) Math.floor(e.x), (int) Math.floor(e.y), (int) Math.floor(e.z)), best = null;
        double bd = 20.0;
        for (int dx = -4; dx <= 4; dx++)
            for (int dy = -4; dy <= 3; dy++)
                for (int dz = -4; dz <= 4; dz++) {
                    BlockPos p = b.add(dx, dy, dz);
                    var fs = m.world.getFluidState(p);
                    if (!fs.isIn(FluidTags.WATER) || !fs.isStill()) continue;
                    double d = Vec3d.ofCenter(p).squaredDistanceTo(e);
                    if (d < bd) { bd = d; best = p; }
                }
        return best;
    }

    static void fill() {
        act(3, m -> {
            int e = cnt(m, Items.GLASS_BOTTLE);
            if (e == 0) return;
            if (e == fgLast) { if (++fg > 15) { stop(m, "не набирается вода (встань рядом с водой)"); return; } }
            else { fgLast = e; fg = 0; }
            if (!hold(m, Items.GLASS_BOTTLE)) return;
            BlockPos w = water(m);
            if (w == null) { stop(m, "рядом нет воды, встань у воды и запусти заново"); return; }
            KeyFinder.lookAt(m, Vec3d.ofCenter(w));
            m.interactionManager.interactItem(m.player, Hand.MAIN_HAND);
            inject(AutoBrew::fill);
        });
    }

    static void phase3() {
        act(0, m -> {
            int have = cnt(m, Items.GLASS_BOTTLE) + countWater(m);
            int glass = (Math.max(0, needBottles - have) + 2) / 3 * 3;
            Map<Item, Integer> need = new LinkedHashMap<>();
            Map<Item, String> term = new HashMap<>();
            Rec r = R[rec];
            for (int i = 0; i < 6; i++) {
                Item it = r.ing()[i / 2];
                need.merge(it, needIng[i], Integer::sum);
                term.put(it, r.term()[i / 2]);
                need.merge(Items.BLAZE_POWDER, needFuel[i], Integer::sum);
            }
            term.putIfAbsent(Items.BLAZE_POWDER, "огнен");
            if (glass > 0) { need.merge(Items.GLASS, glass, Integer::sum); term.put(Items.GLASS, "стекл"); }
            need.entrySet().removeIf(e -> e.getValue() <= 0);
            KeyFinder.say(m, "Авто варка: покупаю " + need.size() + " видов, бутылок не хватает " + Math.max(0, needBottles - have));
            inject(() -> {
                for (var e : need.entrySet()) buy(e.getKey(), term.get(e.getKey()), e.getValue(), -1, 0);
                act(0, m2 -> inject(AutoBrew::phase3b));
            });
        });
    }

    static void phase3b() {
        toStart();
        craftAll();
        act(0, m -> { fgLast = -1; fg = 0; status = "Набираю воду"; });
        fill();
        for (int k = 0; k < top.size(); k++) {
            int kk = k;
            act(0, m -> {
                if (countWater(m) == 0) return;
                inject(() -> {
                    goNear(() -> top.get(kk));
                    openBlock(m2 -> isCont(hs(m2)), "не открылся верхний сундук");
                    act(0, m2 -> { skip.clear(); lastSlot = -1; });
                    moveLoop(false, AutoBrew::isWater, 0);
                    closeScr();
                });
            });
        }
        act(0, m -> inject(AutoBrew::phase4));
    }

    // ===== ЗАПРАВКА СТОЕК =====
    static void moveStack(MinecraftClient m, ScreenHandler h, Item it, int to) {
        for (int k = 5; k < 41; k++) {
            if (!h.getSlot(k).getStack().isOf(it)) continue;
            click(m, h, k, 0, SlotActionType.PICKUP);
            click(m, h, to, 0, SlotActionType.PICKUP);
            if (!h.getCursorStack().isEmpty()) click(m, h, k, 0, SlotActionType.PICKUP);
            return;
        }
    }

    static void phase4() {
        for (int i = 0; i < 6; i++) {
            int ii = i;
            goNear(() -> S[ii]);
            openBlock(m -> isStand(hs(m)), "не открылась стойка " + (ii + 1));
            act(3, m -> {
                ScreenHandler h = hs(m);
                if (!isStand(h)) return;
                if (needIng[ii] > 0) moveStack(m, h, ingFor(ii), 3);
                if (needFuel[ii] > 0) moveStack(m, h, Items.BLAZE_POWDER, 4);
            });
            closeScr();
        }
        act(0, m -> inject(AutoBrew::phase5));
    }

    // ===== РЫЧАГ: 15 НАЖАТИЙ =====
    static void phase5() {
        toStart();
        for (int p = 1; p <= PRESSES; p++) {
            int pp = p;
            goNear(() -> lever);
            act(2, m -> { KeyFinder.useBlock(m, lever); status = "Рычаг " + pp + "/" + PRESSES; });
            toStart();
            act(pp == PRESSES ? 600 : (pp % 2 == 1 ? 100 : 440), m -> {});
        }
        act(0, m -> inject(AutoBrew::lap));
    }
                          }
