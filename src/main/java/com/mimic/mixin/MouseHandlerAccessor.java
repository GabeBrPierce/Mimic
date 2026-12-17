package com.mimic.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 26.4 removed MouseHandler.xpos()/ypos(); read the raw window-pixel cursor position directly. */
@Mixin(MouseHandler.class)
public interface MouseHandlerAccessor {
    @Accessor("xpos")
    double mimic$xpos();

    @Accessor("ypos")
    double mimic$ypos();
}
