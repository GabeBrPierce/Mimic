package com.mimic.task;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** How many times each task has been recorded with outcome "success" -- config/mimic/progress.json. */
public final class Progress {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Map<String, Integer> counts;

    private Progress() {}

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("mimic").resolve("progress.json");
    }

    private static Map<String, Integer> counts() {
        if (counts == null) {
            counts = new HashMap<>();
            try {
                if (Files.exists(file())) {
                    Map<String, Integer> loaded = GSON.fromJson(Files.readString(file()),
                            new TypeToken<Map<String, Integer>>() {}.getType());
                    if (loaded != null) counts.putAll(loaded);
                }
            } catch (Exception e) {
                System.err.println("[mimic] failed to read progress: " + e);
            }
        }
        return counts;
    }

    public static int completions(String taskId) {
        return counts().getOrDefault(taskId, 0);
    }

    public static int distinctCompleted() {
        return (int) counts().values().stream().filter(c -> c > 0).count();
    }

    public static void increment(String taskId) {
        counts().merge(taskId, 1, Integer::sum);
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(counts()));
        } catch (Exception e) {
            System.err.println("[mimic] failed to save progress: " + e);
        }
    }
}
