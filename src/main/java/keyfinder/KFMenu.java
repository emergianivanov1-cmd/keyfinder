package keyfinder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.Map;

public class KFMenu extends Screen {
    static boolean rsDown; // правый Shift сейчас зажат

    static final int W = 340, H = 206;
    static final int BG = 0xF0140B22, BORDER = 0xFF7C3AED, SIDE = 0xFF1B1030, LINE = 0xFF2E1F4F,
        ROW = 0xFF21173A, ACCENT = 0xFFA855F7, TAB_ON = 0xFF5B21B6, TAB_HOVER = 0xFF2E1F4F,
        OFF = 0xFF3B3552, KNOB_OFF = 0xFFC4BCD8, WHITE = 0xFFFFFFFF, GRAY = 0xFF9A90B5,
        GREEN = 0xFF55FF55, RED = 0xFFFF5555;
    static final String[] TABS = {"Функции", "Зельеварка", "Статистика"};
    static final String[] NAMES = {"Синие ключи", "Зелёные ключи", "Красные ключи", "Др. ключи",
        "Гепл", "Чарка", "Эффективность"};

    int tab = 0;
    String cap; // ждём клавишу для этого действия
    boolean wasDown, wasRight;
    DrawContext fctx;
    TextRenderer ftr;
    int fx, fy;
    boolean fclick, frclick;

    public KFMenu() { super(Text.literal("KeyFinder")); }

    @Override public boolean shouldPause() { return false; }
    @Override public boolean shouldCloseOnEsc() { return cap == null; }

    static boolean in(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    static void pill(DrawContext c, int x, int y, int w, int h, int col) {
        c.fill(x + 1, y, x + w - 1, y + h, col);
        c.fill(x, y + 1, x + w, y + h - 1, col);
    }

    // бинд зельеварки хранится отдельно от остальных
    static Integer keyOf(String a) {
        if (a.equals("brew")) return Brew.key < 0 ? null : Brew.key;
        return KeyFinder.binds.get(a);
    }

    static void setKey(String a, Integer k) {
        if (a.equals("brew")) { Brew.key = k == null ? -1 : k; Brew.save(); return; }
        if (k == null) KeyFinder.binds.remove(a); else KeyFinder.binds.put(a, k);
        KeyFinder.saveBinds();
    }

    static boolean state(String a) {
        return switch (a) {
            case "off_on" -> KeyFinder.enabled;
            case "grind" -> KeyFinder.grindMode;
            case "fullbright" -> KeyFinder.fullbright;
            case "brew" -> Brew.on;
            default -> false;
        };
    }

    static void run(MinecraftClient mc, String a) {
        if (a.equals("brew")) Brew.toggle(mc); else KeyFinder.runAction(mc, a);
    }

    boolean btn(int x, int y, int w, int h, String t) {
        boolean hv = in(fx, fy, x, y, w, h);
        pill(fctx, x, y, w, h, hv ? TAB_ON : OFF);
        fctx.drawTextWithShadow(ftr, t, x + w / 2 - ftr.getWidth(t) / 2, y + (h - 8) / 2, WHITE);
        return fclick && hv;
    }

    // строка функции: название, переключатель (или кнопка) и кнопка бинда
    void row(int cx, int y, int cw, String act, String name, boolean toggle) {
        MinecraftClient mc = MinecraftClient.getInstance();
        pill(fctx, cx, y, cw, 20, ROW);
        fctx.drawTextWithShadow(ftr, name, cx + 8, y + 6, WHITE);

        int bx = cx + cw - 48;
        if (toggle) {
            int tx = bx - 34;
            boolean s = state(act);
            pill(fctx, tx, y + 4, 28, 12, s ? ACCENT : OFF);
            pill(fctx, s ? tx + 17 : tx + 1, y + 5, 10, 10, s ? WHITE : KNOB_OFF);
            if (fclick && in(fx, fy, tx, y + 4, 28, 12)) run(mc, act);
        } else {
            int tx = bx - 60;
            boolean h = in(fx, fy, tx, y + 3, 54, 14);
            pill(fctx, tx, y + 3, 54, 14, h ? TAB_ON : OFF);
            fctx.drawTextWithShadow(ftr, "Сбросить", tx + 7, y + 6, WHITE);
            if (fclick && h) run(mc, act);
        }

        boolean hb = in(fx, fy, bx, y + 3, 42, 14);
        pill(fctx, bx, y + 3, 42, 14, act.equals(cap) ? TAB_ON : hb ? TAB_HOVER : OFF);
        Integer k = keyOf(act);
        String t = act.equals(cap) ? "..." : k == null ? "-" : KeyFinder.keyName(k);
        fctx.drawTextWithShadow(ftr, t, bx + 21 - ftr.getWidth(t) / 2, y + 6, WHITE);
        if (fclick && hb) cap = act;
        if (frclick && hb) {
            setKey(act, null);
            if (act.equals(cap)) cap = null;
        }
    }

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer tr = mc.textRenderer;
        long wh = mc.getWindow().getHandle();

        // правый Shift закрывает меню
        boolean rs = GLFW.glfwGetKey(wh, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS;
        if (rs && !rsDown && cap == null) { rsDown = true; close(); return; }
        rsDown = rs;

        boolean down = GLFW.glfwGetMouseButton(wh, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        boolean right = GLFW.glfwGetMouseButton(wh, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
        boolean click = down && !wasDown, rclick = right && !wasRight;
        wasDown = down; wasRight = right;

        // ждём клавишу для бинда
        if (cap != null) {
            if (GLFW.glfwGetKey(wh, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) cap = null;
            else for (Map.Entry<String, Integer> e : KeyFinder.KEYS.entrySet())
                if (GLFW.glfwGetKey(wh, e.getValue()) == GLFW.GLFW_PRESS) {
                    setKey(cap, e.getValue());
                    if (!cap.equals("brew")) KeyFinder.bindDown.put(cap, true);
                    cap = null;
                    break;
                }
        }

        fctx = ctx; ftr = tr; fx = mx; fy = my; fclick = click; frclick = rclick;

        int sw = ctx.getScaledWindowWidth(), sh = ctx.getScaledWindowHeight();
        int x0 = (sw - W) / 2, y0 = (sh - H) / 2;

        // окно
        ctx.fill(x0 - 1, y0 - 1, x0 + W + 1, y0 + H + 1, BORDER);
        ctx.fill(x0, y0, x0 + W, y0 + H, BG);

        // шапка
        ctx.drawTextWithShadow(tr, "Key", x0 + 12, y0 + 9, WHITE);
        ctx.drawTextWithShadow(tr, "Finder", x0 + 12 + tr.getWidth("Key"), y0 + 9, ACCENT);
        ctx.drawTextWithShadow(tr, "ключ-карты, гепл, чарка", x0 + 12, y0 + 21, GRAY);
        boolean on = KeyFinder.enabled;
        ctx.drawTextWithShadow(tr, on ? "ВКЛ" : "ВЫКЛ", x0 + W - 62, y0 + 13, on ? GREEN : RED);
        int xb = x0 + W - 26, yb = y0 + 9;
        boolean hx = in(mx, my, xb, yb, 16, 16);
        pill(ctx, xb, yb, 16, 16, hx ? TAB_ON : SIDE);
        ctx.drawTextWithShadow(tr, "X", xb + 5, yb + 4, WHITE);
        if (click && hx) { close(); return; }
        ctx.fill(x0, y0 + 34, x0 + W, y0 + 35, BORDER);

        // вкладки слева
        ctx.fill(x0, y0 + 35, x0 + 88, y0 + H, SIDE);
        ctx.fill(x0 + 88, y0 + 35, x0 + 89, y0 + H, LINE);
        for (int i = 0; i < TABS.length; i++) {
            int ty = y0 + 44 + i * 24;
            boolean h = in(mx, my, x0 + 6, ty, 76, 20);
            if (click && h) tab = i;
            pill(ctx, x0 + 6, ty, 76, 20, tab == i ? TAB_ON : h ? TAB_HOVER : SIDE);
            ctx.drawTextWithShadow(tr, TABS[i], x0 + 14, ty + 6, WHITE);
        }
        ctx.drawTextWithShadow(tr, "v1.1", x0 + 12, y0 + H - 14, GRAY);

        // содержимое
        int cx = x0 + 96, cw = W - 104, y = y0 + 42;
        if (tab == 0) {
            ctx.drawTextWithShadow(tr, "Основное", cx, y, ACCENT); y += 13;
            row(cx, y, cw, "off_on", "Кей финдер", true); y += 24;
            row(cx, y, cw, "grind", "Точило (гринд)", true); y += 24;
            ctx.drawTextWithShadow(tr, "Прочее", cx, y, ACCENT); y += 13;
            row(cx, y, cw, "fullbright", "Фулбрайт", true); y += 24;
            row(cx, y, cw, "reset", "Сброс памяти", false);
        } else if (tab == 1) {
            ctx.drawTextWithShadow(tr, "Автозельеварка", cx, y, ACCENT); y += 13;
            row(cx, y, cw, "brew", Brew.on ? "Работает" : "Запустить", true); y += 24;

            pill(ctx, cx, y, cw, 20, ROW);
            ctx.drawTextWithShadow(tr, "Зелье: " + Brew.R[Brew.recipe].name(), cx + 8, y + 6, WHITE);
            if (btn(cx + cw - 52, y + 3, 22, 14, "<") && !Brew.on) {
                Brew.recipe = (Brew.recipe + Brew.R.length - 1) % Brew.R.length; Brew.save();
            }
            if (btn(cx + cw - 26, y + 3, 22, 14, ">") && !Brew.on) {
                Brew.recipe = (Brew.recipe + 1) % Brew.R.length; Brew.save();
            }
            y += 24;

            pill(ctx, cx, y, cw, 20, ROW);
            ctx.drawTextWithShadow(tr, "Партий: " + Brew.batches + " (по 9 зелий)", cx + 8, y + 6, WHITE);
            if (btn(cx + cw - 52, y + 3, 22, 14, "-") && !Brew.on) {
                Brew.batches = Math.max(1, Brew.batches - 1); Brew.save();
            }
            if (btn(cx + cw - 26, y + 3, 22, 14, "+") && !Brew.on) {
                Brew.batches = Math.min(10, Brew.batches + 1); Brew.save();
            }
            y += 28;

            ctx.drawTextWithShadow(tr, "Встань на левый край площадки 8x3", cx, y, GRAY); y += 11;
            ctx.drawTextWithShadow(tr, "Нужны деньги и /market. Лимит: " + Brew.BUDGET, cx, y, GRAY); y += 11;
            String stt = Brew.status.isEmpty() ? "-" : Brew.status;
            ctx.drawTextWithShadow(tr, "Статус: " + stt, cx, y, Brew.on ? GREEN : GRAY);
        } else {
            ctx.drawTextWithShadow(tr, "Что нашёл", cx, y, ACCENT);
            ctx.drawTextWithShadow(tr, "сессия", cx + 108, y, GRAY);
            ctx.drawTextWithShadow(tr, "всего", cx + 160, y, GRAY);
            y += 14;
            for (int i = 0; i < NAMES.length; i++) {
                ctx.fill(cx, y - 1, cx + cw, y + 11, i % 2 == 0 ? ROW : BG);
                ctx.drawTextWithShadow(tr, NAMES[i], cx + 6, y + 1, WHITE);
                ctx.drawTextWithShadow(tr, String.valueOf(KeyFinder.cnt[i]), cx + 108, y + 1, WHITE);
                ctx.drawTextWithShadow(tr, String.valueOf(KeyFinder.tot[i]), cx + 160, y + 1, WHITE);
                y += 13;
            }
            ctx.fill(cx, y - 1, cx + cw, y + 11, ROW);
            ctx.drawTextWithShadow(tr, "Точило, шт.", cx + 6, y + 1, WHITE);
            ctx.drawTextWithShadow(tr, String.valueOf(KeyFinder.gCount), cx + 108, y + 1, WHITE);
        }
    }
    }
