package com.mimic;

import com.mimic.nav.Navigator;
import com.mimic.nav.NavCommands;
import com.mimic.rec.Recorder;
import com.mimic.ui.EndTaskScreen;
import com.mimic.ui.RecHud;
import com.mimic.ui.TaskPickerScreen;
import com.mimic.task.Task;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionResult;

import java.util.List;

public final class MimicClient implements ClientModInitializer {

    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("mimic", "mimic"));

    private static KeyMapping menuKey, completeKey, markerKey;
    private static boolean soundHooked;

    @Override
    public void onInitializeClient() {
        menuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.mimic.menu", InputConstants.KEY_F7, CATEGORY));
        completeKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.mimic.complete", InputConstants.KEY_F8, CATEGORY));
        markerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.mimic.marker", InputConstants.KEY_F9, CATEGORY));
        Recorder.setOwnKeys(List.of(menuKey, completeKey, markerKey));

        // Start of tick, so keys the walker presses are read by this same tick's movement input.
        ClientTickEvents.START_CLIENT_TICK.register(mc -> Navigator.onTick());
        NavCommands.register();

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            hookSoundsOnce(mc);
            while (menuKey.consumeClick()) {
                if (mc.player == null) continue;
                if (Recorder.active()) mc.gui.setScreen(new EndTaskScreen());
                else mc.gui.setScreen(new TaskPickerScreen(null));
            }
            while (completeKey.consumeClick()) {
                if (!Recorder.active()) continue;
                Task t = Recorder.task();
                Recorder.end("success", null);
                RecHud.flash("Saved (success): " + (t == null ? "" : t.title) + "  -  F7 for the next task");
            }
            while (markerKey.consumeClick()) {
                if (!Recorder.active()) continue;
                Recorder.marker(null);
                RecHud.flash("Marker #" + Recorder.markers());
            }
            try {
                Recorder.onClientTick(mc);
            } catch (RuntimeException e) {
                System.err.println("[mimic] tick record failed: " + e);
                e.printStackTrace();
            }
        });

        // chat out
        ClientSendMessageEvents.CHAT.register(msg -> Recorder.onChatSent(msg, false));
        ClientSendMessageEvents.COMMAND.register(cmd -> Recorder.onChatSent(cmd, true));
        // chat in
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, timestamp) ->
                Recorder.onChatReceived(sender == null ? null : sender.name(), message.getString(), false));
        ClientReceiveMessageEvents.GAME.register((message, overlay) ->
                Recorder.onChatReceived(null, message.getString(), overlay));

        // what the input actually did in the world (client side only; these also fire on the integrated server)
        AttackBlockCallback.EVENT.register((player, level, hand, pos, dir) -> {
            if (level.isClientSide()) Recorder.onAction("attack_block", pos, dir.getName(),
                    BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString(), null, hand.name());
            return InteractionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (level.isClientSide()) Recorder.onAction("use_block", hit.getBlockPos(), hit.getDirection().getName(),
                    BuiltInRegistries.BLOCK.getKey(level.getBlockState(hit.getBlockPos()).getBlock()).toString(), null, hand.name());
            return InteractionResult.PASS;
        });
        UseItemCallback.EVENT.register((player, level, hand) -> {
            if (level.isClientSide()) Recorder.onAction("use_item", null, null, null, null, hand.name());
            return InteractionResult.PASS;
        });
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (level.isClientSide()) Recorder.onAction("attack_entity", null, null, null, entity, hand.name());
            return InteractionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (level.isClientSide()) Recorder.onAction("use_entity", null, null, null, entity, hand.name());
            return InteractionResult.PASS;
        });
        ClientPlayerBlockBreakEvents.AFTER.register((level, player, pos, state) ->
                Recorder.onAction("broke_block", pos, null, BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), null, null));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> Recorder.end("interrupted", "disconnected"));
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> Recorder.end("interrupted", "game closed"));

        RecHud.register();
    }

    /** The SoundManager isn't guaranteed to exist yet during mod init, so attach on the first tick. */
    private static void hookSoundsOnce(Minecraft mc) {
        if (soundHooked || mc.getSoundManager() == null) return;
        soundHooked = true;
        mc.getSoundManager().addListener((sound, events, range, loaded) -> {
            try {
                Recorder.onSound(sound);
            } catch (RuntimeException ignored) {
            }
        });
    }
}
