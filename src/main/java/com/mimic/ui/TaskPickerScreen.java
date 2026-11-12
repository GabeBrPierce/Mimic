package com.mimic.ui;

import com.mimic.rec.Recorder;
import com.mimic.task.Progress;
import com.mimic.task.Task;
import com.mimic.task.TaskCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Browse/search the task catalog, pick one, press Start: the screen closes and recording begins.
 * Left: filtered list. Right: the selected task's details.
 */
public final class TaskPickerScreen extends Screen implements MimicScreen {

    private static final int ROW_H = 12;
    private static final int LIST_TOP = 56;
    private static String lastQuery = "";
    private static int lastCat = -1; // -1 = all
    private static boolean hideDone = false;

    private final Random random = new Random();
    private EditBox search;
    private Button catButton, hideDoneButton, startButton;
    private List<Task> filtered = List.of();
    private Task selected;
    private int scroll;
    private int listW;
    private Map<String, Integer> outcomes = Map.of();

    public TaskPickerScreen(Task preselect) {
        super(Component.literal("Mimic - pick a task"));
        this.selected = preselect;
    }

    @Override
    protected void init() {
        listW = Math.max(200, (int) (width * 0.55));
        outcomes = Recorder.countEpisodesByOutcome();

        search = new EditBox(font, 10, 22, listW - 10, 18, Component.literal("Search"));
        search.setHint(Component.literal("Search tasks (title, id, tag, command)..."));
        search.setMaxLength(100);
        search.setValue(lastQuery);
        search.setResponder(q -> {
            lastQuery = q;
            refilter();
        });
        addRenderableWidget(search);
        setInitialFocus(search);

        int bx = listW + 10;
        int bw = (width - bx - 10 - 8) / 3;
        catButton = addRenderableWidget(Button.builder(Component.literal(catLabel()), b -> {
            lastCat++;
            if (lastCat >= TaskCatalog.categories().size()) lastCat = -1;
            b.setMessage(Component.literal(catLabel()));
            refilter();
        }).bounds(bx, 4, bw, 18).build());
        hideDoneButton = addRenderableWidget(Button.builder(Component.literal(hideLabel()), b -> {
            hideDone = !hideDone;
            b.setMessage(Component.literal(hideLabel()));
            refilter();
        }).bounds(bx + bw + 4, 4, bw, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Random"), b -> {
            if (!filtered.isEmpty()) {
                selected = filtered.get(random.nextInt(filtered.size()));
                scrollTo(selected);
                updateStart();
            }
        }).bounds(bx + 2 * (bw + 4), 4, bw, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Free play"), b -> begin(Task.freePlay()))
                .bounds(bx, 26, bw, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Reload tasks"), b -> {
            TaskCatalog.reload();
            lastCat = -1;
            catButton.setMessage(Component.literal(catLabel()));
            refilter();
        }).bounds(bx + bw + 4, 26, bw, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Close"), b -> onClose())
                .bounds(bx + 2 * (bw + 4), 26, bw, 18).build());

        startButton = addRenderableWidget(Button.builder(Component.literal("Start recording"), b -> {
            if (selected != null) begin(selected);
        }).bounds(bx, height - 28, width - bx - 10, 20).build());

        refilter();
        if (selected != null) scrollTo(selected);
    }

    private String catLabel() {
        List<String> cats = TaskCatalog.categories();
        return "Category: " + (lastCat < 0 || lastCat >= cats.size() ? "all" : cats.get(lastCat));
    }

    private String hideLabel() {
        return hideDone ? "Done: hidden" : "Done: shown";
    }

    private void refilter() {
        String q = lastQuery.toLowerCase(Locale.ROOT).trim();
        List<String> cats = TaskCatalog.categories();
        String cat = lastCat < 0 || lastCat >= cats.size() ? null : cats.get(lastCat);
        List<Task> out = new ArrayList<>();
        for (Task t : TaskCatalog.all()) {
            if (cat != null && !cat.equals(t.cat)) continue;
            if (hideDone && Progress.completions(t.id) > 0) continue;
            if (!q.isEmpty()) {
                String hay = (t.id + " " + t.title + " " + t.cat + " " + t.cmd + " " + String.join(" ", t.tags)).toLowerCase(Locale.ROOT);
                boolean all = true;
                for (String word : q.split("\\s+")) if (!hay.contains(word)) { all = false; break; }
                if (!all) continue;
            }
            out.add(t);
        }
        filtered = out;
        scroll = Math.max(0, Math.min(scroll, Math.max(0, filtered.size() - visibleRows())));
        updateStart();
    }

    private void updateStart() {
        if (startButton != null) startButton.active = selected != null;
    }

    private int visibleRows() {
        return Math.max(1, (height - LIST_TOP - 8) / ROW_H);
    }

    private void scrollTo(Task t) {
        int idx = filtered.indexOf(t);
        if (idx < 0) return;
        int vis = visibleRows();
        if (idx < scroll) scroll = idx;
        else if (idx >= scroll + vis) scroll = idx - vis + 1;
    }

    private void begin(Task t) {
        Minecraft mc = Minecraft.getInstance();
        mc.gui.setScreen(null);
        Recorder.start(t);
        RecHud.flash("Recording: " + t.title);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX < listW) {
            scroll -= (int) Math.signum(scrollY) * 3;
            scroll = Math.max(0, Math.min(scroll, Math.max(0, filtered.size() - visibleRows())));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        double mx = event.x(), my = event.y();
        if (mx >= 10 && mx < listW && my >= LIST_TOP) {
            int idx = scroll + (int) ((my - LIST_TOP) / ROW_H);
            if (idx >= 0 && idx < filtered.size()) {
                Task t = filtered.get(idx);
                if (doubleClick && t == selected) {
                    begin(t);
                } else {
                    selected = t;
                    updateStart();
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0xD0101010);
        int total = TaskCatalog.all().size();
        g.text(font, String.format("Mimic tasks - %d/%d done - episodes: %d ok, %d failed",
                Progress.distinctCompleted(), total,
                outcomes.getOrDefault("success", 0), outcomes.getOrDefault("fail", 0)), 10, 8, 0xFFFFFFFF);
        g.text(font, filtered.size() + " shown  (scroll, click to select, double-click to start)", 10, 44, 0xFF808080);

        // list
        g.fill(8, LIST_TOP - 2, listW, height - 6, 0x40000000);
        int vis = visibleRows();
        for (int i = 0; i < vis && scroll + i < filtered.size(); i++) {
            Task t = filtered.get(scroll + i);
            int y = LIST_TOP + i * ROW_H;
            boolean hover = mouseX >= 10 && mouseX < listW && mouseY >= y && mouseY < y + ROW_H;
            if (t == selected) g.fill(9, y - 1, listW - 1, y + ROW_H - 1, 0x803060A0);
            else if (hover) g.fill(9, y - 1, listW - 1, y + ROW_H - 1, 0x30FFFFFF);
            int done = Progress.completions(t.id);
            String prefix = done > 0 ? "x" + done + " " : "    ";
            g.text(font, prefix, 12, y + 1, 0xFF55FF55);
            String label = t.id + "  " + t.title;
            int maxW = listW - 40 - font.width("[" + t.cat + "]");
            label = font.plainSubstrByWidth(label, maxW);
            g.text(font, label, 30, y + 1, done > 0 ? 0xFFA0A0A0 : 0xFFFFFFFF);
            String cat = "[" + t.cat + "]";
            g.text(font, cat, listW - 4 - font.width(cat), y + 1, catColor(t.cat));
        }

        // details
        int dx = listW + 12, dy = 52, dw = width - dx - 12;
        if (selected != null) {
            for (FormattedCharSequence line : font.split(Component.literal(selected.title), dw)) {
                g.text(font, line, dx, dy, 0xFFFFFF55);
                dy += 10;
            }
            dy += 2;
            g.text(font, selected.id + "  -  " + selected.cat + "  -  difficulty " + "*".repeat(Math.max(1, selected.diff)), dx, dy, 0xFFAAAAAA);
            dy += 14;
            for (FormattedCharSequence line : font.split(Component.literal(selected.desc), dw)) {
                g.text(font, line, dx, dy, 0xFFE0E0E0);
                dy += 10;
            }
            dy += 8;
            g.text(font, "High-level command:", dx, dy, 0xFF808080);
            dy += 10;
            for (FormattedCharSequence line : font.split(Component.literal(selected.cmd), dw)) {
                g.text(font, line, dx, dy, 0xFF88CCFF);
                dy += 10;
            }
            dy += 8;
            if (!selected.tags.isEmpty()) {
                for (FormattedCharSequence line : font.split(Component.literal("tags: " + String.join(", ", selected.tags)), dw)) {
                    g.text(font, line, dx, dy, 0xFF808080);
                    dy += 10;
                }
            }
            g.text(font, "Recorded successfully: " + Progress.completions(selected.id) + "x", dx, dy + 4, 0xFF55FF55);
            g.text(font, "F8 = done, F7 = menu (fail/abort), F9 = marker", dx, height - 42, 0xFF808080);
        } else {
            g.text(font, "Select a task on the left.", dx, dy, 0xFF808080);
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private static int catColor(String cat) {
        int h = cat.hashCode();
        int r = 0x80 + ((h >> 16) & 0x7F), gg = 0x80 + ((h >> 8) & 0x7F), b = 0x80 + (h & 0x7F);
        return 0xFF000000 | (r << 16) | (gg << 8) | b;
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
