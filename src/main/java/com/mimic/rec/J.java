package com.mimic.rec;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/** Small JSON helpers shared by the recorder. Kept terse because these run every tick. */
final class J {

    private J() {}

    static double r(double v, int places) {
        double m = places == 1 ? 10 : places == 2 ? 100 : places == 3 ? 1000 : Math.pow(10, places);
        return Math.round(v * m) / m;
    }

    static JsonArray vec(Vec3 v, int places) {
        JsonArray a = new JsonArray(3);
        a.add(r(v.x, places));
        a.add(r(v.y, places));
        a.add(r(v.z, places));
        return a;
    }

    static JsonArray pos(BlockPos p) {
        JsonArray a = new JsonArray(3);
        a.add(p.getX());
        a.add(p.getY());
        a.add(p.getZ());
        return a;
    }

    static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** {"i":"minecraft:stone","n":12[,"d":dmg,"md":maxDmg]} or null for an empty stack. */
    static JsonObject item(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        JsonObject o = new JsonObject();
        o.addProperty("i", itemId(stack));
        o.addProperty("n", stack.getCount());
        if (stack.getMaxDamage() > 0) {
            o.addProperty("d", stack.getDamageValue());
            o.addProperty("md", stack.getMaxDamage());
        }
        return o;
    }

    /** Stable fingerprint of a stack for change detection. */
    static String sig(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "-";
        return itemId(stack) + "*" + stack.getCount() + "/" + stack.getDamageValue();
    }
}
