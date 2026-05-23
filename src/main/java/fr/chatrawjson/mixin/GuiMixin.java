package fr.chatrawjson.mixin;

import fr.chatrawjson.ChatJsonConsole;
import net.minecraft.client.gui.Gui;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public final class GuiMixin {
    @Inject(method = "setTitle", at = @At("HEAD"))
    private void chatrawjson$title(Component title, CallbackInfo ci) {
        ChatJsonConsole.writeOverlayLine(title, "TITLE");
    }

    @Inject(method = "setSubtitle", at = @At("HEAD"))
    private void chatrawjson$subtitle(Component subtitle, CallbackInfo ci) {
        ChatJsonConsole.writeOverlayLine(subtitle, "SUBTITLE");
    }

    @Inject(method = "setOverlayMessage", at = @At("HEAD"))
    private void chatrawjson$overlayMessage(Component message, boolean animate, CallbackInfo ci) {
        ChatJsonConsole.writeOverlayLine(message, "ACTIONBAR");
    }
}
