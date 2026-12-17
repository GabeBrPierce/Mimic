package com.mimic.mixin;

import com.mimic.rec.Recorder;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Logs every resolved slot click in any container screen (inventory, chest, furnace, crafting...) with the item state just before it. */
@Mixin(AbstractContainerScreen.class)
public abstract class ContainerScreenMixin {

    @Inject(method = "slotClicked(Lnet/minecraft/client/gui/components/inventory/SlotWidget;IILnet/minecraft/world/inventory/ContainerInput;)V", at = @At("HEAD"))
    private void mimic$slotClick(SlotWidget slotWidget, int slotId, int button, ContainerInput type, CallbackInfo ci) {
        try {
            AbstractContainerMenu menu = ((AbstractContainerScreen<?>) (Object) this).getMenu();
            Slot slot = slotWidget == null ? null : slotWidget.slot();
            Recorder.onSlotClick(menu, slot, slotId, button, type);
        } catch (RuntimeException e) {
            System.err.println("[mimic] slot click record failed: " + e);
        }
    }
}
