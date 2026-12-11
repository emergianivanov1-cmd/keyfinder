package keyfinder;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.BrewingStandScreen;
import net.minecraft.client.gui.screen.ingame.CraftingScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.potion.Potions;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class Brew {
    interface Act { void run(MinecraftClient m); }
    interface Cond { boolean ok(MinecraftClient m); }
    interface Pick { boolean ok(ItemStack s); }

    static class Step {
        final Act a; final Cond c; final int d, to; final String msg;
        Step(Act a, Cond c, int d, int to, String msg) {
            this.a = a; this.c = c; this.d = d; this.to = to; this.msg = msg;
        }
    }

    record Recipe(String name, Item[] ing, String[] term) {}

    // ===== НАСТРОЙКИ =====
    static final int BUDGET = 200000;   // максимум потратить за запуск
    static final int STANDS = 3;
    static final int[] SX = {-2, 0, 2}; // x подставок относительно точки старта (z = +1)
    static final Recipe[] R = {
        new Recipe("Сила II", new Item[]{Items.NETHER_WART, Items.BLAZE_POWDER, Items.GLOWSTONE_DUST},
            new String[]{"адск", "огнен", "свет"}),
        new Recipe("Скорость II", new Item[]{Items.NETHER_WART, Items.SUGAR, Items.GLOWSTONE_DUST},
            new String[]{"адск", "сахар", "свет"}),
        new Recipe("Исцеление II", new Item[]{Items.NETHER_WART, Items.GLISTERING_MELON_SLICE, Items.GLOWSTONE_DUST},
            new String[]{"адск", "блест", "свет"}),
        new Recipe("Огнестойкость", new Item[]{Items.NETHER_WART, Items.MAGMA_CREAM},
            new String[]{"адск", "магм"})
    };
    // что писать в /market search (начало названия по-русски); если не находит, поправь тут
    static final Map<Item, String> TERM = new LinkedHashMap<>();
    static {
        TERM.put(Items.BREWING_STAND, "варочн");
        TERM.put(Items.CHEST, "сундук");
        TERM.put(Items.CRAFTING_TABLE, "верстак");
        TERM.put(Items.COBBLESTONE, "булыж");
        TERM.put(Items.WATER_BUCKET, "ведро");
        TERM.put(Items.GLASS, "стекл");
        TERM.put(Items.BLAZE_POWDER, "огнен");
    }

    // ===== СОСТОЯНИЕ =====
    static boolean on;
    static int recipe, batches = 3, key = -1, wait, curT, craftGuard, made;
    static long spent;
    static String status = "";
    static BlockPos o;
    static final ArrayDeque<Step> q = new ArrayDeque<>();
    static List<Step> buf;

    // ===== ПЛАНИРОВЩИК: шаги выполняются по очереди =====
    static void add(Step s) { if (buf != null) buf.add(s); else q.addLast(s); }
    static void act(int d, Act a) { add(new Step(a, null, d, 0, null)); }
    static void until(Cond c, int to, String msg) { add(new Step(null, c, 0, to, msg)); }

    // вставить шаги в начало очереди (для циклов и повторов)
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
        if (m.player == null || m.world == null) { stop(null, null); return; }
        if (KeyFinder.enabled) { stop(m, "Кей финдер включён, зельеварка остановлена"); return; }
        if (wait > 0) { wait--; return; }
        Step s = q.peekFirst();
        if (s == null) { finish(m); return; }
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
        on = false; q.clear(); buf = null; status = "";
        if (m != null && m.player != null) {
            KeyFinder.releaseKeys(m);
            if (m.currentScreen instanceof HandledScreen<?>) m.player.closeHandledScreen();
            KeyFinder.baritone(m, "#stop");
            if (msg != null && was) KeyFinder.say(m, "Зельеварка: " + msg);
        }
    }

    static void finish(MinecraftClient m) {
        on = false; status = "";
        KeyFinder.say(m, "Зельеварка: готово, зелий в сундуке " + made + ", потрачено " + spent);
    }

    static void toggle(MinecraftClient m) {
        if (on) stop(m, "остановлена"); else start(m);
    }

    // ===== ПРЕДМЕТЫ И ОКНА =====
    static boolean isWater(ItemStack s) {
        if (!s.isOf(Items.POTION)) return false;
        PotionContentsComponent pc = s.get(DataComponentTypes.POTION_CONTENTS);
        return pc != null && pc.potion().isPresent() && pc.potion().get().equals(Potions.WATER);
    }

    static boolean isDone(ItemStack s) { return s.isOf(Items.POTION) && !isWater(s); }

    static int count(MinecraftClient m, Item it) {
        int n = 0;
        var inv = m.player.getInventory();
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getStack(i); if (s.isOf(it)) n += s.getCount(); }
        return n;
    }

    static int countWater(MinecraftClient m) {
        int n = 0;
        var inv = m.player.getInventory();
        for (int i = 0; i < 36; i++) if (isWater(inv.getStack(i))) n++;
        return n;
    }

    // взять предмет в руку (если в рюкзаке, переложить в хотбар)
    static boolean hold(MinecraftClient m, Item it) {
        var inv = m.player.getInventory();
        for (int i = 0; i < 9; i++)
            if (inv.getStack(i).isOf(it)) { inv.setSelectedSlot(i); return true; }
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

    static int findSlot(ScreenHandler h, int from, int to, Pick p) {
        for (int i = from; i < to && i < h.slots.size(); i++)
            if (p.ok(h.getSlot(i).getStack())) return i;
        return -1;
    }

    static ScreenHandler scr(MinecraftClient m) {
        return m.currentScreen instanceof GenericContainerScreen s ? s.getScreenHandler() : null;
    }

    static ScreenHandler hs(MinecraftClient m) {
        return m.currentScreen instanceof BrewingStandScreen s ? s.getScreenHandler() : null;
    }

    static int slotByName(ScreenHandler h, String part) {
        int n = Math.max(0, h.slots.size() - 36);
        for (int i = 0; i < n; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (!s.isEmpty() && s.getName().getString().toLowerCase().contains(part)) return i;
        }
        return -1;
    }

    static boolean purchaseOpen(MinecraftClient m) {
        ScreenHandler h = scr(m);
        return h != null && slotByName(h, "больше") >= 0;
    }

    static void clickByName(MinecraftClient m, String part, SlotActionType t) {
        ScreenHandler h = scr(m);
        if (h == null) return;
        int i = slotByName(h, part);
        if (i >= 0) click(m, h, i, 0, t);
    }

    // "Итого: 899" в описании предмета
    static long parseTotal(ItemStack s) {
        LoreComponent l = s.get(DataComponentTypes.LORE);
        if (l == null) return 0;
        for (Text t : l.lines()) {
            String x = t.getString();
            if (x.contains("Итого")) {
                String d = x.replaceAll("[^0-9]", "");
                if (!d.isEmpty()) return Long.parseLong(d);
            }
        }
        return 0;
    }

    // ===== ПОКУПКА ЧЕРЕЗ /market =====
    // докупает, пока предметов не станет total; пачками до 64; считает траты
    static void buy(Item it, String term, int total, int prevHave, int fails) {
        act(0, m -> {
            int have = count(m, it);
            if (have >= total) return;
            int f = have > prevHave ? 0 : fails + 1;
            if (f > 3) { stop(m, "не получилось купить: " + it.getName().getString()); return; }
            int per = Math.min(64, total - have);
            status = "Покупаю: " + it.getName().getString() + " " + have + "/" + total;
            inject(() -> {
                act(0, mm -> KeyFinder.cmd(mm, "market search " + term));
                until(mm -> scr(mm) != null, 80, "маркет не открылся");
                act(12, mm -> { });
                searchPage(it, 0);
                until(Brew::purchaseOpen, 100, "не открылось окно покупки: " + it.getName().getString());
                int extra = per - 1;
                for (int k = 0; k < extra / 16; k++)
                    act(2, mm -> clickByName(mm, "больше", SlotActionType.QUICK_MOVE));
                for (int k = 0; k < extra % 16; k++)
                    act(2, mm -> clickByName(mm, "больше", SlotActionType.PICKUP));
                act(6, mm -> {
                    ScreenHandler h = scr(mm);
                    if (h == null) return;
                    int c = findSlot(h, 0, h.slots.size() - 36, s -> s.isOf(it));
                    if (c < 0) { stop(mm, "нет предмета в окне покупки"); return; }
                    long tot = parseTotal(h.getSlot(c).getStack());
                    if (spent + tot > BUDGET) { stop(mm, "лимит трат " + BUDGET + " исчерпан"); return; }
                    spent += tot;
                    click(mm, h, c, 0, SlotActionType.PICKUP);
                });
                act(15, mm -> mm.player.closeHandledScreen());
                buy(it, term, total, have, f);
            });
        });
    }

    // ищем предмет на странице выдачи, если нет, листаем стрелкой справа внизу
    static void searchPage(Item it, int page) {
        act(8, m -> {
            ScreenHandler h = scr(m);
            if (h == null) { stop(m, "маркет закрылся"); return; }
            int n = h.slots.size() - 36;
            for (int i = 0; i < n; i++)
                if (h.getSlot(i).getStack().isOf(it)) { click(m, h, i, 0, SlotActionType.PICKUP); return; }
            if (page >= 8) { stop(m, "не нашёл в маркете: " + it.getName().getString() + " (поправь слово поиска в TERM)"); return; }
            int nx = -1;
            for (int i = Math.max(0, n - 9); i < n; i++)
                if (h.getSlot(i).getStack().isOf(Items.ARROW)) nx = i;
            if (nx < 0) { stop(m, "не нашёл в маркете: " + it.getName().getString() + " (поправь слово поиска в TERM)"); return; }
            click(m, h, nx, 0, SlotActionType.PICKUP);
            inject(() -> searchPage(it, page + 1));
        });
}
      // ===== ПЛОЩАДКА И СТРОЙКА =====
    static BlockPos P(int dx, int dz) { return o.add(dx, 0, dz); }

    static boolean siteOk(MinecraftClient m) {
        for (int dx = -2; dx <= 5; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos p = o.add(dx, 0, dz);
                if (!m.world.getBlockState(p.down()).isSolidBlock(m.world, p.down())) return false;
                BlockState a = m.world.getBlockState(p), b = m.world.getBlockState(p.up());
                if (!(a.isAir() || a.isReplaceable()) || !(b.isAir() || b.isReplaceable())) return false;
            }
        return true;
    }

    static void st(String s) { act(0, m -> status = s); }

    static void goTo(BlockPos p) {
        act(0, m -> KeyFinder.baritone(m, "#goto " + p.getX() + " " + p.getY() + " " + p.getZ()));
        until(m -> Math.hypot(m.player.getX() - (p.getX() + 0.5), m.player.getZ() - (p.getZ() + 0.5)) < 0.9
                && Math.abs(m.player.getY() - p.getY()) < 1.5,
            600, "не дошёл до точки " + p.toShortString());
        act(5, m -> KeyFinder.baritone(m, "#stop"));
    }

    // поставить блок t сверху на землю
    static void placeAt(BlockPos t, Item it) {
        act(4, m -> {
            BlockState bs = m.world.getBlockState(t);
            if (!bs.isAir() && !bs.isReplaceable()) return;
            if (!hold(m, it)) { stop(m, "нет в инвентаре: " + it.getName().getString()); return; }
            Vec3d c = new Vec3d(t.getX() + 0.5, t.getY(), t.getZ() + 0.5);
            KeyFinder.lookAt(m, c);
            m.interactionManager.interactBlock(m.player, Hand.MAIN_HAND, new BlockHitResult(c, Direction.UP, t.down(), false));
            m.player.swingHand(Hand.MAIN_HAND);
        });
        until(m -> { BlockState b = m.world.getBlockState(t); return !b.isAir() && !b.isReplaceable(); },
            40, "не поставился блок " + t.toShortString() + " (" + it.getName().getString() + ")");
    }

    // воду ставим в середину коробки, пока западный блок ещё не стоит
    static void placeWater() {
        BlockPos c = P(4, 0);
        act(4, m -> {
            if (!hold(m, Items.WATER_BUCKET)) { stop(m, "нет ведра с водой"); return; }
            KeyFinder.lookAt(m, new Vec3d(c.getX() + 0.5, c.getY(), c.getZ() + 0.5));
            m.interactionManager.interactItem(m.player, Hand.MAIN_HAND);
        });
        until(m -> m.world.getFluidState(c).isIn(FluidTags.WATER), 40, "вода не поставилась");
    }

    // ===== КРАФТ БУТЫЛОК: 3 стекла "галочкой" -> 3 бутылки =====
    static void craft() {
        BlockPos t = P(0, -1);
        act(2, m -> KeyFinder.useBlock(m, t));
        until(m -> m.currentScreen instanceof CraftingScreen, 60, "не открылся верстак");
        act(2, m -> { craftGuard = 0; inject(Brew::craftLoop); });
    }

    static void craftLoop() {
        act(2, m -> {
            if (!(m.currentScreen instanceof CraftingScreen cs)) { stop(m, "верстак закрылся"); return; }
            if (++craftGuard > 600) { stop(m, "крафт завис"); return; }
            ScreenHandler h = cs.getScreenHandler();
            ItemStack cur = h.getCursorStack();
            if (cur.isOf(Items.GLASS) && cur.getCount() >= 3) {
                click(m, h, 1, 1, SlotActionType.PICKUP);
                click(m, h, 3, 1, SlotActionType.PICKUP);
                click(m, h, 5, 1, SlotActionType.PICKUP);
                click(m, h, 0, 0, SlotActionType.QUICK_MOVE);
                inject(Brew::craftLoop);
                return;
            }
            if (!cur.isEmpty()) {
                int back = findSlot(h, 10, 46, s -> s.isEmpty() || (s.isOf(cur.getItem()) && s.getCount() < s.getMaxCount()));
                if (back >= 0) click(m, h, back, 0, SlotActionType.PICKUP);
            }
            int g = findSlot(h, 10, 46, s -> s.isOf(Items.GLASS) && s.getCount() >= 3);
            if (g < 0) { m.player.closeHandledScreen(); return; }
            click(m, h, g, 0, SlotActionType.PICKUP);
            inject(Brew::craftLoop);
        });
    }

    // ===== НАБОР ВОДЫ =====
    static void fillStep(int n, int tries, int prev) {
        act(4, m -> {
            int have = countWater(m);
            if (have >= n) return;
            int t = have > prev ? 0 : tries + 1;
            if (t > 8) { stop(m, "не набирается вода (проверь коробку с водой)"); return; }
            if (!hold(m, Items.GLASS_BOTTLE)) { stop(m, "кончились пустые бутылки"); return; }
            KeyFinder.lookAt(m, new Vec3d(o.getX() + 4.85, o.getY() + 0.87, o.getZ() + 0.5));
            m.interactionManager.interactItem(m.player, Hand.MAIN_HAND);
            inject(() -> fillStep(n, t, have));
        });
    }

    // ===== ВАРКА =====
    static boolean putOne(MinecraftClient m, ScreenHandler h, int dst, Pick p) {
        int s = findSlot(h, 5, 41, p);
        if (s < 0) return false;
        click(m, h, s, 0, SlotActionType.PICKUP);
        click(m, h, dst, 1, SlotActionType.PICKUP);
        click(m, h, s, 0, SlotActionType.PICKUP);
        return true;
    }

    static void putPotion(MinecraftClient m, int dst) {
        ScreenHandler h = hs(m);
        if (h == null) return;
        int s = findSlot(h, 5, 41, Brew::isWater);
        if (s < 0) { stop(m, "кончилась вода в бутылках"); return; }
        click(m, h, s, 0, SlotActionType.PICKUP);
        click(m, h, dst, 0, SlotActionType.PICKUP);
    }

    // rd = 0: бутылки, топливо и первый ингредиент; дальше по шагу; последний круг: забрать зелья
    static void stand(int i, int rd, Recipe rc) {
        BlockPos sp = P(SX[i], 1);
        int rounds = rc.ing().length;
        act(2, m -> KeyFinder.useBlock(m, sp));
        until(m -> hs(m) != null, 60, "не открылась подставка №" + (i + 1));
        if (rd == 0) {
            for (int k = 0; k < 3; k++) {
                int kk = k;
                act(3, m -> putPotion(m, kk));
            }
            act(3, m -> {
                ScreenHandler h = hs(m);
                if (h != null && h.getSlot(4).getStack().isEmpty()
                    && !putOne(m, h, 4, s -> s.isOf(Items.BLAZE_POWDER)))
                    stop(m, "нет огненного порошка для топлива");
            });
        } else {
            until(m -> { ScreenHandler h = hs(m); return h != null && h.getSlot(3).getStack().isEmpty(); },
                900, "подставка №" + (i + 1) + " не доварила");
            if (rd == rounds) {
                for (int k = 0; k < 3; k++) {
                    int kk = k;
                    act(2, m -> { ScreenHandler h = hs(m); if (h != null) click(m, h, kk, 0, SlotActionType.QUICK_MOVE); });
                }
                act(3, m -> m.player.closeHandledScreen());
                return;
            }
        }
        Item ing = rc.ing()[rd];
        act(3, m -> {
            ScreenHandler h = hs(m);
            if (h != null && !putOne(m, h, 3, s -> s.isOf(ing))) stop(m, "нет в инвентаре: " + ing.getName().getString());
        });
        act(3, m -> m.player.closeHandledScreen());
    }

    // готовые зелья в сундук
    static void stash() {
        BlockPos ch = P(2, -1);
        act(2, m -> KeyFinder.useBlock(m, ch));
        until(m -> scr(m) != null, 60, "не открылся сундук для зелий");
        act(3, m -> inject(() -> {
            ScreenHandler h = scr(m);
            if (h == null) return;
            int size = h.slots.size() - 36;
            for (int i = size; i < h.slots.size(); i++)
                if (isDone(h.getSlot(i).getStack())) {
                    int ii = i;
                    act(1, mm -> {
                        ScreenHandler hh = scr(mm);
                        if (hh == null) return;
                        if (isDone(hh.getSlot(ii).getStack())) { click(mm, hh, ii, 0, SlotActionType.QUICK_MOVE); made++; }
                    });
                }
            act(3, mm -> {
                ScreenHandler hh = scr(mm);
                boolean left = false;
                if (hh != null)
                    for (int j = hh.slots.size() - 36; j < hh.slots.size(); j++)
                        if (isDone(hh.getSlot(j).getStack())) left = true;
                mm.player.closeHandledScreen();
                if (left) stop(mm, "сундук с зельями полон, забери зелья и запусти снова");
            });
        }));
    }

    static void batch(int b, Recipe r) {
        act(0, m -> { status = "Партия " + (b + 1) + "/" + batches; KeyFinder.say(m, "Зельеварка: " + status); });
        goTo(P(2, 0));
        fillStep(3 * STANDS, 0, -1);
        goTo(P(0, 0));
        int rounds = r.ing().length;
        for (int k = 0; k <= rounds; k++)
            for (int i = 0; i < STANDS; i++) stand(i, k, r);
        stash();
    }

    // ===== ЗАПУСК =====
    static void start(MinecraftClient m) {
        if (m.player == null || on) return;
        if (KeyFinder.enabled) KeyFinder.handle("stop");
        o = m.player.getBlockPos();
        if (!siteOk(m)) {
            KeyFinder.say(m, "Зельеварка: нужна ровная площадка 8x3, встань на её левый край (под ногами твёрдо, сверху свободно)");
            return;
        }
        Recipe r = R[recipe];
        for (int i = 0; i < r.ing().length; i++) TERM.put(r.ing()[i], r.term()[i]);
        int rounds = r.ing().length;
        Map<Item, Integer> need = new LinkedHashMap<>();
        need.put(Items.BREWING_STAND, STANDS);
        need.put(Items.CHEST, 1);
        need.put(Items.CRAFTING_TABLE, 1);
        need.put(Items.COBBLESTONE, 8);
        need.put(Items.WATER_BUCKET, 1);
        need.put(Items.GLASS, 3 * STANDS * batches);
        for (Item it : r.ing()) need.merge(it, STANDS * batches, Integer::sum);
        int brews = rounds * batches;
        need.merge(Items.BLAZE_POWDER, STANDS * ((brews + 19) / 20 + 1), Integer::sum); // топливо

        q.clear(); buf = null; spent = 0; made = 0; curT = 0; wait = 0; craftGuard = 0;
        on = true;

        st("Покупаю");
        for (Map.Entry<Item, Integer> e : need.entrySet())
            buy(e.getKey(), TERM.getOrDefault(e.getKey(), ""), e.getValue(), -1, 0);

        st("Строю");
        goTo(P(0, 0));
        for (int x : SX) placeAt(P(x, 1), Items.BREWING_STAND);
        placeAt(P(2, -1), Items.CHEST);
        placeAt(P(0, -1), Items.CRAFTING_TABLE);
        goTo(P(2, 0));
        int[][] ring = {{3, -1}, {3, 1}, {4, -1}, {4, 1}, {5, -1}, {5, 0}, {5, 1}};
        for (int[] c : ring) placeAt(P(c[0], c[1]), Items.COBBLESTONE);
        placeWater();
        placeAt(P(3, 0), Items.COBBLESTONE);

        st("Крафчу бутылки");
        craft();
        for (int b = 0; b < batches; b++) batch(b, r);
        KeyFinder.say(m, "Зельеварка: " + r.name() + ", партий " + batches + ". Поехали.");
    }

    // ===== НАСТРОЙКИ В ФАЙЛЕ =====
    static void save() {
        try {
            Files.writeString(KeyFinder.cfg("keyfinder_brew.txt"), key + "," + recipe + "," + batches);
        } catch (Exception ignored) {}
    }

    static void load() {
        try {
            String[] p = Files.readString(KeyFinder.cfg("keyfinder_brew.txt")).trim().split(",");
            key = Integer.parseInt(p[0]);
            recipe = Integer.parseInt(p[1]);
            batches = Integer.parseInt(p[2]);
            if (recipe < 0 || recipe >= R.length) recipe = 0;
            batches = Math.max(1, Math.min(10, batches));
        } catch (Exception ignored) {}
    }
        }
