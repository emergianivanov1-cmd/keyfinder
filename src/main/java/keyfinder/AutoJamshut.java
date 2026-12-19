package keyfinder;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.screen.CraftingScreenHandler;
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
    static final int HUNT_TICKS = 6000;
    static final int MAX_TOOL_STASH = 2;

    static boolean running, submitted, mineMode, craftMode, eating;
    static int section = 1, goal, doneNow, restarts, deadT, restoreSlot = -1;
    static String lastKey = "";
    static Item target;
    static Item craftIngredient;
    static String blockId = "";
    static double px, pz;
    static BlockPos homePos;
    static final List<BlockPos> chests = new ArrayList<>();

    static void say(MinecraftClient m, String s) { KeyFinder.say(m, "Auto Jamshut: " + s); }

    static int need() { return Math.max(0, goal - doneNow); }
    static int have(MinecraftClient m) { return AutoBrew.cnt(m, target); }

    static void toggle(MinecraftClient m, int sec) {
        if (m.player == null) return;
        if (running) {
            running = false; eating = false; mineMode = false; craftMode = false;
            KeyFinder.baritone(m, "#stop");
            AutoBrew.stop(m, "выключен");
            return;
        }
        if (AutoBrew.on) { say(m, "сначала выключи авто варку"); return; }
        if (KeyFinder.enabled) KeyFinder.handle("stop");
        section = sec; restarts = 0; deadT = 0; submitted = false;
        mineMode = false; craftMode = false; eating = false;
        craftIngredient = null; lastKey = ""; homePos = null; restoreSlot = -1;
        AutoBrew.q.clear(); AutoBrew.buf = null; AutoBrew.wait = 0; AutoBrew.curT = 0;
        AutoBrew.on = true; running = true;
        say(m, "quest " + sec);
        plan();
    }

    static void tick(MinecraftClient m) {
        if (!running) return;
        if (!AutoBrew.on) { running = false; return; }
        if (m.player == null) return;

        if (!m.player.isAlive()) {
            AutoBrew.wait = 9999;
            if (++deadT == 20) {
                m.player.requestRespawn();
                AutoBrew.q.clear(); AutoBrew.buf = null; AutoBrew.curT = 0;
                if (++restarts > 5) { running = false; AutoBrew.stop(m, "умер 5 раз, стоп"); return; }
                AutoBrew.wait = 120;
                say(m, "умер, повторяю (" + restarts + "/5)");
                plan();
            }
            return;
        }
        deadT = 0;

        if (!eating && m.player.getHungerManager().getFoodLevel() <= 14) {
            int foodSlot = findFoodSlot(m);
            if (foodSlot >= 0) {
                eating = true;
                restoreSlot = m.player.getInventory().getSelectedSlot();
                m.player.getInventory().setSelectedSlot(foodSlot);
                m.options.useKey.setPressed(true);
            }
        }
        if (eating) {
            if (m.player.getHungerManager().getFoodLevel() >= 20 || findFoodSlot(m) < 0) {
                m.options.useKey.setPressed(false);
                if (restoreSlot >= 0) m.player.getInventory().setSelectedSlot(restoreSlot);
                restoreSlot = -1;
                eating = false;
            }
        }
    }

    static int findFoodSlot(MinecraftClient m) {
        for (int i = 0; i < 9; i++) {
            ItemStack s = m.player.getInventory().getStack(i);
            if (!s.isEmpty() && s.get(DataComponentTypes.FOOD) != null) return i;
        }
        return -1;
    }

    static String lore(ItemStack s) {
        LoreComponent l = s.get(DataComponentTypes.LORE);
        StringBuilder sb = new StringBuilder();
        if (l != null) for (Text t : l.lines()) sb.append(t.getString()).append('\n');
        return sb.toString();
    }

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

    static Item itemByName(String n) { return JamshutItems.find(n); }

    static TagKey<Item> toolForBlock() {
        if (target == null) return ItemTags.PICKAXES;
        ItemStack st = new ItemStack(target);
        if (st.isIn(ItemTags.LOGS) || st.isIn(ItemTags.PLANKS)) return ItemTags.AXES;
        if (target == Items.DIRT || target == Items.SAND || target == Items.GRAVEL || target == Items.CLAY) {
            return ItemTags.SHOVELS;
        }
        return ItemTags.PICKAXES;
    }

    static boolean hasUsableTool(MinecraftClient m, TagKey<Item> tag) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = m.player.getInventory().getStack(i);
            if (!s.isIn(tag)) continue;
            if (!s.isDamageable() || s.getMaxDamage() - s.getDamage() > 2) return true;
        }
        return false;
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
            mineMode = false; craftMode = false;
            AutoBrew.inject(AutoJamshut::returnStashAndSubmit);
            return false;
        }

        String name = null;
        boolean breakQuest = false, craftQuest = false;
        String[] ln = all.split("\n");
        for (int i = 0; i < ln.length && name == null; i++) {
            boolean isBring = ln[i].contains("принести");
            boolean isBreak = ln[i].contains("сломать");
            boolean isCraft = ln[i].contains("скрафтить");
            if (isBring || isBreak || isCraft) {
                breakQuest = isBreak;
                craftQuest = isCraft;
                for (int j = i + 1; j < ln.length; j++) {
                    if (!ln[j].isBlank()) { name = ln[j].trim(); break; }
                }
            }
        }
        if (name == null) {
            running = false; AutoBrew.stop(m, "неизвестный тип задания: " + one); return false;
        }
        target = itemByName(name);
        if (target == null) {
            running = false; AutoBrew.stop(m, "нет в словаре: " + name + " (кинь мне, добавлю)"); return false;
        }
        mineMode = breakQuest;
        craftMode = craftQuest;
        blockId = JamshutItems.blockIdFor(target);

        if (craftMode) {
            List<Item> ings = JamshutItems.ingredientsFor(m, target);
            craftIngredient = ings.isEmpty() ? target : ings.get(0);
        } else {
            craftIngredient = null;
        }

        String kind = craftMode ? "скрафтить " : (mineMode ? "сломать " : "принести ");
        say(m, kind + name + ": " + doneNow + "/" + goal);
        return true;
    }

    static void plan() {
        AutoBrew.act(0, m -> { AutoBrew.status = "Jamshut: читаю задание"; KeyFinder.cmd(m, "quest" + section); });
        AutoBrew.until(m -> AutoBrew.isCont(AutoBrew.hs(m)), 100, "/quest" + section + " не открыл меню");
        AutoBrew.act(12, m -> {});
        AutoBrew.act(0, m -> { if (read(m)) AutoBrew.inject(AutoJamshut::work); });
    }

    static void work() {
        AutoBrew.act(3, m -> { if (AutoBrew.hs(m) != null) m.player.closeHandledScreen(); });
        AutoBrew.act(0, m -> {
            if (craftMode) AutoBrew.inject(AutoJamshut::fetchForCraft);
            else if (!mineMode && have(m) >= need()) AutoBrew.inject(AutoJamshut::returnStashAndSubmit);
            else AutoBrew.inject(AutoJamshut::fetch);
        });
    }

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

    static int countTag(MinecraftClient m, TagKey<Item> t) {
        int c = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = m.player.getInventory().getStack(i);
            if (s.isIn(t) && (!s.isDamageable() || s.getMaxDamage() - s.getDamage() > 2)) c++;
        }
        return c;
    }

    static int countFood(MinecraftClient m) {
        int c = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = m.player.getInventory().getStack(i);
            if (!s.isEmpty() && s.get(DataComponentTypes.FOOD) != null) c += s.getCount();
        }
        return c;
    }

    static boolean wantItem(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        return s.isOf(target) && have(m) < need();
    }

    static boolean wantCraftIng(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        if (craftIngredient == null) return false;
        return s.isOf(craftIngredient) && AutoBrew.cnt(m, craftIngredient) < Math.max(16, need() * 3);
    }

    static boolean wantCobble(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        return s.isOf(Items.COBBLESTONE) && AutoBrew.cnt(m, Items.COBBLESTONE) < 9;
    }

    static boolean wantTool(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        TagKey<Item> needed = toolForBlock();
        if (s.isIn(needed) && (!s.isDamageable() || s.getMaxDamage() - s.getDamage() > 2)) {
            return countTag(m, needed) < MAX_TOOL_STASH;
        }
        return false;
    }

    static boolean wantFood(ItemStack s) {
        MinecraftClient m = MinecraftClient.getInstance();
        return !s.isEmpty() && s.get(DataComponentTypes.FOOD) != null && countFood(m) < 16;
    }

    static boolean depositItem(ItemStack s) {
        if (s.isEmpty()) return false;
        if (s.get(DataComponentTypes.FOOD) != null) return false;
        return s.isOf(target)
            || (craftIngredient != null && s.isOf(craftIngredient))
            || s.isOf(Items.COBBLESTONE)
            || s.isIn(ItemTags.PICKAXES)
            || s.isIn(ItemTags.AXES)
            || s.isIn(ItemTags.SHOVELS);
    }

    static void sweep(int mode) { // 0=items, 1=tool, 2=food, 3=craftIng, 4=cobble, 5=deposit
        AutoBrew.act(0, m -> {
            findChests(m);
            List<BlockPos> list = new ArrayList<>(chests);
            say(m, "сундуков рядом: " + list.size());
            AutoBrew.inject(() -> visit(list, 0, mode));
        });
    }

    static void visit(List<BlockPos> list, int i, int mode) {
        AutoBrew.act(0, m -> {
            if (i >= list.size()) return;
            if (mode == 0 && have(m) >= need()) return;
            if (mode == 1 && countTag(m, toolForBlock()) >= MAX_TOOL_STASH) return;
            if (mode == 2 && countFood(m) >= 16) return;
            if (mode == 3 && craftIngredient != null && AutoBrew.cnt(m, craftIngredient) >= Math.max(16, need() * 3)) return;
            if (mode == 4 && AutoBrew.cnt(m, Items.COBBLESTONE) >= 9) return;
            BlockPos c = list.get(i);
            AutoBrew.inject(() -> {
                AutoBrew.status = "Jamshut: сундук " + (i + 1) + "/" + list.size();
                AutoBrew.goNear(() -> c);
                AutoBrew.openBlock(m2 -> AutoBrew.isCont(AutoBrew.hs(m2)), "не открылся сундук");
                AutoBrew.act(0, m2 -> { AutoBrew.skip.clear(); AutoBrew.lastSlot = -1; });
                if (mode == 5) {
                    AutoBrew.moveLoop(false, AutoJamshut::depositItem, 0);
                } else {
                    var pred = mode == 0 ? (java.util.function.Predicate<ItemStack>) AutoJamshut::wantItem
                        : mode == 1 ? AutoJamshut::wantTool
                        : mode == 2 ? AutoJamshut::wantFood
                        : mode == 3 ? AutoJamshut::wantCraftIng
                        : AutoJamshut::wantCobble;
                    AutoBrew.moveLoop(true, pred, 0);
                }
                AutoBrew.closeScr();
                visit(list, i + 1, mode);
            });
        });
    }

    static void fetch() {
        AutoBrew.act(0, m -> AutoBrew.status = "Jamshut: иду на /home 1");
        home();
        if (!mineMode) {
            sweep(0);
            AutoBrew.act(0, m -> {
                if (have(m) >= need()) { AutoBrew.inject(AutoJamshut::returnStashAndSubmit); return; }
                AutoBrew.inject(() -> {
                    sweep(1);
                    AutoBrew.act(0, m2 -> AutoBrew.inject(() -> { sweep(2); AutoBrew.act(0, m3 -> AutoBrew.inject(AutoJamshut::hunt)); }));
                });
            });
        } else {
            sweep(1);
            AutoBrew.act(0, m -> AutoBrew.inject(() -> { sweep(2); AutoBrew.act(0, m2 -> AutoBrew.inject(AutoJamshut::hunt)); }));
        }
    }

    static void fetchForCraft() {
        AutoBrew.act(0, m -> AutoBrew.status = "Jamshut: иду на /home 1 (крафт)");
        home();
        sweep(3);
        AutoBrew.act(0, m -> AutoBrew.inject(() -> {
            sweep(4);
            AutoBrew.act(0, m2 -> AutoBrew.inject(AutoJamshut::openCraftAndBug));
        }));
    }

    static void openCraftAndBug() {
        AutoBrew.act(0, m -> {
            AutoBrew.status = "Jamshut: /craft";
            KeyFinder.cmd(m, "craft");
        });
        AutoBrew.until(m -> AutoBrew.hs(m) instanceof CraftingScreenHandler, 80, "/craft не открыл верстак");
        AutoBrew.act(12, m -> {
            if (!(AutoBrew.hs(m) instanceof CraftingScreenHandler)) {
                KeyFinder.cmd(m, "crafts");
            }
        });
        AutoBrew.until(m -> AutoBrew.hs(m) instanceof CraftingScreenHandler, 80, "/crafts не открыл верстак");
        AutoBrew.act(0, m -> {
            if (!(AutoBrew.hs(m) instanceof CraftingScreenHandler)) {
                running = false;
                AutoBrew.stop(m, "не удалось открыть верстак (/craft и /crafts)");
                return;
            }
            AutoBrew.inject(AutoJamshut::craftBugLoop);
        });
    }

    static void craftBugLoop() {
        AutoBrew.act(6, m -> {
            ScreenHandler h = AutoBrew.hs(m);
            if (!(h instanceof CraftingScreenHandler)) {
                AutoBrew.inject(AutoJamshut::returnStashAndSubmit);
                return;
            }

            // раскладываем ингредиент в сетку 1..9 (если пусто)
            int ingSlot = findInvSlot(m, craftIngredient);
            if (ingSlot >= 0) {
                for (int i = 1; i <= 9; i++) {
                    if (h.getSlot(i).getStack().isEmpty()) {
                        AutoBrew.click(m, h, ingSlot, 0, SlotActionType.PICKUP);
                        AutoBrew.click(m, h, i, 1, SlotActionType.PICKUP);
                        AutoBrew.click(m, h, ingSlot, 0, SlotActionType.PICKUP);
                        break;
                    }
                }
            }

            // кладём булыжник в слоты хотбара 0..8 (сколько есть, без добивки до 9)
            int cobbleCount = 0;
            int base = h.slots.size() - 9;
            for (int b = 0; b < 9; b++) {
                int cSlot = findInvSlot(m, Items.COBBLESTONE);
                if (cSlot < 0) break;
                ItemStack hb = h.getSlot(base + b).getStack();
                if (hb.isEmpty() || !hb.isOf(Items.COBBLESTONE)) {
                    AutoBrew.click(m, h, cSlot, 0, SlotActionType.PICKUP);
                    AutoBrew.click(m, h, base + b, 0, SlotActionType.PICKUP);
                    if (!h.getCursorStack().isEmpty()) {
                        AutoBrew.click(m, h, cSlot, 0, SlotActionType.PICKUP);
                    }
                }
                if (h.getSlot(base + b).getStack().isOf(Items.COBBLESTONE)) cobbleCount++;
            }

            int buttons = Math.max(1, Math.min(9, cobbleCount));
            if (cobbleCount == 0) buttons = 1;

            // клики SWAP (клавиши 1..buttons) по слоту выхода 0
            if (!h.getSlot(0).getStack().isEmpty()) {
                for (int k = 0; k < buttons; k++) {
                    AutoBrew.click(m, h, 0, k, SlotActionType.SWAP);
                }
            }

            AutoBrew.inject(AutoJamshut::craftBugLoop);
        });
    }

    static int findInvSlot(MinecraftClient m, Item item) {
        if (item == null) return -1;
        ScreenHandler h = m.player.currentScreenHandler;
        for (int i = 10; i < h.slots.size(); i++) {
            if (h.getSlot(i).getStack().isOf(item)) return i;
        }
        return -1;
    }

    static void returnStashAndSubmit() {
        AutoBrew.act(4, m -> { if (AutoBrew.hs(m) != null) m.player.closeHandledScreen(); });
        AutoBrew.act(0, m -> AutoBrew.status = "Jamshut: возвращаю в сундуки");
        home();
        sweep(5);
        AutoBrew.act(0, m -> AutoBrew.inject(AutoJamshut::submit));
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

    static void mine(int left) {
        AutoBrew.act(20, m -> {
            TagKey<Item> reqTool = toolForBlock();
            if (!hasUsableTool(m, reqTool)) {
                KeyFinder.baritone(m, "#stop");
                say(m, "инструмент сломался/кончился, иду за новым");
                homePos = null;
                AutoBrew.inject(AutoJamshut::fetch);
                return;
            }
            if (!mineMode && have(m) >= need()) {
                KeyFinder.baritone(m, "#stop");
                AutoBrew.inject(AutoJamshut::returnStashAndSubmit);
                return;
            }
            if (left <= 0) {
                KeyFinder.baritone(m, "#stop");
                if (mineMode) {
                    AutoBrew.inject(AutoJamshut::returnStashAndSubmit);
                } else {
                    say(m, "не нашёл за 5 минут, новый /rtp");
                    AutoBrew.inject(AutoJamshut::hunt);
                }
                return;
            }
            if (left % 1200 == 0) KeyFinder.baritone(m, "#mine " + blockId);
            AutoBrew.inject(() -> mine(left - 20));
        });
    }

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
