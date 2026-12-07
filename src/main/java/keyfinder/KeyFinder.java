package keyfinder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.HashSet;
import java.util.Set;

public class KeyFinder implements ClientModInitializer {
    static boolean enabled = false;
    static final Set<BlockPos> visited = new HashSet<>();
    static BlockPos target;
    static Entity targetEnt;
    static int state = 0, wait = 0, timeout = 0;

    static boolean want(ItemStack s) {
        if (s.isEmpty()) return false;
        if (s.isOf(Items.GOLDEN_APPLE) || s.isOf(Items.ENCHANTED_GOLDEN_APPLE)) return true;
        String n = s.getName().getString().toLowerCase();
        return n.contains("ключ") || n.contains("key");
    }

    static void say(MinecraftClient mc, String m) {
        mc.player.sendMessage(Text.literal("[KeyFinder] " + m), false);
    }

    static void baritone(MinecraftClient mc, String cmd) {
        mc.player.networkHandler.sendChatMessage(cmd);
    }

    public void onInitializeClient() {
        // включение/выключение: напиши в чат .kf
        ClientSendMessageEvents.ALLOW_CHAT.register(msg -> {
            if (msg.trim().equals(".kf")) {
                MinecraftClient mc = MinecraftClient.getInstance();
                enabled = !enabled;
                state = 0; wait = 0;
                if (!enabled) baritone(mc, "#stop");
                say(mc, enabled ? "ВКЛ" : "ВЫКЛ");
                return false;
            }
            return true;
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (!enabled || mc.player == null || mc.world == null) return;
            if (wait-- > 0) return;

            switch (state) {
                case 0 -> { // ищем цель
                    targetEnt = null;
                    target = null;
                    for (Entity e : mc.world.getEntities()) {
                        if (e instanceof ChestMinecartEntity && !visited.contains(e.getBlockPos())) {
                            targetEnt = e;
                            target = e.getBlockPos();
                            break;
                        }
                    }
                    if (target == null) {
                        BlockPos p = mc.player.getBlockPos();
                        for (BlockPos q : BlockPos.iterateOutwards(p, 48, 24, 48)) {
                            if (visited.contains(q)) continue;
                            if (!mc.world.getBlockState(q).isOf(Blocks.CHEST)) continue;
                            boolean spawner = false;
                            for (BlockPos n : BlockPos.iterate(q.add(-5, -5, -5), q.add(5, 5, 5))) {
                                if (mc.world.getBlockState(n).isOf(Blocks.SPAWNER)) { spawner = true; break; }
                            }
                            if (spawner) { target = q.toImmutable(); break; }
                        }
                    }
                    if (target == null) {
                        baritone(mc, "#explore");
                        wait = 100;
                        return;
                    }
                    say(mc, "цель: " + target.toShortString());
                    baritone(mc, "#goto " + target.getX() + " " + target.getY() + " " + target.getZ());
                    state = 1;
                    timeout = 0;
                }
                case 1 -> { // идём / копаем
                    if (mc.player.squaredDistanceTo(Vec3d.ofCenter(target)) < 12) {
                        baritone(mc, "#stop");
                        if (targetEnt != null) {
                            mc.interactionManager.interactEntity(mc.player, targetEnt, Hand.MAIN_HAND);
                        } else {
                            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND,
                                new BlockHitResult(Vec3d.ofCenter(target), Direction.UP, target, false));
                        }
                        state = 2;
                        timeout = 0;
                        wait = 10;
                    } else if (++timeout > 2400) {
                        visited.add(target);
                        baritone(mc, "#stop");
                        state = 0;
                    }
                }
                case 2 -> { // лутаем
                    if (mc.currentScreen instanceof GenericContainerScreen scr) {
                        var h = scr.getScreenHandler();
                        int size = h.getRows() * 9;
                        for (int i = 0; i < size; i++) {
                            if (want(h.getSlot(i).getStack())) {
                                mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, mc.player);
                                say(mc, "взял: " + h.getSlot(i).getStack().getName().getString());
                            }
                        }
                        mc.player.closeHandledScreen();
                        visited.add(target);
                        state = 0;
                        wait = 20;
                    } else if (++timeout > 40) {
                        visited.add(target);
                        state = 0;
                    }
                }
            }
        });
    }
                  }
