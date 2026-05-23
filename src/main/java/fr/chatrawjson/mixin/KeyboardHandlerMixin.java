package fr.chatrawjson.mixin;

import fr.chatrawjson.ChatJsonConsole;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public final class KeyboardHandlerMixin {
    private static final int GLFW_PRESS = 1;
    private static final int GLFW_KEY_F7 = 296;
    private static final int GLFW_KEY_F8 = 297;

    @Inject(method = "keyPress", at = @At("HEAD"))
    private void chatrawjson$keyPress(long window, int key, int scancode, int action, int modifiers, CallbackInfo ci) {
        if (key == GLFW_KEY_F7 && action == GLFW_PRESS) {
            ChatJsonConsole.openTimingMenu();
        } else if (key == GLFW_KEY_F8 && action == GLFW_PRESS) {
            ChatJsonConsole.toggleEnabled();
        }
    }
}
