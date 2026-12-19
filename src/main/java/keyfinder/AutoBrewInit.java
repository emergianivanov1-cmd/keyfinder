package keyfinder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;

public class AutoBrewInit implements ClientModInitializer {
    static boolean kd;

    @Override
    public void onInitializeClient() {
        AutoBrew.load();
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            AutoBrew.tick(mc);
            AutoJamshut.tick(mc);
            if (mc.player == null || mc.currentScreen != null || AutoBrew.key < 0) return;
            boolean d = GLFW.glfwGetKey(mc.getWindow().getHandle(), AutoBrew.key) == GLFW.GLFW_PRESS;
            if (d && !kd) AutoBrew.toggle(mc);
            kd = d;
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommandManager.literal("autobrew")
                .executes(ctx -> { AutoBrew.toggle(MinecraftClient.getInstance()); return 1; })
                .then(ClientCommandManager.literal("recipe")
                    .then(ClientCommandManager.argument("n", IntegerArgumentType.integer(1, AutoBrew.R.length))
                        .executes(ctx -> {
                            AutoBrew.rec = IntegerArgumentType.getInteger(ctx, "n") - 1;
                            AutoBrew.save();
                            KeyFinder.say(MinecraftClient.getInstance(), "Авто варка: рецепт " + AutoBrew.R[AutoBrew.rec].name());
                            return 1;
                        })))));
    }
}
