package keyfinder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.lwjgl.glfw.GLFW;

public class KFMenuInit implements ClientModInitializer {
    static boolean brewDown;

    @Override
    public void onInitializeClient() {
        Brew.load();
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            Brew.tick(mc);
            if (mc.player == null || mc.currentScreen != null) return;
            long wh = mc.getWindow().getHandle();
            if (Brew.key >= 0) {
                boolean d = GLFW.glfwGetKey(wh, Brew.key) == GLFW.GLFW_PRESS;
                if (d && !brewDown) Brew.toggle(mc);
                brewDown = d;
            }
            boolean rs = GLFW.glfwGetKey(wh, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS;
            if (rs && !KFMenu.rsDown && KeyFinder.capture == null) mc.setScreen(new KFMenu());
            KFMenu.rsDown = rs;
        });
    }
}
