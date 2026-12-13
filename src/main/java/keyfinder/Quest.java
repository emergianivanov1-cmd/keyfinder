package keyfinder;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Quest {
    static final int PER = 9;          // зелий за цикл (3 стойки по 3)
    static final int START_FREE = 28;  // свободных слотов нужно на старте
    static final int DUMP_BELOW = 14;  // меньше свободных слотов: выбрасываем зелья
    static final int[][] ND = {{0, -1}, {1, 0}, {-1, 0}, {0, 1}};

    static boolean running;
    static int section = 2, cycles, fuelEach, restarts, deadT, placed, fillLast, fillStuck, goal, doneNow, tx, tz;
    static int fdx, fdz; // сторона без стойки (выход из ямы)
    static double rx, rz;
    static BlockPos hole;
    static final BlockPos[] sp = new BlockPos[3];

    static void say(MinecraftClient m, String s) { KeyFinder.say(m, "Квест: " + s); }

    static int free(MinecraftClient m) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (m.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    static void toggle(MinecraftClient m, int sec) {
        if (m.player == null) return;
        if (running && AutoBrew.on) { AutoBrew.stop(m, "квест остановлен"); running = false; return; }
        running = false;
        if (AutoBrew.on) { say(m, "сначала выключи авто варку"); return; }
        if (KeyFinder.enabled) KeyFinder.handle("stop");
        section = sec; restarts = 0; deadT = 0;
        AutoBrew.q.clear(); AutoBrew.buf = null; AutoBrew.wait = 0; AutoBrew.curT = 0;
        AutoBrew.on = true; running = true;
        say(m, "раздел " + sec);
        plan();
    }

    // если убили: респавн и всё заново
    static void tick(MinecraftClient m) {
        if (!running) return;
        if (!AutoBrew.on) { running = false; return; }
        if (m.player != null && !m.player.isAlive()) {
            AutoBrew.wait = 9999;
            if (++deadT == 20) {
                m.player.requestRespawn();
                AutoBrew.q.clear(); AutoBrew.buf = null; AutoBrew.curT = 0;
                if (++restarts > 5) { AutoBrew.stop(m, "умер 5 раз, стоп"); return; }
                AutoBrew.wait = 120;
                say(m, "умер, повторяю с начала (" + restarts + "/5)");
                plan();
            }
        } else deadT = 0;
    }

    // ===== ЧТЕНИЕ ЗАДАНИЯ =====
    static String lore(ItemStack s) {
        LoreComponent l = s.get(DataComponentTypes.LORE);
        StringBuilder sb = new StringBuilder();
        if (l != null) for (Text t : l.lines()) sb.append(t.getString()).append('\n');
        return sb.toString();
    }

    // берёт последнее доступное задание (перед первым барьером, 9-й столбец это награды)
    static boolean read(MinecraftClient m, boolean report) {
        ScreenHandler h = AutoBrew.hs(m);
        if (!AutoBrew.isCont(h)) { AutoBrew.stop(m, "меню квестов не открылось"); return false; }
        int sz = h.slots.size() - 36, last = -1;
        for (int i = 0; i < sz; i++) {
            if (i % 9 == 8) continue;
            ItemStack s = h.getSlot(i).getStack();
            if (s.isOf(Items.BARRIER)) break;
            if (s.isEmpty()) continue;
            String l = lore(s);
            if (l.contains("Прогресс") || l.contains("Статус")) last = i;
        }
        if (last < 0) { AutoBrew.stop(m, "не нашёл доступное задание"); return false; }
        ItemStack t = h.getSlot(last).getStack();
        String all = t.getName().getString() + "\n" + lore(t);
        String low = all.toLowerCase();
        Matcher mt = Pattern.compile("Прогресс:\\s*(\\d+)\\s*/\\s*(\\d+)").matcher(all);
        if (!mt.find()) { AutoBrew.stop(m, "не прочитал прогресс: " + all.replace('\n', ' ')); return false; }
        doneNow = Integer.parseInt(mt.group(1));
        goal = Integer.parseInt(mt.group(2));
        if (report) { say(m, "прогресс " + doneNow + "/" + goal); return true; }
        if (doneNow >= goal || (low.contains("статус") && low.contains("выполнено") && !low.contains("не выполнено"))) {
            AutoBrew.stop(m, "это задание уже выполнено, забери награду и запусти снова");
            return false;
        }
        if (!(low.contains("сварить") && low.contains("стремительности"))) {
            AutoBrew.stop(m, "пока умею только «сварить зелье стремительности». Задание: " + all.replace('\n', ' '));
            return false;
        }
        int rem = goal - doneNow;
        cycles = (rem + PER - 1) / PER;
        fuelEach = (2 * cycles + 19) / 20;
        say(m, "зелье стремительности: осталось " + rem + ", циклов " + cycles);
        return true;
    }

    // ===== ПЛАН =====
    static void plan() {
        AutoBrew.act(0, m -> { AutoBrew.status = "Квест: читаю задание"; KeyFinder.cmd(m, "quest" + section); });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "команда /quest" + section + " не открыла меню");
        AutoBrew.act(12, m -> {});
        AutoBrew.act(0, m -> { if (read(m, false)) AutoBrew.inject(Quest::body); });
    }

    static void body() {
        AutoBrew.act(3, m -> { if (AutoBrew.hs(m) != null) m.player.closeHandledScreen(); });
        AutoBrew.act(0, m -> {
            int f = free(m);
            if (f < START_FREE) AutoBrew.stop(m, "освободи инвентарь: свободно " + f + " слотов, нужно " + START_FREE);
        });
        spot(0);
        AutoBrew.act(0, m -> AutoBrew.status = "Квест: копаю яму");
        dig();
        AutoBrew.act(0, m -> AutoBrew.status = "Квест: покупаю");
        buyAll();
        build();
        AutoBrew.craftAll();
        AutoBrew.act(0, m -> { AutoBrew.status = "Квест: набираю воду"; fillLast = -1; fillStuck = 0; });
        for (int c = 0; c < cycles; c++) cycle(c);
        finish();
    }

    // ===== /RTP, ЯМА =====
    static void rtp() {
        AutoBrew.act(0, m -> {
            rx = m.player.getX(); rz = m.player.getZ();
            AutoBrew.status = "Квест: /rtp";
            KeyFinder.cmd(m, "rtp");
        });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "/rtp не открыл меню");
        AutoBrew.act(10, m -> {
            ScreenHandler h = AutoBrew.hs(m);
            if (!AutoBrew.isCont(h)) return;
            int n = h.slots.size() - 36;
            for (int i = 0; i < n; i++)
                if (h.getSlot(i).getStack().isOf(Items.ENDER_EYE)) { AutoBrew.click(m, h, i, 0, SlotActionType.PICKUP); return; }
            AutoBrew.stop(m, "в меню /rtp нет ока эндера");
        });
        AutoBrew.until(m -> AutoBrew.hs(m) == null && Math.hypot(m.player.getX() - rx, m.player.getZ() - rz) > 50,
            1800, "rtp не сработал");
        AutoBrew.act(60, m -> {});
    }

    static void spot(int tries) {
        rtp();
        AutoBrew.act(0, m -> {
            BlockPos h0 = m.player.getBlockPos().down();
            BlockState b = m.world.getBlockState(h0), bb = m.world.getBlockState(h0.down());
            int ok = 0;
            for (int[] d : ND) {
                BlockPos g = h0.add(d[0], 0, d[1]);
                if (m.world.getBlockState(g).isSolidBlock(m.world, g) && m.world.getBlockState(g.up()).isAir()) ok++;
            }
            boolean good = m.player.isOnGround() && !m.player.isTouchingWater()
                && b.isSolidBlock(m.world, h0) && b.getHardness(m.world, h0) >= 0
                && bb.isSolidBlock(m.world, h0.down()) && m.world.getFluidState(h0.down()).isEmpty()
                && m.world.getFluidState(h0).isEmpty() && ok >= 3;
            if (good) { hole = h0; return; }
            if (tries >= 4) { AutoBrew.stop(m, "не нашёл ровное место за 5 /rtp"); return; }
            say(m, "плохое место, ещё /rtp");
            AutoBrew.inject(() -> spot(tries + 1));
        });
    }

    static void dig() {
        AutoBrew.act(3, m -> {
            for (int i = 0; i < 9; i++)
                if (m.player.getInventory().getStack(i).isIn(ItemTags.PICKAXES)) { m.player.getInventory().setSelectedSlot(i); break; }
        });
        AutoBrew.until(m -> {
            if (m.world.getBlockState(hole).isAir()) return true;
            KeyFinder.lookAt(m, Vec3d.ofCenter(hole));
            m.interactionManager.updateBlockBreakingProgress(hole, Direction.UP);
            m.player.swingHand(Hand.MAIN_HAND);
            return false;
        }, 600, "не получилось выкопать яму");
        AutoBrew.until(m -> m.player.getY() < hole.getY() + 0.6, 60, "не упал в яму");
        AutoBrew.act(10, m -> {});
  }
      // ===== ПОКУПКА =====
    static void buyAll() {
        int c = cycles;
        AutoBrew.buy(Items.BREWING_STAND, "варочн", 3, -1, 0);
        AutoBrew.buy(Items.WATER_BUCKET, "ведро", 1, -1, 0);
        AutoBrew.buy(Items.NETHER_WART, "адск", 3 * c, -1, 0);
        AutoBrew.buy(Items.SUGAR, "сахар", 3 * c, -1, 0);
        AutoBrew.buy(Items.BLAZE_POWDER, "огнен", 3 * fuelEach, -1, 0);
        AutoBrew.buy(Items.GLASS, "стекл", PER * c, -1, 0);
    }

    // ===== СТОЙКИ И ВОДА =====
    static void place(int k) {
        AutoBrew.act(2, m -> {
            if (placed >= 3) return;
            BlockPos g = hole.add(ND[k][0], 0, ND[k][1]), t = g.up();
            if (!m.world.getBlockState(g).isSolidBlock(m.world, g) || !m.world.getBlockState(t).isAir()) return;
            if (!AutoBrew.hold(m, Items.BREWING_STAND)) { AutoBrew.stop(m, "нет варочных стоек"); return; }
            Vec3d hit = new Vec3d(g.getX() + 0.5, g.getY() + 1.0, g.getZ() + 0.5);
            KeyFinder.lookAt(m, hit);
            m.interactionManager.interactBlock(m.player, Hand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, g, false));
            m.player.swingHand(Hand.MAIN_HAND);
        });
        AutoBrew.act(8, m -> {
            if (placed >= 3) return;
            BlockPos t = hole.add(ND[k][0], 1, ND[k][1]);
            if (m.world.getBlockState(t).isOf(Blocks.BREWING_STAND)) sp[placed++] = t;
        });
    }

    static void build() {
        AutoBrew.act(0, m -> { AutoBrew.status = "Квест: ставлю стойки"; placed = 0; });
        for (int k = 0; k < 4; k++) place(k);
        AutoBrew.act(0, m -> {
            if (placed < 3) { AutoBrew.stop(m, "не смог поставить 3 стойки вокруг ямы"); return; }
            for (int k = 0; k < 4; k++) {
                BlockPos t = hole.add(ND[k][0], 1, ND[k][1]);
                if (!m.world.getBlockState(t).isOf(Blocks.BREWING_STAND)) { fdx = ND[k][0]; fdz = ND[k][1]; }
            }
        });
        AutoBrew.act(3, m -> {
            if (!AutoBrew.hold(m, Items.WATER_BUCKET)) { AutoBrew.stop(m, "нет ведра с водой"); return; }
            m.player.setPitch(90.0f);
        });
        AutoBrew.act(4, m -> m.interactionManager.interactItem(m.player, Hand.MAIN_HAND));
        AutoBrew.until(m -> m.world.getFluidState(hole).isIn(FluidTags.WATER), 60, "вода не поставилась в яму");
    }

    // набрать n бутылок с водой
    static void fill(int n) {
        AutoBrew.act(2, m -> {
            int w = AutoBrew.countWater(m);
            if (w >= n) { fillLast = -1; return; }
            if (w == fillLast) { if (++fillStuck > 25) { AutoBrew.stop(m, "не набирается вода"); return; } }
            else { fillLast = w; fillStuck = 0; }
            if (!AutoBrew.hold(m, Items.GLASS_BOTTLE)) { AutoBrew.stop(m, "кончились пустые бутылки"); return; }
            BlockPos wp = AutoBrew.water(m);
            if (wp == null) { AutoBrew.stop(m, "рядом нет воды"); return; }
            KeyFinder.lookAt(m, Vec3d.ofCenter(wp));
            m.interactionManager.interactItem(m.player, Hand.MAIN_HAND);
            AutoBrew.inject(() -> fill(n));
        });
    }

    // ===== РАБОТА СО СТОЙКОЙ =====
    static void putOne(MinecraftClient m, Item it, int dst) {
        ScreenHandler h = AutoBrew.hs(m);
        if (!AutoBrew.isStand(h)) return;
        for (int s = 5; s < 41; s++) {
            if (!h.getSlot(s).getStack().isOf(it)) continue;
            AutoBrew.click(m, h, s, 0, SlotActionType.PICKUP);
            AutoBrew.click(m, h, dst, 1, SlotActionType.PICKUP);
            AutoBrew.click(m, h, s, 0, SlotActionType.PICKUP);
            return;
        }
        AutoBrew.stop(m, "нет в инвентаре: " + it.getName().getString());
    }

    static void load(MinecraftClient m) {
        ScreenHandler h = AutoBrew.hs(m);
        if (!AutoBrew.isStand(h)) return;
        for (int k = 0; k < 3; k++) {
            int src = -1;
            for (int s = 5; s < 41; s++)
                if (AutoBrew.isWater(h.getSlot(s).getStack())) { src = s; break; }
            if (src < 0) { AutoBrew.stop(m, "нет бутылок с водой"); return; }
            AutoBrew.click(m, h, src, 0, SlotActionType.QUICK_MOVE);
        }
        putOne(m, Items.NETHER_WART, 3);
        if (h.getSlot(4).getStack().isEmpty()) putOne(m, Items.BLAZE_POWDER, 4);
    }

    static void take(MinecraftClient m) {
        ScreenHandler h = AutoBrew.hs(m);
        if (!AutoBrew.isStand(h)) return;
        for (int k = 0; k < 3; k++)
            if (!h.getSlot(k).getStack().isEmpty()) AutoBrew.click(m, h, k, 0, SlotActionType.QUICK_MOVE);
    }

    // открыть стойку; waitDone: ждать, пока ингредиент израсходуется (варка закончилась)
    static void open(int i, boolean waitDone, AutoBrew.Act body) {
        AutoBrew.act(2, m -> KeyFinder.useBlock(m, sp[i]));
        AutoBrew.until(m -> AutoBrew.isStand(AutoBrew.hs(m)), 60, "не открылась стойка " + (i + 1));
        if (waitDone)
            AutoBrew.until(m -> {
                ScreenHandler h = AutoBrew.hs(m);
                return h != null && AutoBrew.isStand(h) && h.getSlot(3).getStack().isEmpty();
            }, 900, "стойка " + (i + 1) + " не доварила (нет топлива?)");
        AutoBrew.act(3, body);
        AutoBrew.act(4, m -> { if (AutoBrew.hs(m) != null) m.player.closeHandledScreen(); });
    }

    // один цикл: вода, нарост, сахар, забрать 9 зелий
    static void cycle(int c) {
        AutoBrew.act(0, m -> AutoBrew.status = "Квест: цикл " + (c + 1) + "/" + cycles);
        fill(PER);
        for (int i = 0; i < 3; i++) open(i, false, Quest::load);
        for (int i = 0; i < 3; i++) open(i, true, m -> putOne(m, Items.SUGAR, 3));
        for (int i = 0; i < 3; i++) open(i, true, Quest::take);
        AutoBrew.act(0, m -> { if (free(m) < DUMP_BELOW) AutoBrew.inject(Quest::dump); });
    }

    // ===== ВЫБРОС ЗЕЛИЙ =====
    static void throwAll() {
        AutoBrew.act(2, m -> {
            var ph = m.player.playerScreenHandler;
            for (int i = 9; i <= 44; i++)
                if (AutoBrew.isDone(ph.getSlot(i).getStack())) {
                    m.interactionManager.clickSlot(0, i, 1, SlotActionType.THROW, m.player);
                    AutoBrew.inject(Quest::throwAll);
                    return;
                }
        });
    }

    static void dump() {
        AutoBrew.act(0, m -> {
            AutoBrew.status = "Квест: выбрасываю зелья";
            tx = (int) Math.floor(hole.getX() + 0.5 + fdx * 5);
            tz = (int) Math.floor(hole.getZ() + 0.5 + fdz * 5);
            KeyFinder.baritone(m, "#goto " + tx + " " + tz);
        });
        AutoBrew.until(m -> Math.hypot(m.player.getX() - (tx + 0.5), m.player.getZ() - (tz + 0.5)) < 2.0,
            900, "не дошёл, чтобы выбросить зелья");
        AutoBrew.act(3, m -> {
            KeyFinder.baritone(m, "#stop");
            m.player.setYaw((float) (Math.toDegrees(Math.atan2(fdz, fdx)) - 90.0));
            m.player.setPitch(-45.0f);
        });
        AutoBrew.act(4, m -> {});
        throwAll();
        AutoBrew.act(0, m -> KeyFinder.baritone(m, "#goto " + hole.getX() + " " + hole.getY() + " " + hole.getZ()));
        AutoBrew.until(m -> Math.hypot(m.player.getX() - (hole.getX() + 0.5), m.player.getZ() - (hole.getZ() + 0.5)) < 0.9
            && Math.abs(m.player.getY() - hole.getY()) < 1.6, 900, "не вернулся в яму");
        AutoBrew.act(5, m -> KeyFinder.baritone(m, "#stop"));
    }

    // ===== КОНЕЦ =====
    static void finish() {
        AutoBrew.act(0, m -> { AutoBrew.status = "Квест: проверяю прогресс"; KeyFinder.cmd(m, "quest" + section); });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "меню квестов не открылось");
        AutoBrew.act(12, m -> {
            if (read(m, true) && doneNow >= goal) say(m, "задание выполнено, забери награду");
        });
        AutoBrew.act(5, m -> { running = false; AutoBrew.stop(m, null); });
    }
                                  }
