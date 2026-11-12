package com.mimic.mixin;

import com.mimic.motion.HumanLook;
import com.mimic.motion.Takeover;
import com.mimic.rec.Recorder;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observes every raw mouse button, scroll and movement, at full device rate. */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {

    @Inject(method = "onButton", at = @At("HEAD"))
    private void mimic$button(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
        try {
            Takeover.onRealMouseButton(action);
            Recorder.onMouseButton(info, action);
        } catch (RuntimeException e) {
            System.err.println("[mimic] mouse button record failed: " + e);
        }
    }

    @Inject(method = "onScroll", at = @At("HEAD"))
    private void mimic$scroll(long window, double xoff, double yoff, CallbackInfo ci) {
        try {
            Recorder.onScroll(xoff, yoff);
        } catch (RuntimeException e) {
            System.err.println("[mimic] scroll record failed: " + e);
        }
    }

    @Inject(method = "onMove", at = @At("HEAD"))
    private void mimic$move(long window, double x, double y, double dx, double dy, CallbackInfo ci) {
        try {
            Takeover.onRealMouseMove(dx, dy);
            Recorder.onMouseMove(x, y, dx, dy);
        } catch (RuntimeException e) {
            System.err.println("[mimic] mouse move record failed: " + e);
        }
    }

    /** Runs once per render frame after vanilla applies mouse-look: HumanLook plays back its planned movement here. */
    @Inject(method = "handleAccumulatedMovement", at = @At("TAIL"))
    private void mimic$frame(CallbackInfo ci) {
        try {
            HumanLook.onFrame();
        } catch (RuntimeException e) {
            System.err.println("[mimic] look frame failed: " + e);
            HumanLook.cancel();
        }
    }
}
