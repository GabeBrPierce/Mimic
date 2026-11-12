package com.mimic.mixin;

import com.mimic.rec.Recorder;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observes (never alters) every raw key and typed character. keyPress/charTyped are the sole landing points for SDL input in 26.3. */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {

    @Inject(method = "keyPress", at = @At("HEAD"))
    private void mimic$key(long window, int action, KeyEvent event, CallbackInfo ci) {
        try {
            com.mimic.motion.Takeover.onRealKey(action, event);
            Recorder.onKey(action, event);
        } catch (RuntimeException e) {
            System.err.println("[mimic] key record failed: " + e);
        }
    }

    @Inject(method = "charTyped", at = @At("HEAD"))
    private void mimic$char(long window, CharacterEvent event, CallbackInfo ci) {
        try {
            Recorder.onChar(event);
        } catch (RuntimeException e) {
            System.err.println("[mimic] char record failed: " + e);
        }
    }
}
