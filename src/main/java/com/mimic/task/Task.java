package com.mimic.task;

import java.util.List;

/**
 * One thing for the player to go do. {@code cmd} is the high-level command a future agent would be
 * given for the same goal (e.g. {@code mine minecraft:iron_ore count=8}) -- pairing that string with
 * the recorded human input is the point of the whole dataset.
 */
public final class Task {
    public String id;
    public String cat;
    public String title;
    public String desc;
    public String cmd;
    public int diff;          // 1 (trivial) .. 5 (long / hard)
    public List<String> tags;

    public static Task freePlay() {
        Task t = new Task();
        t.id = "FREE";
        t.cat = "freeplay";
        t.title = "Free play";
        t.desc = "No set goal - just play normally. Use markers (F9) to flag interesting moments.";
        t.cmd = "freeplay";
        t.diff = 1;
        t.tags = List.of();
        return t;
    }
}
