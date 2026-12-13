package keyfinder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;

public class QuestInit implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(Quest::tick);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommandManager.literal("kfquest")
                .executes(ctx -> { Quest.toggle(MinecraftClient.getInstance(), Quest.section); return 1; })
                .then(ClientCommandManager.argument("n", IntegerArgumentType.integer(1, 3))
                    .executes(ctx -> {
                        Quest.toggle(MinecraftClient.getInstance(), IntegerArgumentType.getInteger(ctx, "n"));
                        return 1;
                    }))));
    }
}
