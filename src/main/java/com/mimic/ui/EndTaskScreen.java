package com.mimic.ui;

import com.mimic.rec.Recorder;
import com.mimic.task.Task;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Opened with the menu key while a task is recording: label the outcome, add a note, or resume. */
public final class EndTaskScreen extends Screen implements MimicScreen {

    private EditBox note;

    public EndTaskScreen() {
        super(Component.literal("End task"));
    }

    @Override
    protected void init() {
        int cx = width / 2;
        int y = height / 2 - 40;
        note = new EditBox(font, cx - 150, y, 300, 20, Component.literal("Note"));
        note.setHint(Component.literal("Optional note (what went wrong, what was tricky...)"));
        note.setMaxLength(500);
        addRenderableWidget(note);

        y += 28;
        addRenderableWidget(Button.builder(Component.literal("Completed"), b -> finish("success"))
                .bounds(cx - 150, y, 145, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Failed"), b -> finish("fail"))
                .bounds(cx + 5, y, 145, 20).build());
        y += 24;
        addRenderableWidget(Button.builder(Component.literal("Abort (keep data)"), b -> finish("abort"))
                .bounds(cx - 150, y, 145, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Discard recording"), b -> finish("discard"))
                .bounds(cx + 5, y, 145, 20).build());
        y += 24;
        addRenderableWidget(Button.builder(Component.literal("Resume task"), b -> onClose())
                .bounds(cx - 150, y, 300, 20).build());
    }

    private void finish(String outcome) {
        Task t = Recorder.task();
        Recorder.end(outcome, note.getValue());
        RecHud.flash(("discard".equals(outcome) ? "Discarded: " : "Saved (" + outcome + "): ") + (t == null ? "" : t.title));
        Minecraft.getInstance().gui.setScreen(new TaskPickerScreen(t));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0xC0101010);
        Task t = Recorder.task();
        int cx = width / 2;
        int y = height / 2 - 80;
        String title = t == null ? "No task recording" : t.title;
        g.text(font, title, cx - font.width(title) / 2, y, 0xFFFFFFFF);
        long s = Recorder.elapsedMs() / 1000;
        String sub = String.format("%02d:%02d recorded, %d markers", s / 60, s % 60, Recorder.markers());
        g.text(font, sub, cx - font.width(sub) / 2, y + 14, 0xFFAAAAAA);
        if (t != null && !t.cmd.isEmpty()) {
            String c = "cmd: " + t.cmd;
            g.text(font, c, cx - font.width(c) / 2, y + 26, 0xFF88CCFF);
        }
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }
}
