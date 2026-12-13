package com.lyricsplus.lyrics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

public final class TrackOffsets {
    public static final int MIN_OFFSET_MS = -30000;
    public static final int MAX_OFFSET_MS = 30000;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ConcurrentHashMap<String, Integer> OFFSETS = new ConcurrentHashMap<>();
    private static volatile Path file;

    private TrackOffsets() {
    }

    public static synchronized void init(Path configDir) {
        if (configDir == null) return;
        file = configDir.resolve("lyricsplus").resolve("offsets.json");
        OFFSETS.clear();
        if (!Files.exists(file)) return;
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.isBlank()) return;
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed != null && parsed.isJsonObject()) {
                JsonObject obj = parsed.getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                    if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
                        try {
                            int val = clamp(entry.getValue().getAsInt());
                            if (val != 0) {
                                OFFSETS.put(entry.getKey(), val);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static int get(String trackKey) {
        if (trackKey == null || trackKey.isBlank()) return 0;
        Integer val = OFFSETS.get(trackKey);
        return val != null ? val : 0;
    }

    public static int adjust(String trackKey, int deltaMs) {
        if (trackKey == null || trackKey.isBlank()) return 0;
        int next = clamp(get(trackKey) + deltaMs);
        if (next == 0) {
            OFFSETS.remove(trackKey);
        } else {
            OFFSETS.put(trackKey, next);
        }
        saveNow();
        return next;
    }

    public static synchronized void saveNow() {
        Path target = file;
        if (target == null) return;
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            TreeMap<String, Integer> sorted = new TreeMap<>(OFFSETS);
            Files.writeString(target, GSON.toJson(sorted), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private static int clamp(int value) {
        return Math.max(MIN_OFFSET_MS, Math.min(MAX_OFFSET_MS, value));
    }
}
