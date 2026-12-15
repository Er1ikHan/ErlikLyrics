package com.lyricsplus.media;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lyricsplus.lyrics.LyricsManager;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LocalBridgeServer implements MediaProvider {
    public static final int PORT = 8974;
    private static final long STALE_MS = 6000L;

    public record CaptionData(String lrc, String kind, String lang) {
    }

    private static final ConcurrentHashMap<String, CaptionData> CAPTIONS = new ConcurrentHashMap<>();

    private HttpServer server;
    private ExecutorService executor;
    private volatile TrackInfo track;
    private volatile long lastUpdate;

    public LocalBridgeServer() {
    }

    public static CaptionData getCaptions(String trackKey) {
        if (trackKey == null || trackKey.isBlank()) return null;
        return CAPTIONS.get(trackKey);
    }

    @Override
    public String name() {
        return "Bridge";
    }

    @Override
    public void init() {
        try {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            this.server.createContext("/update", this::update);
            this.server.createContext("/captions", this::captions);
            this.server.createContext("/status", exchange ->
                reply(exchange, 200, "{\"status\":\"ok\",\"mod\":\"ErlikLyrics\",\"version\":\"1.1.0\"}")
            );
            this.executor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "LyricsPlus-Bridge");
                t.setDaemon(true);
                return t;
            });
            this.server.setExecutor(this.executor);
            this.server.start();
        } catch (IOException e) {
            this.server = null;
        }
    }

    public boolean isRunning() {
        return this.server != null;
    }

    private void update(HttpExchange exchange) throws IOException {
        if (handleCorsPreflight(exchange)) return;

        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            reply(exchange, 405, "{}");
            return;
        }

        try {
            byte[] bytes = exchange.getRequestBody().readNBytes(65536);
            String raw = new String(bytes, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();

            long now = System.currentTimeMillis();
            String title = s(obj, "title");
            if (title.isBlank()) {
                this.track = null;
            } else {
                String artist = s(obj, "artist");
                String album = s(obj, "album");
                long durationMs = l(obj, "durationMs");
                long positionMs = l(obj, "positionMs");
                boolean isPlaying = obj.has("isPlaying") && !obj.get("isPlaying").isJsonNull()
                    && obj.get("isPlaying").getAsBoolean();

                String artUrl = s(obj, "artUrl");
                if (artUrl.isBlank()) artUrl = s(obj, "thumbnail");
                if (artUrl.isBlank()) artUrl = s(obj, "coverUrl");

                String source = s(obj, "source").trim();
                if (source.isBlank()) source = "Bridge";

                double playbackRate = d(obj, "playbackRate", 1.0);
                if (!Double.isFinite(playbackRate) || playbackRate <= 0.0) {
                    playbackRate = 1.0;
                } else {
                    playbackRate = Math.max(0.25, Math.min(4.0, playbackRate));
                }

                long sampledAt = l(obj, "sampledAt");
                if (sampledAt <= 0L || Math.abs(now - sampledAt) > 2000L) {
                    sampledAt = now;
                }

                this.track = new TrackInfo(
                    title,
                    artist,
                    album,
                    durationMs,
                    positionMs,
                    isPlaying,
                    null,
                    artUrl.isBlank() ? null : artUrl,
                    sampledAt,
                    source,
                    playbackRate
                );
            }

            this.lastUpdate = now;
            reply(exchange, 200, "{\"success\":true}");
        } catch (Exception e) {
            reply(exchange, 400, "{\"success\":false}");
        }
    }

    private void captions(HttpExchange exchange) throws IOException {
        if (handleCorsPreflight(exchange)) return;

        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            reply(exchange, 405, "{}");
            return;
        }

        try {
            byte[] bytes = exchange.getRequestBody().readNBytes(262144);
            String raw = new String(bytes, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();

            String title = s(obj, "title");
            String artist = s(obj, "artist");
            String lrc = s(obj, "lrc");
            String kind = s(obj, "kind");
            String lang = s(obj, "lang");

            String key = TrackInfo.keyFor(artist, title);
            if (!key.isBlank() && !lrc.isBlank()) {
                if (CAPTIONS.size() >= 32) {
                    CAPTIONS.clear();
                }
                CAPTIONS.put(key, new CaptionData(lrc, kind, lang));
                LyricsManager.get().onBridgeCaptions(key, lrc, kind, lang);
            }

            reply(exchange, 200, "{\"success\":true}");
        } catch (Exception e) {
            reply(exchange, 400, "{\"success\":false}");
        }
    }

    private static boolean handleCorsPreflight(HttpExchange exchange) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Access-Control-Allow-Origin", "*");
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            headers.set("Access-Control-Allow-Methods", "POST, OPTIONS");
            headers.set("Access-Control-Allow-Headers", "Content-Type");
            exchange.sendResponseHeaders(204, -1L);
            exchange.close();
            return true;
        }
        return false;
    }

    private static void reply(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json");
        headers.set("Access-Control-Allow-Origin", "*");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String s(JsonObject obj, String key) {
        if (obj.has(key)) {
            JsonElement el = obj.get(key);
            if (el != null && !el.isJsonNull()) {
                return el.getAsString();
            }
        }
        return "";
    }

    private static long l(JsonObject obj, String key) {
        try {
            if (obj.has(key)) {
                JsonElement el = obj.get(key);
                if (el != null && !el.isJsonNull()) {
                    return el.getAsLong();
                }
            }
            return 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    private static double d(JsonObject obj, String key, double fallback) {
        try {
            if (obj.has(key)) {
                JsonElement el = obj.get(key);
                if (el != null && !el.isJsonNull()) {
                    return el.getAsDouble();
                }
            }
            return fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    @Override
    public TrackInfo poll() {
        if (this.track != null && System.currentTimeMillis() - this.lastUpdate > STALE_MS) {
            this.track = null;
        }
        return this.track;
    }

    @Override
    public void close() {
        if (this.server != null) {
            this.server.stop(0);
        }
        if (this.executor != null) {
            this.executor.shutdownNow();
        }
    }
}
