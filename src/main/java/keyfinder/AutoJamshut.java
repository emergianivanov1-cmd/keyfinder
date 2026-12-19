package keyfinder;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoJamshut {
    static final int HUNT_TICKS = 6000; // 5 минут поиска до нового /rtp

    static boolean running, submitted;
    static int section = 1, goal, doneNow, restarts, deadT;
    static String lastKey = "";
    static Item target;
    static String blockId = "";
    static double px, pz;
    static BlockPos homePos;
    static final List<BlockPos> chests = new ArrayList<>();

    static void say(MinecraftClient m, String s) { KeyFinder.say(m, "Auto Jamshut: " + s); }

    static int need() { return goal - doneNow; }
    static int have(MinecraftClient m) { return AutoBrew.cnt(m, target); }

    static void toggle(MinecraftClient m, int sec) {
        if (m.player == null) return;
        if (running) { running = false; AutoBrew.stop(m, "выключен"); return; }
        if (AutoBrew.on) { say(m, "сначала выключи авто варку"); return; }
        if (KeyFinder.enabled) KeyFinder.handle("stop");
        section = sec; restarts = 0; deadT = 0; submitted = false; lastKey = ""; homePos = null;
        AutoBrew.q.clear(); AutoBrew.buf = null; AutoBrew.wait = 0; AutoBrew.curT = 0;
        AutoBrew.tag = "Auto Jamshut";
        AutoBrew.on = true; running = true;
        say(m, "quest " + sec);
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
                if (++restarts > 5) { running = false; AutoBrew.stop(m, "умер 5 раз, стоп"); return; }
                AutoBrew.wait = 120;
                say(m, "умер, повторяю (" + restarts + "/5)");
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

    // последнее доступное задание: до первого барьера, 9-й столбец это награды
    static int lastSlot(ScreenHandler h) {
        int sz = h.slots.size() - 36, last = -1;
        for (int i = 0; i < sz; i++) {
            if (i % 9 == 8) continue;
            ItemStack s = h.getSlot(i).getStack();
            if (s.isOf(Items.BARRIER)) break;
            if (s.isEmpty()) continue;
            String l = lore(s);
            if (l.contains("Прогресс") || l.contains("Статус")) last = i;
        }
        return last;
    }

    static Item itemByName(String n) {
        for (Item it : Registries.ITEM)
            if (new ItemStack(it).getName().getString().equalsIgnoreCase(n)) return it;
        return null;
    }
      static boolean read(MinecraftClient m) {
        ScreenHandler h = AutoBrew.hs(m);
        if (!AutoBrew.isCont(h)) { running = false; AutoBrew.stop(m, "меню квестов не открылось"); return false; }
        int s = lastSlot(h);
        if (s < 0) { running = false; AutoBrew.stop(m, "не нашёл доступное задание"); return false; }
        ItemStack t = h.getSlot(s).getStack();
        String all = t.getName().getString() + "\n" + lore(t);
        String one = all.replace('\n', ' ');
        Matcher mt = Pattern.compile("Прогресс:\\s*(\\d+)\\s*/\\s*(\\d+)").matcher(all);
        if (!mt.find()) { running = false; AutoBrew.stop(m, "не прочитал прогресс: " + one); return false; }
        doneNow = Integer.parseInt(mt.group(1));
        goal = Integer.parseInt(mt.group(2));
        String key = s + ":" + one;
        if (submitted && key.equals(lastKey)) {
            running = false; AutoBrew.stop(m, "задание не сдалось, проверь вручную: " + one); return false;
        }
        lastKey = key; submitted = false;
        if (doneNow >= goal) {
            running = false; AutoBrew.stop(m, "это задание уже выполнено: " + one); return false;
        }
        String name = null;
        String[] ln = all.split("\n");
        for (int i = 0; i < ln.length && name == null; i++)
            if (ln[i].contains("принести"))
                for (int j = i + 1; j < ln.length; j++)
                    if (!ln[j].isBlank()) { name = ln[j].trim(); break; }
        if (name == null) {
            running = false; AutoBrew.stop(m, "пока умею только «принести». Задание: " + one); return false;
        }
        target = itemByName(name);
        if (target == null) {
            running = false; AutoBrew.stop(m, "не знаю предмет: " + name); return false;
        }
        blockId = Registries.ITEM.getId(target).getPath();
        say(m, "принести " + name + ": " + doneNow + "/" + goal);
        return true;
    }

    // ===== ПЛАН =====
    static void plan() {
        AutoBrew.act(0, m -> { AutoBrew.status = "Jamshut: читаю задание"; KeyFinder.cmd(m, "quest" + section); });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "/quest" + section + " не открыл меню");
        AutoBrew.act(12, m -> {});
        AutoBrew.act(0, m -> { if (read(m)) AutoBrew.inject(AutoJamshut::work); });
    }

    static void work() {
        AutoBrew.act(3, m -> { if (AutoBrew.hs(m) != null) m.player.closeHandledScreen(); });
        AutoBrew.act(0, m -> {
            if (have(m) >= need()) AutoBrew.inject(AutoJamshut::submit);
            else AutoBrew.inject(AutoJamshut::fetch);
        });
    }

    // ===== /HOME И СУНДУКИ =====
    static void home() {
        AutoBrew.act(0, m -> {
            if (homePos != null && Math.hypot(m.player.getX() - (homePos.getX() + 0.5), m.player.getZ() - (homePos.getZ() + 0.5)) < 3) return;
            AutoBrew.inject(() -> {
                AutoBrew.act(0, m2 -> {
                    px = m2.player.getX(); pz = m2.player.getZ();
                    AutoBrew.status = "Jamshut: /home 1";
                    KeyFinder.cmd(m2, "home 1");
                });
                AutoBrew.until(m2 -> Math.hypot(m2.player.getX() - px, m2.player.getZ() - pz) > 3, 400, "/home 1 не сработал");
                AutoBrew.act(40, m2 -> homePos = m2.player.getBlockPos());
            });
        });
    }

    static void findChests(MinecraftClient m) {
        chests.clear();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos p : BlockPos.iterateOutwards(m.player.getBlockPos(), 20, 20, 20)) {
            BlockState bs = m.world.getBlockState(p);
            boolean ch = bs.isOf(Blocks.CHEST) || bs.isOf(Blocks.TRAPPED_CHEST);
            if (!ch && !bs.isOf(Blocks.BARREL)) continue;
            BlockPos q = p.toImmutable();
            if (!seen.add(q)) continue;
            if (ch) { BlockPos pt = AutoBrew.partner(m, q); if (pt != null) seen.add(pt); }
            chests.add(q);
        }
    }
      static boolean hasTag(MinecraftClient m, TagKey<Item> t) {
        for (int i = 0; i < 36; i++) if (m.player.getInventory().getStack(i).isIn(t)) return true;
        return false;
    }

    static boolean wantItem(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        return s.isOf(target) && have(m) < need();
    }

    static boolean wantTool(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        if (s.isIn(ItemTags.PICKAXES)) return !hasTag(m, ItemTags.PICKAXES);
        if (s.isIn(ItemTags.AXES)) return !hasTag(m, ItemTags.AXES);
        if (s.isIn(ItemTags.SHOVELS)) return !hasTag(m, ItemTags.SHOVELS);
        return false;
    }

    // обход сундуков: items=true берём предметы задания, false берём инструменты
    static void sweep(boolean items) {
        AutoBrew.act(0, m -> {
            findChests(m);
            List<BlockPos> list = new ArrayList<>(chests);
            say(m, "сундуков рядом: " + list.size());
            AutoBrew.inject(() -> visit(list, 0, items));
        });
    }

    static void visit(List<BlockPos> list, int i, boolean items) {
        AutoBrew.act(0, m -> {
            if (i >= list.size() || (items && have(m) >= need())) return;
            BlockPos c = list.get(i);
            AutoBrew.inject(() -> {
                AutoBrew.status = "Jamshut: сундук " + (i + 1) + "/" + list.size();
                AutoBrew.goNear(() -> c);
                AutoBrew.openBlock(m2 -> AutoBrew.isCont(AutoBrew.hs(m2)), "не открылся сундук");
                AutoBrew.act(0, m2 -> { AutoBrew.skip.clear(); AutoBrew.lastSlot = -1; });
                AutoBrew.moveLoop(true, items ? AutoJamshut::wantItem : AutoJamshut::wantTool, 0);
                AutoBrew.closeScr();
                visit(list, i + 1, items);
            });
        });
    }

    // ===== ВЗЯТЬ ИЗ СУНДУКОВ ИЛИ ДОБЫТЬ =====
    static void fetch() {
        AutoBrew.act(0, m -> AutoBrew.status = "Jamshut: иду на /home 1");
        home();
        sweep(true);
        AutoBrew.act(0, m -> {
            if (have(m) >= need()) { AutoBrew.inject(AutoJamshut::submit); return; }
            AutoBrew.inject(() -> { sweep(false); AutoBrew.act(0, m2 -> AutoBrew.inject(AutoJamshut::hunt)); });
        });
    }

    static void rtp() {
        AutoBrew.act(0, m -> {
            px = m.player.getX(); pz = m.player.getZ();
            AutoBrew.status = "Jamshut: /rtp";
            KeyFinder.cmd(m, "rtp");
        });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "/rtp не открыл меню");
        AutoBrew.act(10, m -> {
            ScreenHandler h = AutoBrew.hs(m);
            if (!AutoBrew.isCont(h)) return;
            int n = h.slots.size() - 36;
            for (int i = 0; i < n; i++)
                if (h.getSlot(i).getStack().isOf(Items.ENDER_EYE)) { AutoBrew.click(m, h, i, 0, SlotActionType.PICKUP); return; }
            running = false; AutoBrew.stop(m, "в меню /rtp нет ока эндера");
        });
        AutoBrew.until(m -> AutoBrew.hs(m) == null && Math.hypot(m.player.getX() - px, m.player.getZ() - pz) > 50,
            1800, "rtp не сработал");
        AutoBrew.act(60, m -> {});
    }

    static void hunt() {
        rtp();
        AutoBrew.act(0, m -> {
            AutoBrew.status = "Jamshut: ищу " + blockId;
            KeyFinder.baritone(m, "#mine " + blockId);
        });
        mine(HUNT_TICKS);
    }

    // каждую секунду проверка; 5 минут без результата: новый /rtp
    static void mine(int left) {
        AutoBrew.act(20, m -> {
            if (have(m) >= need()) {
                KeyFinder.baritone(m, "#stop");
                AutoBrew.inject(AutoJamshut::submit);
                return;
            }
            if (left <= 0) {
                KeyFinder.baritone(m, "#stop");
                say(m, "не нашёл за 5 минут, новый /rtp");
                AutoBrew.inject(AutoJamshut::hunt);
                return;
            }
            if (left % 1200 == 0) KeyFinder.baritone(m, "#mine " + blockId);
            AutoBrew.inject(() -> mine(left - 20));
        });
    }

    // ===== СДАЧА =====
    static void submit() {
        AutoBrew.act(0, m -> { AutoBrew.status = "Jamshut: сдаю"; KeyFinder.cmd(m, "quest" + section); });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "/quest" + section + " не открыл меню");
        AutoBrew.act(12, m -> {});
        AutoBrew.act(0, m -> {
            ScreenHandler h = AutoBrew.hs(m);
            if (!AutoBrew.isCont(h)) return;
            int s = lastSlot(h);
            if (s < 0) { running = false; AutoBrew.stop(m, "не нашёл задание для сдачи"); return; }
            AutoBrew.click(m, h, s, 0, SlotActionType.PICKUP);
            submitted = true;
        });
        AutoBrew.act(10, m -> { if (AutoBrew.hs(m) != null) m.player.closeHandledScreen(); });
        AutoBrew.act(10, m -> { restarts = 0; AutoBrew.inject(AutoJamshut::plan); });
    }
}
