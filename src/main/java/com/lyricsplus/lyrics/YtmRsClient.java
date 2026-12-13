package com.lyricsplus.lyrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lyricsplus.media.TrackInfo;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public final class YtmRsClient {
    public record FetchResult(List<LyricLine> lines, String sourceLabel, boolean ok) {
        public boolean found() {
            return this.lines != null && !this.lines.isEmpty();
        }
    }

    public enum SpeedEdit {
        NONE,
        SPED_UP,
        SLOWED
    }

    public record Candidate(String artist, String title, SpeedEdit speedEdit) {
    }

    private static final String LYRICS_PROXY_URL = "https://ytm-rs-lyrics.grapedjuice.workers.dev/v2/lyrics";
    private static final String UNISON_URL = "https://unison.betterlyrics.org/lyrics";
    private static final String LRCLIB_SEARCH_URL = "https://lrclib.net/api/search";
    private static final String YOUTUBE_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";
    private static final String YTM_RS_UA = "ytm-rs/0.4.2 (https://github.com/grapedjuice/ytm-rs)";

    private static final long INSTRUMENTAL_GAP_MS = 5000L;
    private static final long LRC_MELODY_GAP_THRESHOLD_MS = 10000L;
    private static final long LRC_MELODY_CLEAR_DELAY_MS = 5500L;

    private static final Pattern SPEED_UP_PATTERN = Pattern.compile(
        "(?iu)\\s*[(\\[{<\\uFF3B\\u3010][^)\\]}>\\uFF3D\\u3011]*\\b(?:sped\\s*up|speed\\s*up|nightcore)\\b[^)\\]}>\\uFF3D\\u3011]*[)\\]}>\\uFF3D\\u3011]"
    );
    private static final Pattern SLOWED_PATTERN = Pattern.compile(
        "(?iu)\\s*[(\\[{<\\uFF3B\\u3010][^)\\]}>\\uFF3D\\u3011]*\\b(?:slowed(?:\\s+down|\\s*\\+?\\s*reverb)?|super\\s+slowed|daycore)\\b[^)\\]}>\\uFF3D\\u3011]*[)\\]}>\\uFF3D\\u3011]"
    );
    private static final Pattern PREFIX_SPEED_UP = Pattern.compile("(?iu)^(?:nightcore|sped\\s*up|speed\\s*up)\\s*[-–—:]\\s*");
    private static final Pattern PREFIX_SLOWED = Pattern.compile("(?iu)^(?:daycore|slowed)\\s*[-–—:]\\s*");
    private static final Pattern TRAILING_SPEED = Pattern.compile("(?iu)\\s+(?:speed\\s*up|sped\\s*up|slowed(?:\\s+down)?|nightcore|daycore)\\s*$");

    private static final Pattern NOISE_BRACKETS = Pattern.compile(
        "(?iu)\\s*[(\\[{<][^)\\]}>]*(?:şarkı\\s*sözleri|sarki\\s*sozleri|sözleri|sozleri|lyrics?|lyric\\s*video|official(?:\\s+video|\\s+audio|\\s+music\\s+video|\\s+mv)?|visuali[sz]er|audio|video|hd|hq|4k|mv|m/v|mix|mashup|remix|prod\\.?|feat\\.?|ft\\.?|live|explicit|clean|remaster(?:ed)?|english\\s*translation|turkish\\s*lyrics)[^)\\]}>]*[)\\]}>]"
    );
    private static final Pattern TRAILING_LYRICS_PHRASE = Pattern.compile(
        "(?iu)\\s+(?:turkish\\s+lyrics(?:\\s+with\\s+english\\s+translation)?|with\\s+english\\s+translation|şarkı\\s+sözleri|sarki\\s+sozleri|lyrics?)\\s*$"
    );
    private static final Pattern FEAT_PATTERN = Pattern.compile("(?i)\\s+(?:ft\\.?|feat\\.?)\\s+.*$");
    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("\"videoId\":\"([A-Za-z0-9_-]{11})\"");

    private static final List<String> YTM_RS_PROVIDER_ORDER = List.of(
        "BLyricsRich",
        "UnisonRich",
        "BinimumRich",
        "UnisonWord",
        "PortatoRich",
        "NeteaseWord",
        "BLyricsSynced",
        "UnisonSynced",
        "BinimumSynced",
        "LrclibSynced",
        "LegatoSynced",
        "NeteaseSynced",
        "OriginalRetimed",
        "LocalSynced",
        "MusixmatchSaved"
    );

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6L))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private static final ExecutorService WORKER = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "LyricsPlus-YtmRs");
        t.setDaemon(true);
        return t;
    });

    private YtmRsClient() {
    }

    public static CompletableFuture<FetchResult> fetchBestAsync(TrackInfo track) {
        return CompletableFuture.supplyAsync(() -> fetchBest(track), WORKER);
    }

    public static FetchResult fetchBest(TrackInfo track) {
        if (track == null || !track.isValid()) {
            return new FetchResult(List.of(), "", false);
        }

        List<Candidate> candidates = buildCandidates(track.artist(), track.title());
        long durationMs = track.durationMs();
        String videoId = resolveYtmRsVideoId(track);
        if (videoId == null || videoId.isBlank()) {
            videoId = searchYouTubeVideoId(candidates, track);
        }

        // Tier 1: ytm-rs own cache (lyrics_custom / lyrics_cache) when active videoId is known
        if (videoId != null && !videoId.isBlank()) {
            FetchResult cached = fetchFromYtmRsCache(videoId);
            if (cached != null && cached.found()) {
                return cached;
            }
        }

        // Tier 2A: Better Lyrics Proxy (requires valid videoId) + Unison
        for (int i = 0; i < Math.min(3, candidates.size()); i++) {
            Candidate cand = candidates.get(i);

            if (videoId != null && !videoId.isBlank()) {
                FetchResult better = fetchBetterLyricsProxy(videoId, cand.title(), cand.artist(), track.album(), durationMs);
                if (better != null && better.found()) {
                    return better;
                }
            }

            FetchResult unison = fetchUnison(videoId == null ? "" : videoId, cand.title(), cand.artist(), track.album(), durationMs);
            if (unison != null && unison.found()) {
                return unison;
            }
        }

        // Tier 2B: Smart LRCLIB search with fan-upload cleaning & speed-edit retiming
        FetchResult smartLrc = fetchSmartLrclib(candidates, durationMs);
        if (smartLrc != null && smartLrc.found()) {
            return smartLrc;
        }

        // Tier 3: YouTube / Google Auto-Captions (CC / ASR) via fast Innertube ANDROID player
        if (videoId != null && !videoId.isBlank()) {
            FetchResult ytCaptions = fetchYouTubeCaptions(videoId);
            if (ytCaptions != null && ytCaptions.found()) {
                return ytCaptions;
            }
        }

        return new FetchResult(List.of(), "", true);
    }

    // -------------------------------------------------------------------------
    // Candidate generation & fan-upload cleaning
    // -------------------------------------------------------------------------

    public static List<Candidate> buildCandidates(String rawArtist, String rawTitle) {
        Set<Candidate> out = new LinkedHashSet<>();
        String title = rawTitle == null ? "" : rawTitle.trim();
        String artist = rawArtist == null ? "" : rawArtist.trim();

        // Strip leading "(3) " notification counts & pipe suffixes ("| Yanıyor Ömrüm | Prod. ...")
        title = title.replaceFirst("^\\(\\d+\\)\\s+", "").trim();
        int pipeIdx = title.indexOf(" | ");
        if (pipeIdx > 0) {
            title = title.substring(0, pipeIdx).trim();
        }
        int barIdx = title.indexOf('|');
        if (barIdx > 0) {
            title = title.substring(0, barIdx).trim();
        }

        // Detect speed edit markers before stripping noise
        SpeedEdit speedEdit = SpeedEdit.NONE;
        if (SPEED_UP_PATTERN.matcher(title).find() || PREFIX_SPEED_UP.matcher(title).find() || TRAILING_SPEED.matcher(title).find()) {
            if (title.toLowerCase(Locale.ROOT).contains("slow") || title.toLowerCase(Locale.ROOT).contains("daycore")) {
                speedEdit = SpeedEdit.SLOWED;
            } else {
                speedEdit = SpeedEdit.SPED_UP;
            }
        } else if (SLOWED_PATTERN.matcher(title).find() || PREFIX_SLOWED.matcher(title).find()) {
            speedEdit = SpeedEdit.SLOWED;
        }

        String cleanedTitle = stripNoise(title);
        String cleanedArtist = stripArtistNoise(artist);

        // If title contains " - " / " – " / " — ", try splitting artist & title in both directions
        String[] split = splitDash(cleanedTitle);
        if (split != null) {
            String left = stripNoise(split[0]);
            String right = stripNoise(split[1]);
            // Standard: Left = Artist, Right = Song (e.g. "Selin Geçit & Erol Evgin - Bir de bana sor")
            addArtistVariants(out, left, right, speedEdit);
            // Reversed: Left = Song, Right = Artist (e.g. '"yarım kaldık" - Hidra x Kayra x Karaçalı')
            addArtistVariants(out, right, left, speedEdit);
        }

        addArtistVariants(out, cleanedArtist, cleanedTitle, speedEdit);

        // Also try bare title without channel uploader (useful for fan channels like f3zly / Burako Beats)
        if (!cleanedTitle.isBlank()) {
            out.add(new Candidate("", cleanedTitle, speedEdit));
        }

        return new ArrayList<>(out);
    }

    private static void addArtistVariants(Set<Candidate> out, String artist, String title, SpeedEdit edit) {
        if (title == null || title.isBlank()) return;
        String cleanT = title.trim();
        String cleanA = artist == null ? "" : stripArtistNoise(artist);
        if (!cleanA.isBlank()) {
            out.add(new Candidate(cleanA, cleanT, edit));
            for (String part : splitArtists(cleanA)) {
                if (!part.isBlank() && !part.equalsIgnoreCase(cleanA)) {
                    out.add(new Candidate(part, cleanT, edit));
                }
            }
        } else {
            out.add(new Candidate("", cleanT, edit));
        }
    }

    private static String stripNoise(String s) {
        if (s == null) return "";
        String res = s.trim();
        res = SPEED_UP_PATTERN.matcher(res).replaceAll(" ");
        res = SLOWED_PATTERN.matcher(res).replaceAll(" ");
        res = PREFIX_SPEED_UP.matcher(res).replaceAll("");
        res = PREFIX_SLOWED.matcher(res).replaceAll("");
        res = NOISE_BRACKETS.matcher(res).replaceAll(" ");
        res = TRAILING_LYRICS_PHRASE.matcher(res).replaceAll("");
        res = TRAILING_SPEED.matcher(res).replaceAll("");
        res = FEAT_PATTERN.matcher(res).replaceAll("");
        res = res.replace("\"", "").replace("“", "").replace("”", "").replace("„", "");
        res = res.replaceAll("\\s+", " ").trim();
        return res;
    }

    private static String stripArtistNoise(String s) {
        if (s == null) return "";
        String res = s.trim();
        res = res.replaceAll("(?i)\\s*-\\s*topic$", "");
        res = res.replaceAll("(?i)\\s*(?:official)?\\s*VEVO$", "");
        res = FEAT_PATTERN.matcher(res).replaceAll("");
        return res.replaceAll("\\s+", " ").trim();
    }

    private static List<String> splitArtists(String artist) {
        List<String> list = new ArrayList<>();
        if (artist == null || artist.isBlank()) return list;
        String[] parts = artist.split("(?iu)\\s*(?:,|;|&|\\s+[xX\\u00D7]\\s+|\\s+and\\s+|\\s+ve\\s+)\\s*");
        for (String p : parts) {
            String t = p.trim();
            if (!t.isEmpty()) list.add(t);
        }
        return list;
    }

    private static String[] splitDash(String text) {
        if (text == null) return null;
        for (String sep : new String[] { " - ", " \u2013 ", " \u2014 " }) {
            int idx = text.indexOf(sep);
            if (idx > 0 && idx + sep.length() < text.length()) {
                return new String[] { text.substring(0, idx).trim(), text.substring(idx + sep.length()).trim() };
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Tier 1: ytm-rs Disk Cache Reader
    // -------------------------------------------------------------------------

    private static List<Path> ytmRsDataDirs() {
        List<Path> dirs = new ArrayList<>();
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            dirs.add(Path.of(appData, "ytm-rs", "data"));
            dirs.add(Path.of(appData, "ytm-rs"));
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            dirs.add(Path.of(localAppData, "ytm-rs", "data"));
            dirs.add(Path.of(localAppData, "ytm-rs"));
        }
        return dirs;
    }

    private static String resolveYtmRsVideoId(TrackInfo track) {
        if (track == null || !track.source().toLowerCase(Locale.ROOT).contains("ytm-rs")) {
            return null;
        }
        for (Path dir : ytmRsDataDirs()) {
            Path logFile = dir.resolve("ytm-rs.log");
            if (!Files.isRegularFile(logFile)) continue;
            try {
                byte[] all = Files.readAllBytes(logFile);
                int start = Math.max(0, all.length - 16384);
                String tail = new String(all, start, all.length - start, StandardCharsets.UTF_8);
                String[] lines = tail.split("\\R");
                Pattern vidPat = Pattern.compile("(?:video_id[=:]\\s*|/watch\\?v=|lyrics\\s+cache:\\s*|lyrics\\s+custom:\\s*)([A-Za-z0-9_-]{11})");
                for (int i = lines.length - 1; i >= 0; i--) {
                    Matcher m = vidPat.matcher(lines[i]);
                    if (m.find()) {
                        return m.group(1);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static FetchResult fetchFromYtmRsCache(String videoId) {
        if (videoId == null || videoId.isBlank()) return null;
        for (Path dir : ytmRsDataDirs()) {
            Path[] candidates = new Path[] {
                dir.resolve("lyrics_custom").resolve(videoId + ".json.gz"),
                dir.resolve("lyrics_cache").resolve(videoId + "-1.json.gz"),
                dir.resolve("lyrics_cache").resolve(videoId + "-0.json.gz")
            };
            for (Path p : candidates) {
                if (!Files.isRegularFile(p)) continue;
                FetchResult res = parseYtmRsCacheFile(p);
                if (res != null && res.found()) {
                    return res;
                }
            }
        }
        return null;
    }

    public static FetchResult parseYtmRsCacheFile(Path gzFile) {
        try {
            byte[] compressed = Files.readAllBytes(gzFile);
            String jsonStr;
            try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(compressed));
                 InputStreamReader isr = new InputStreamReader(gis, StandardCharsets.UTF_8)) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[4096];
                int n;
                while ((n = isr.read(buf)) >= 0) {
                    sb.append(buf, 0, n);
                }
                jsonStr = sb.toString();
            }

            JsonObject root = JsonParser.parseString(jsonStr).getAsJsonObject();
            JsonObject setObj = root.has("set") && root.get("set").isJsonObject()
                ? root.getAsJsonObject("set")
                : root;
            if (!setObj.has("sources") || !setObj.get("sources").isJsonArray()) {
                return null;
            }

            JsonArray sources = setObj.getAsJsonArray("sources");
            JsonObject bestSource = null;
            int bestRank = Integer.MAX_VALUE;

            for (JsonElement el : sources) {
                if (!el.isJsonObject()) continue;
                JsonObject src = el.getAsJsonObject();
                String sync = s(src, "sync");
                if ("None".equalsIgnoreCase(sync) || sync.isBlank()) continue;
                String provider = s(src, "provider");
                if (!hasSungLine(src.getAsJsonArray("lines"))) continue;
                int rank = YTM_RS_PROVIDER_ORDER.indexOf(provider);
                if (rank < 0) rank = YTM_RS_PROVIDER_ORDER.size();
                if (rank < bestRank) {
                    bestRank = rank;
                    bestSource = src;
                }
            }

            if (bestSource == null) return null;

            JsonArray arr = bestSource.getAsJsonArray("lines");
            List<LyricLine> lines = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) {
                JsonObject ln = arr.get(i).getAsJsonObject();
                long start = Math.max(0L, ln.has("start") ? ln.get("start").getAsLong() : 0L);
                long dur = ln.has("dur") ? ln.get("dur").getAsLong() : 0L;
                boolean instrumental = ln.has("instrumental") && ln.get("instrumental").getAsBoolean();
                String text = s(ln, "text").trim();

                if (instrumental || text.isEmpty()) {
                    if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) {
                        lines.add(new LyricLine(start, ""));
                    }
                    continue;
                }

                lines.add(new LyricLine(start, text));

                if (dur > 0L && i + 1 < arr.size()) {
                    JsonObject nextObj = arr.get(i + 1).getAsJsonObject();
                    long nextStart = nextObj.has("start") ? nextObj.get("start").getAsLong() : 0L;
                    long endMs = start + dur;
                    if (nextStart - endMs > INSTRUMENTAL_GAP_MS) {
                        lines.add(new LyricLine(endMs, ""));
                    }
                }
            }

            if (lines.isEmpty()) return null;
            String prov = s(bestSource, "provider");
            return new FetchResult(withMelodyGaps(lines), "ytm-rs cache" + (prov.isBlank() ? "" : ": " + prov), true);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean hasSungLine(JsonArray arr) {
        if (arr == null) return false;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject ln = el.getAsJsonObject();
            boolean inst = ln.has("instrumental") && ln.get("instrumental").getAsBoolean();
            String text = s(ln, "text").trim();
            if (!inst && !text.isEmpty()) return true;
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Tier 2A: Better Lyrics Proxy & Unison
    // -------------------------------------------------------------------------

    private static FetchResult fetchBetterLyricsProxy(
        String videoId,
        String song,
        String artist,
        String album,
        long durationMs
    ) {
        if (videoId == null || videoId.isBlank() || song == null || song.isBlank()) return null;
        try {
            StringBuilder form = new StringBuilder();
            appendForm(form, "videoId", videoId);
            appendForm(form, "song", song);
            if (artist != null && !artist.isBlank()) {
                appendForm(form, "artist", artist);
            }
            if (durationMs > 0L) {
                appendForm(form, "duration", String.valueOf(Math.max(1L, Math.round(durationMs / 1000.0))));
            }
            if (album != null && !album.isBlank()) {
                appendForm(form, "album", album);
            }
            appendForm(form, "alwaysFetchMetadata", "false");

            HttpRequest req = HttpRequest.newBuilder(URI.create(LYRICS_PROXY_URL))
                .header("User-Agent", YTM_RS_UA)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(10L))
                .POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8))
                .build();

            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().isBlank()) {
                return null;
            }

            return parseBetterLyricsSse(resp.body(), durationMs);
        } catch (Exception e) {
            return null;
        }
    }

    public static FetchResult parseBetterLyricsSse(String body, long durationMs) {
        List<LyricLine> bestLines = null;
        String bestLabel = "";
        int bestPriority = Integer.MAX_VALUE;

        String[] blocks = body.split("\\r?\\n\\r?\\n");
        for (String block : blocks) {
            String event = "";
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\\r?\\n")) {
                if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5).trim());
                }
            }
            String payload = data.toString();
            if (payload.isEmpty() || "[DONE]".equals(payload) || "metadata".equals(event)) {
                continue;
            }

            try {
                JsonObject obj = JsonParser.parseString(payload).getAsJsonObject();
                String provider = s(obj, "provider");
                if (!obj.has("results") || !obj.get("results").isJsonObject()) continue;
                JsonObject results = obj.getAsJsonObject("results");

                List<LyricLine> parsed = null;
                String label = provider;
                int prio = 99;

                switch (provider) {
                    case "golyrics" -> {
                        String raw = s(results, "lyrics");
                        if (!raw.isBlank()) {
                            String ttml = raw;
                            if (raw.trim().startsWith("{")) {
                                try {
                                    JsonObject inner = JsonParser.parseString(raw).getAsJsonObject();
                                    String t = s(inner, "ttml");
                                    if (!t.isBlank()) ttml = t;
                                } catch (Exception ignored) {
                                }
                            }
                            parsed = parseTtml(ttml, durationMs);
                            label = "Better Lyrics TTML";
                            prio = 1;
                        }
                    }
                    case "binimum" -> {
                        String raw = s(results, "lyrics");
                        if (!raw.isBlank()) {
                            parsed = parseTtml(raw, durationMs);
                            label = "BiniLyrics TTML";
                            prio = 2;
                        }
                    }
                    case "lrclib" -> {
                        String synced = s(results, "synced");
                        if (!synced.isBlank()) {
                            parsed = withMelodyGaps(LrcParser.parse(synced));
                            label = "Better Lyrics / LRCLIB";
                            prio = 3;
                        }
                    }
                    case "kugou" -> {
                        String raw = s(results, "lyrics");
                        if (!raw.isBlank()) {
                            String lrc = raw;
                            if (raw.trim().startsWith("{")) {
                                try {
                                    JsonObject inner = JsonParser.parseString(raw).getAsJsonObject();
                                    String l = s(inner, "lyrics");
                                    if (!l.isBlank()) lrc = l;
                                } catch (Exception ignored) {
                                }
                            }
                            parsed = withMelodyGaps(LrcParser.parse(lrc));
                            label = "KuGou";
                            prio = 4;
                        }
                    }
                    default -> {
                    }
                }

                if (parsed != null && hasNonBlankLine(parsed) && prio < bestPriority) {
                    bestPriority = prio;
                    bestLines = parsed;
                    bestLabel = label;
                }
            } catch (Exception ignored) {
            }
        }

        return bestLines != null ? new FetchResult(bestLines, bestLabel, true) : null;
    }

    private static FetchResult fetchUnison(
        String videoId,
        String song,
        String artist,
        String album,
        long durationMs
    ) {
        if (song == null || song.isBlank()) return null;
        try {
            StringBuilder url = new StringBuilder(UNISON_URL)
                .append("?v=").append(enc(videoId == null ? "" : videoId))
                .append("&song=").append(enc(song))
                .append("&artist=").append(enc(artist == null ? "" : artist))
                .append("&duration=").append(durationMs > 0L ? Math.max(0L, Math.round(durationMs / 1000.0)) : 0L);
            if (album != null && !album.isBlank()) {
                url.append("&album=").append(enc(album));
            }

            HttpRequest req = HttpRequest.newBuilder(URI.create(url.toString()))
                .header("User-Agent", YTM_RS_UA)
                .timeout(Duration.ofSeconds(8L))
                .GET()
                .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().isBlank()) {
                return null;
            }
            JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
            if (!root.has("data") || !root.get("data").isJsonObject()) return null;
            JsonObject data = root.getAsJsonObject("data");
            String format = s(data, "format");
            String lyrics = s(data, "lyrics");
            if (lyrics.isBlank()) return null;

            List<LyricLine> parsed = null;
            if ("ttml".equalsIgnoreCase(format)) {
                parsed = parseTtml(lyrics, durationMs);
            } else if ("lrc".equalsIgnoreCase(format)) {
                parsed = withMelodyGaps(LrcParser.parse(lyrics));
            }
            if (parsed != null && hasNonBlankLine(parsed)) {
                return new FetchResult(parsed, "Unison", true);
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // TTML Parser (NO translations, accurate melody gap clearing)
    // -------------------------------------------------------------------------

    public static List<LyricLine> parseTtml(String xml, long songDurMs) {
        if (xml == null || xml.isBlank()) return List.of();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

            NodeList pNodes = doc.getElementsByTagNameNS("*", "p");
            if (pNodes.getLength() == 0) {
                pNodes = doc.getElementsByTagName("p");
            }

            record RawTtmlLine(long startMs, long endMs, String text) {
            }
            List<RawTtmlLine> raw = new ArrayList<>();

            for (int i = 0; i < pNodes.getLength(); i++) {
                Node node = pNodes.item(i);
                if (!(node instanceof Element el)) continue;
                long beginMs = parseTtmlTime(el.getAttribute("begin"));
                if (beginMs < 0L) continue;
                long endMs = parseTtmlTime(el.getAttribute("end"));
                if (endMs < 0L) {
                    long durAttr = parseTtmlTime(el.getAttribute("dur"));
                    if (durAttr > 0L) endMs = beginMs + durAttr;
                }
                StringBuilder sb = new StringBuilder();
                extractTtmlText(el, sb);
                String text = sb.toString().replaceAll("\\s+", " ").trim();
                if (text.isEmpty()) continue;
                raw.add(new RawTtmlLine(beginMs, endMs, text));
            }

            raw.sort(Comparator.comparingLong(RawTtmlLine::startMs));
            List<LyricLine> out = new ArrayList<>();
            for (int i = 0; i < raw.size(); i++) {
                RawTtmlLine cur = raw.get(i);
                out.add(new LyricLine(cur.startMs(), cur.text()));
                if (cur.endMs() > cur.startMs()) {
                    long nextStart = (i + 1 < raw.size()) ? raw.get(i + 1).startMs() : songDurMs;
                    if (nextStart > cur.endMs() + INSTRUMENTAL_GAP_MS) {
                        out.add(new LyricLine(cur.endMs(), ""));
                    }
                }
            }
            return withMelodyGaps(out);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static void extractTtmlText(Node node, StringBuilder out) {
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            short type = child.getNodeType();
            if (type == Node.TEXT_NODE || type == Node.CDATA_SECTION_NODE) {
                out.append(child.getNodeValue());
            } else if (type == Node.ELEMENT_NODE) {
                Element childEl = (Element) child;
                String role = childEl.getAttribute("ttm:role");
                if (role.isBlank()) {
                    role = childEl.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role");
                }
                // Never include translations or romanizations inside lyric text
                if ("x-translation".equalsIgnoreCase(role) || "x-roman".equalsIgnoreCase(role)) {
                    continue;
                }
                String local = childEl.getLocalName() != null ? childEl.getLocalName() : childEl.getTagName();
                if ("br".equalsIgnoreCase(local)) {
                    out.append(' ');
                    continue;
                }
                extractTtmlText(childEl, out);
            }
        }
    }

    private static long parseTtmlTime(String raw) {
        if (raw == null || raw.isBlank()) return -1L;
        String s = raw.trim();
        try {
            if (s.endsWith("ms")) {
                return Math.round(Double.parseDouble(s.substring(0, s.length() - 2).trim()));
            }
            if (s.endsWith("s")) {
                return Math.round(Double.parseDouble(s.substring(0, s.length() - 1).trim()) * 1000.0);
            }
            String[] parts = s.split(":");
            if (parts.length == 3) {
                long h = Long.parseLong(parts[0]);
                long m = Long.parseLong(parts[1]);
                double sec = Double.parseDouble(parts[2]);
                return Math.round((h * 3600.0 + m * 60.0 + sec) * 1000.0);
            }
            if (parts.length == 2) {
                long m = Long.parseLong(parts[0]);
                double sec = Double.parseDouble(parts[1]);
                return Math.round((m * 60.0 + sec) * 1000.0);
            }
            return Math.round(Double.parseDouble(s) * 1000.0);
        } catch (Exception e) {
            return -1L;
        }
    }

    // -------------------------------------------------------------------------
    // Tier 2B: Smart LRCLIB Search + Speed-Edit Retiming
    // -------------------------------------------------------------------------

    private static FetchResult fetchSmartLrclib(List<Candidate> candidates, long trackDurMs) {
        for (Candidate cand : candidates) {
            if (cand.title().isBlank()) continue;
            try {
                List<String> urls = new ArrayList<>();
                if (!cand.artist().isBlank()) {
                    urls.add(LRCLIB_SEARCH_URL + "?track_name=" + enc(cand.title()) + "&artist_name=" + enc(cand.artist()));
                    urls.add(LRCLIB_SEARCH_URL + "?q=" + enc(cand.artist() + " " + cand.title()));
                } else {
                    urls.add(LRCLIB_SEARCH_URL + "?q=" + enc(cand.title()));
                }

                JsonArray hits = null;
                for (String u : urls) {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(u))
                        .header("User-Agent", YTM_RS_UA)
                        .timeout(Duration.ofSeconds(7L))
                        .GET()
                        .build();
                    HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    if (resp.statusCode() != 200 || resp.body() == null || resp.body().isBlank()) {
                        continue;
                    }
                    JsonElement root = JsonParser.parseString(resp.body());
                    if (root.isJsonArray() && root.getAsJsonArray().size() > 0) {
                        hits = root.getAsJsonArray();
                        break;
                    }
                }
                if (hits == null || hits.size() == 0) continue;

                JsonObject bestHit = null;
                double bestScore = -1.0;
                double chosenRatio = 1.0;

                for (JsonElement el : hits) {
                    if (!el.isJsonObject()) continue;
                    JsonObject hit = el.getAsJsonObject();
                    String synced = s(hit, "syncedLyrics");
                    if (synced.isBlank()) continue;

                    String hitTrack = s(hit, "trackName");
                    String hitArtist = s(hit, "artistName");
                    double hitDurSec = hit.has("duration") && !hit.get("duration").isJsonNull()
                        ? hit.get("duration").getAsDouble()
                        : 0.0;
                    long hitDurMs = Math.round(hitDurSec * 1000.0);

                    double titleSim = similarity(cand.title(), hitTrack);
                    if (titleSim < 0.45) continue;

                    double artistSim = cand.artist().isBlank() ? 0.5 : similarity(cand.artist(), hitArtist);
                    if (!cand.artist().isBlank() && artistSim < 0.30) continue;

                    double ratio = 1.0;
                    if (cand.speedEdit() != SpeedEdit.NONE && trackDurMs > 0L && hitDurMs > 0L) {
                        ratio = (double) trackDurMs / (double) hitDurMs;
                        boolean validSpeed = (cand.speedEdit() == SpeedEdit.SPED_UP && ratio >= 0.50 && ratio <= 0.98)
                            || (cand.speedEdit() == SpeedEdit.SLOWED && ratio >= 1.02 && ratio <= 2.00);
                        if (!validSpeed) continue;
                    } else if (trackDurMs > 0L && hitDurMs > 0L) {
                        if (Math.abs(hitDurMs - trackDurMs) > 6000L) continue;
                    }

                    double score = titleSim * 2.0 + artistSim;
                    if (score > bestScore) {
                        bestScore = score;
                        bestHit = hit;
                        chosenRatio = ratio;
                    }
                }

                if (bestHit != null) {
                    List<LyricLine> parsed = LrcParser.parse(s(bestHit, "syncedLyrics"));
                    if (parsed != null && hasNonBlankLine(parsed)) {
                        if (cand.speedEdit() != SpeedEdit.NONE && Math.abs(chosenRatio - 1.0) > 0.02) {
                            List<LyricLine> retimed = new ArrayList<>(parsed.size());
                            for (LyricLine ln : parsed) {
                                retimed.add(new LyricLine(Math.round(ln.timestampMs() * chosenRatio), ln.text()));
                            }
                            String label = String.format(Locale.ROOT, "LRCLIB retimed %.2fx", 1.0 / chosenRatio);
                            return new FetchResult(withMelodyGaps(retimed), label, true);
                        }
                        return new FetchResult(withMelodyGaps(parsed), "LRCLIB", true);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static double similarity(String a, String b) {
        String na = normalizeForSim(a);
        String nb = normalizeForSim(b);
        if (na.isEmpty() || nb.isEmpty()) return 0.0;
        if (na.equals(nb)) return 1.0;
        if (na.contains(nb) || nb.contains(na)) return 0.85;
        String[] ta = na.split(" ");
        String[] tb = nb.split(" ");
        int matches = 0;
        for (String wa : ta) {
            for (String wb : tb) {
                if (wa.equals(wb)) {
                    matches++;
                    break;
                }
            }
        }
        return (2.0 * matches) / (ta.length + tb.length);
    }

    private static String normalizeForSim(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
            .replace('ı', 'i')
            .replace('İ', 'i')
            .replace('ğ', 'g')
            .replace('ü', 'u')
            .replace('ş', 's')
            .replace('ö', 'o')
            .replace('ç', 'c')
            .replaceAll("[^\\p{L}\\p{N}]+", " ")
            .trim();
    }

    // -------------------------------------------------------------------------
    // Tier 3: YouTube / Google Auto-Captions (CC / ASR)
    // -------------------------------------------------------------------------

    private static String searchYouTubeVideoId(List<Candidate> candidates, TrackInfo track) {
        String query;
        if (!candidates.isEmpty()) {
            Candidate top = candidates.get(0);
            query = top.artist().isBlank() ? top.title() : (top.artist() + " " + top.title());
        } else {
            query = track.artist().isBlank() ? track.title() : (track.artist() + " " + track.title());
        }
        if (query.isBlank()) return null;
        try {
            JsonObject client = new JsonObject();
            client.addProperty("clientName", "WEB");
            client.addProperty("clientVersion", "2.20250101.00.00");
            client.addProperty("hl", "tr");
            client.addProperty("gl", "TR");
            JsonObject context = new JsonObject();
            context.add("client", client);
            JsonObject payload = new JsonObject();
            payload.add("context", context);
            payload.addProperty("query", query);

            HttpRequest req = HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/search?prettyPrint=false"))
                .header("User-Agent", YOUTUBE_UA)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(6L))
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200 || resp.body() == null) return null;
            Matcher m = VIDEO_ID_PATTERN.matcher(resp.body());
            return m.find() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static FetchResult fetchYouTubeCaptions(String videoId) {
        if (videoId == null || videoId.isBlank()) return null;
        try {
            JsonArray tracks = null;
            String defaultAudioLang = "";

            // Primary: fast Innertube ANDROID player API
            try {
                JsonObject client = new JsonObject();
                client.addProperty("clientName", "ANDROID");
                client.addProperty("clientVersion", "20.10.38");
                client.addProperty("hl", "tr");
                client.addProperty("gl", "TR");
                JsonObject context = new JsonObject();
                context.add("client", client);
                JsonObject payload = new JsonObject();
                payload.add("context", context);
                payload.addProperty("videoId", videoId);

                HttpRequest req = HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/player?prettyPrint=false"))
                    .header("User-Agent", "com.google.android.youtube/20.10.38 (Linux; U; Android 14)")
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(7L))
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                    .build();
                HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() == 200 && resp.body() != null && !resp.body().isBlank()) {
                    JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
                    if (root.has("captions") && root.get("captions").isJsonObject()) {
                        JsonObject cap = root.getAsJsonObject("captions");
                        if (cap.has("playerCaptionsTracklistRenderer") && cap.get("playerCaptionsTracklistRenderer").isJsonObject()) {
                            JsonObject renderer = cap.getAsJsonObject("playerCaptionsTracklistRenderer");
                            if (renderer.has("captionTracks") && renderer.get("captionTracks").isJsonArray()) {
                                tracks = renderer.getAsJsonArray("captionTracks");
                            }
                        }
                    }
                    if (root.has("videoDetails") && root.get("videoDetails").isJsonObject()) {
                        defaultAudioLang = s(root.getAsJsonObject("videoDetails"), "defaultAudioLanguage");
                    }
                }
            } catch (Exception ignored) {
            }

            // Fallback: watch page HTML if Innertube returned no tracks
            if (tracks == null || tracks.size() == 0) {
                HttpRequest watchReq = HttpRequest.newBuilder(URI.create("https://www.youtube.com/watch?v=" + enc(videoId)))
                    .header("User-Agent", YOUTUBE_UA)
                    .header("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.8")
                    .timeout(Duration.ofSeconds(7L))
                    .GET()
                    .build();
                HttpResponse<String> watchResp = HTTP.send(watchReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (watchResp.statusCode() == 200 && watchResp.body() != null) {
                    String html = watchResp.body();
                    tracks = extractCaptionTracks(html);
                    Matcher langMatcher = Pattern.compile("\"defaultAudioLanguage\":\"([^\"]+)\"").matcher(html);
                    if (langMatcher.find()) {
                        defaultAudioLang = langMatcher.group(1);
                    }
                }
            }

            if (tracks == null || tracks.size() == 0) return null;

            JsonObject chosen = pickBestCaptionTrack(tracks, defaultAudioLang);
            if (chosen == null) return null;

            String baseUrl = s(chosen, "baseUrl").replace("\\u0026", "&");
            if (baseUrl.isBlank()) return null;

            String jsonUrl = baseUrl.matches(".*[?&]fmt=[^&]*.*")
                ? baseUrl.replaceAll("([?&])fmt=[^&]*", "$1fmt=json3")
                : (baseUrl + (baseUrl.contains("?") ? "&" : "?") + "fmt=json3");
            HttpRequest capReq = HttpRequest.newBuilder(URI.create(jsonUrl))
                .header("User-Agent", "com.google.android.youtube/20.10.38 (Linux; U; Android 14)")
                .timeout(Duration.ofSeconds(7L))
                .GET()
                .build();
            HttpResponse<String> capResp = HTTP.send(capReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (capResp.statusCode() != 200 || capResp.body() == null || capResp.body().isBlank()) return null;

            List<LyricLine> lines = parseJson3Captions(capResp.body());
            if (!hasNonBlankLine(lines)) return null;

            String kind = s(chosen, "kind");
            String lang = s(chosen, "languageCode");
            String label = ("asr".equalsIgnoreCase(kind) ? "YouTube Auto CC" : "YouTube CC")
                + (lang.isBlank() ? "" : " " + lang);
            return new FetchResult(lines, label, true);
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonArray extractCaptionTracks(String html) {
        int idx = html.indexOf("\"captionTracks\":");
        if (idx < 0) return null;
        int start = html.indexOf('[', idx);
        if (start < 0) return null;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (esc) {
                esc = false;
                continue;
            }
            if (c == '\\' && inStr) {
                esc = true;
                continue;
            }
            if (c == '"') {
                inStr = !inStr;
                continue;
            }
            if (!inStr) {
                if (c == '[') depth++;
                else if (c == ']') {
                    depth--;
                    if (depth == 0) {
                        String arrStr = html.substring(start, i + 1);
                        try {
                            return JsonParser.parseString(arrStr).getAsJsonArray();
                        } catch (Exception e) {
                            return null;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static JsonObject pickBestCaptionTrack(JsonArray tracks, String defaultAudioLang) {
        JsonObject asr = null;
        for (JsonElement el : tracks) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            if ("asr".equalsIgnoreCase(s(obj, "kind"))) {
                asr = obj;
                break;
            }
        }

        String rawOrig = (asr != null && !s(asr, "languageCode").isBlank())
            ? s(asr, "languageCode")
            : defaultAudioLang;
        String origBase = baseLang(rawOrig);

        if (!origBase.isEmpty()) {
            for (JsonElement el : tracks) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                if (!"asr".equalsIgnoreCase(s(obj, "kind")) && baseLang(s(obj, "languageCode")).equals(origBase)) {
                    return obj;
                }
            }
            for (JsonElement el : tracks) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                if ("asr".equalsIgnoreCase(s(obj, "kind")) && baseLang(s(obj, "languageCode")).equals(origBase)) {
                    return obj;
                }
            }
        }
        if (asr != null) return asr;
        for (JsonElement el : tracks) {
            if (el.isJsonObject()) return el.getAsJsonObject();
        }
        return null;
    }

    private static String baseLang(String code) {
        if (code == null || code.isBlank()) return "";
        int dash = code.indexOf('-');
        String base = dash > 0 ? code.substring(0, dash) : code;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private static List<LyricLine> parseJson3Captions(String raw) {
        try {
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            if (!root.has("events") || !root.get("events").isJsonArray()) return List.of();
            JsonArray events = root.getAsJsonArray("events");

            record Ev(long start, long dur, String text) {
            }
            List<Ev> items = new ArrayList<>();
            for (JsonElement el : events) {
                if (!el.isJsonObject()) continue;
                JsonObject ev = el.getAsJsonObject();
                if (!ev.has("tStartMs") || !ev.has("segs") || !ev.get("segs").isJsonArray()) continue;
                long start = Math.max(0L, ev.get("tStartMs").getAsLong());
                long dur = ev.has("dDurationMs") ? Math.max(0L, ev.get("dDurationMs").getAsLong()) : 0L;
                StringBuilder sb = new StringBuilder();
                for (JsonElement segEl : ev.getAsJsonArray("segs")) {
                    if (segEl.isJsonObject()) {
                        sb.append(s(segEl.getAsJsonObject(), "utf8"));
                    }
                }
                String text = sb.toString().replaceAll("\\R+", " ").replaceAll("\\s+", " ").trim();
                if (text.isEmpty()) continue;
                items.add(new Ev(start, dur, text));
            }

            items.sort(Comparator.comparingLong(Ev::start));
            List<LyricLine> out = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                Ev cur = items.get(i);
                LyricLine prev = out.isEmpty() ? null : out.get(out.size() - 1);
                if (prev != null && prev.text().equals(cur.text())) continue;
                out.add(new LyricLine(cur.start(), cur.text()));
                if (cur.dur() > 0L && i + 1 < items.size()) {
                    long end = cur.start() + cur.dur();
                    long nextStart = items.get(i + 1).start();
                    if (nextStart - end > INSTRUMENTAL_GAP_MS) {
                        out.add(new LyricLine(end, ""));
                    }
                }
            }
            return withMelodyGaps(out);
        } catch (Exception e) {
            return List.of();
        }
    }

    // -------------------------------------------------------------------------
    // Shared Melody / Instrumental Gap Post-Processor
    // -------------------------------------------------------------------------

    public static List<LyricLine> withMelodyGaps(List<LyricLine> input) {
        if (input == null || input.isEmpty()) return CollectionsOrEmpty(input);
        List<LyricLine> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingLong(LyricLine::timestampMs));

        List<LyricLine> out = new ArrayList<>(sorted.size() + 4);
        for (int i = 0; i < sorted.size(); i++) {
            LyricLine cur = sorted.get(i);
            out.add(cur);
            if (cur.isBlank() || i + 1 >= sorted.size()) continue;
            LyricLine next = sorted.get(i + 1);
            if (next.isBlank()) continue;
            long gap = next.timestampMs() - cur.timestampMs();
            if (gap > LRC_MELODY_GAP_THRESHOLD_MS) {
                out.add(new LyricLine(cur.timestampMs() + LRC_MELODY_CLEAR_DELAY_MS, ""));
            }
        }
        return out;
    }

    private static List<LyricLine> CollectionsOrEmpty(List<LyricLine> input) {
        return input == null ? List.of() : input;
    }

    private static boolean hasNonBlankLine(List<LyricLine> lines) {
        if (lines == null) return false;
        for (LyricLine l : lines) {
            if (l != null && !l.isBlank()) return true;
        }
        return false;
    }

    private static void appendForm(StringBuilder sb, String key, String value) {
        if (sb.length() > 0) sb.append('&');
        sb.append(enc(key)).append('=').append(enc(value));
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String s(JsonObject obj, String key) {
        if (obj != null && obj.has(key)) {
            JsonElement el = obj.get(key);
            if (el != null && !el.isJsonNull()) {
                return el.getAsString();
            }
        }
        return "";
    }
}
