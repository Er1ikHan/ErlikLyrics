package com.lyricsplus.media;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lyricsplus.LyricsPlus;
import com.lyricsplus.diag.Diag;
import com.lyricsplus.lyrics.LrclibClient;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.ptr.IntByReference;
import java.io.BufferedReader;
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
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public final class WindowsMediaSessionProvider implements MediaProvider {
    private static final byte VK_NEXT = (byte) 0xB0;
    private static final byte VK_PREV = (byte) 0xB1;
    private static final byte VK_PLAY_PAUSE = (byte) 0xB3;

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5L))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private static final String BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0 Safari/537.36";

    private static final String SCRIPT = """
        $ErrorActionPreference = 'SilentlyContinue'
        [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
        Add-Type -AssemblyName System.Runtime.WindowsRuntime
        $asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
        function Await($op, $type) {
            if (-not $op) { return $null }
            try { $t = $asTaskGeneric.MakeGenericMethod($type).Invoke($null, @($op)); if ($t.Wait(1500)) { return $t.Result } } catch {}
            return $null
        }
        [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media, ContentType = WindowsRuntime] | Out-Null
        [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime] | Out-Null
        $mgrType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]
        $propType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties]
        $mgr = Await ($mgrType::RequestAsync()) $mgrType
        if (-not $mgr) { [Console]::Out.WriteLine('LP|UNAVAILABLE'); exit 1 }
        function Clean($s) { if (-not $s) { return '' }; return (($s -replace '[|]', '/') -replace '[\\r\\n]', ' ').Trim() }
        $lastKey = ''; $haveArt = $false; $tries = 0; $nextTry = [DateTime]::UtcNow
        while ($true) {
            try {
                $pick = $null; $pickInfo = $null
                $cands = @()
                $cur = $mgr.GetCurrentSession(); if ($cur) { $cands += $cur }
                foreach ($s in $mgr.GetSessions()) { $cands += $s }
                foreach ($s in $cands) {
                    $i = $s.GetPlaybackInfo()
                    if ($i -and $i.PlaybackStatus.ToString() -eq 'Playing') { $pick = $s; $pickInfo = $i; break }
                }
                if (-not $pick -and $cur) { $pick = $cur; $pickInfo = $cur.GetPlaybackInfo() }
                if ($pick) {
                    $m = Await ($pick.TryGetMediaPropertiesAsync()) $propType
                    if ($m -and $m.Title) {
                        $tl = $pick.GetTimelineProperties()
                        $status = if ($pickInfo) { $pickInfo.PlaybackStatus.ToString() } else { 'Unknown' }
                        $rate = 1.0; if ($pickInfo -and $pickInfo.PlaybackRate) { $rate = [double]$pickInfo.PlaybackRate }
                        $pos = 0; $dur = 0
                        if ($tl) {
                            $pos = $tl.Position.TotalMilliseconds
                            if ($status -eq 'Playing' -and $tl.LastUpdatedTime.Year -gt 2000) {
                                $el = ([DateTimeOffset]::Now - $tl.LastUpdatedTime).TotalMilliseconds
                                if ($el -gt 0 -and $el -lt 21600000) { $pos += $el * $rate }
                            }
                            $dur = ($tl.EndTime - $tl.StartTime).TotalMilliseconds
                        }
                        $app = Clean $pick.SourceAppUserModelId
                        $artist = Clean $m.Artist; $title = Clean $m.Title; $album = Clean $m.AlbumTitle
                        [Console]::Out.WriteLine("LP|$status|$([long]$pos)|$([long]$dur)|$app|$artist|$title|$album")
                        $key = "$artist|$title"
                        if ($key -ne $lastKey) { $lastKey = $key; $haveArt = $false; $tries = 0; $nextTry = [DateTime]::UtcNow }
                        # Spotify often sets the title first and the thumbnail a moment later, so keep trying for a while
                        if (-not $haveArt -and $tries -lt 15 -and [DateTime]::UtcNow -ge $nextTry) {
                            $tries++; $nextTry = [DateTime]::UtcNow.AddMilliseconds(1000)
                            try {
                                if ($m.Thumbnail) {
                                    $ras = Await ($m.Thumbnail.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType])
                                    if ($ras) {
                                        $st = [System.IO.WindowsRuntimeStreamExtensions]::AsStreamForRead($ras)
                                        $ms = New-Object System.IO.MemoryStream
                                        $st.CopyTo($ms)
                                        if ($ms.Length -gt 0 -and $ms.Length -lt 4000000) { [Console]::Out.WriteLine('ART|' + [Convert]::ToBase64String($ms.ToArray())); $haveArt = $true }
                                        $st.Dispose(); $ms.Dispose()
                                    }
                                }
                            } catch {}
                        }
                    } else { [Console]::Out.WriteLine('LP|NONE') }
                } else { [Console]::Out.WriteLine('LP|NONE'); $lastKey = '' }
                [Console]::Out.Flush()
            } catch {}
            Start-Sleep -Milliseconds 250
        }
        """;

    interface User32Media extends Library {
        User32Media INSTANCE = Native.load("user32", User32Media.class);

        void keybd_event(byte bVk, byte bScan, int dwFlags, int dwExtraInfo);
    }

    private final AtomicReference<TrackInfo> track = new AtomicReference<>();
    private volatile boolean running;
    private volatile Process process;
    private Thread gsmtcThread;
    private Thread scanThread;
    private volatile long lastGsmtc;
    private volatile long lastAlive;
    private volatile boolean gsmtcAvailable = true;
    private volatile String key = "";
    private volatile byte[] art;
    private volatile String artUrl;
    private volatile String extraAlbum = "";
    private volatile long extraDuration;
    private volatile long scanStart;
    private final Map<Integer, String> exeCache = new HashMap<>();

    public WindowsMediaSessionProvider() {
    }

    @Override
    public String name() {
        return "Windows";
    }

    @Override
    public boolean canControl() {
        return true;
    }

    @Override
    public void init() {
        if (this.running) return;
        this.running = true;

        this.gsmtcThread = new Thread(this::gsmtcLoop, "LyricsPlus-GSMTC");
        this.gsmtcThread.setDaemon(true);
        this.gsmtcThread.start();

        this.scanThread = new Thread(() -> {
            while (this.running) {
                try {
                    if (!this.gsmtcAvailable || System.currentTimeMillis() - this.lastAlive > 5000L) {
                        scanWindows();
                    }
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable ignored) {
                }
            }
        }, "LyricsPlus-WindowScan");
        this.scanThread.setDaemon(true);
        this.scanThread.start();
    }

    private void gsmtcLoop() {
        Path scriptFile;
        try {
            Path dir = LyricsPlus.platform().configDir().resolve("lyricsplus");
            Files.createDirectories(dir);
            scriptFile = dir.resolve("gsmtc_bridge_v4b.ps1");
            Files.writeString(scriptFile, SCRIPT, StandardCharsets.UTF_8);
        } catch (Exception e) {
            this.gsmtcAvailable = false;
            return;
        }

        int quickFails = 0;
        while (this.running && quickFails < 6) {
            long start = System.currentTimeMillis();
            try {
                ProcessBuilder pb = new ProcessBuilder(
                    "powershell.exe",
                    "-NoLogo",
                    "-NoProfile",
                    "-NonInteractive",
                    "-ExecutionPolicy",
                    "Bypass",
                    "-WindowStyle",
                    "Hidden",
                    "-File",
                    scriptFile.toString()
                );
                pb.redirectErrorStream(true);
                this.process = pb.start();
                try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(this.process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (this.running && (line = reader.readLine()) != null) {
                        handleLine(line.trim());
                    }
                }
            } catch (Throwable t) {
                Diag.error("media", t);
            } finally {
                Process proc = this.process;
                if (proc != null) {
                    proc.destroyForcibly();
                }
                this.process = null;
            }

            quickFails = (System.currentTimeMillis() - start < 10000L) ? quickFails + 1 : 0;
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException e) {
                return;
            }
        }
        this.gsmtcAvailable = false;
    }

    private void handleLine(String line) {
        if (line.startsWith("ART|")) {
            try {
                byte[] decoded = Base64.getDecoder().decode(line.substring(4));
                if (decoded.length > 0) {
                    this.art = decoded;
                    this.artUrl = null;
                    republish();
                    Diag.log("cover: the player sent a thumbnail (" + (decoded.length / 1024) + " KB)");
                }
            } catch (Exception ignored) {
            }
            return;
        }

        if (!line.startsWith("LP|")) {
            return;
        }

        this.lastAlive = System.currentTimeMillis();
        String[] parts = line.split("\\|", -1);
        if (parts.length < 2) {
            return;
        }

        if ("UNAVAILABLE".equals(parts[1])) {
            this.gsmtcAvailable = false;
            Diag.set("media", "Windows media session not available, using window titles");
            return;
        }

        if ("NONE".equals(parts[1])) {
            if (System.currentTimeMillis() - this.lastGsmtc > 1500L
                && "GSMTC".equals(sourceOf(this.track.get()))) {
                this.track.set(null);
            }
            return;
        }

        if (parts.length < 8) {
            return;
        }

        String status = parts[1];
        long posMs = parse(parts[2]);
        long durMs = parse(parts[3]);
        String app = prettyApp(parts[4]);
        String artist = parts[5];
        String title = parts[6];
        String album = parts[7];
        if (title.isBlank()) {
            return;
        }

        this.lastGsmtc = System.currentTimeMillis();
        onTrack(title, artist, album, durMs, posMs, "Playing".equalsIgnoreCase(status), "GSMTC:" + app);
    }

    private static String sourceOf(TrackInfo info) {
        if (info == null) return "";
        String src = info.source();
        return src.startsWith("GSMTC") ? "GSMTC" : src;
    }

    private synchronized void onTrack(
        String title,
        String artist,
        String album,
        long durationMs,
        long positionMs,
        boolean playing,
        String source
    ) {
        String newKey = (artist + "\0" + title).toLowerCase();
        if (!newKey.equals(this.key)) {
            this.key = newKey;
            this.art = null;
            this.artUrl = null;
            this.extraAlbum = "";
            this.extraDuration = 0L;
            this.scanStart = System.currentTimeMillis() - positionMs;

            String expectedKey = newKey;
            Diag.set("cover", "waiting for the player's thumbnail");
            Thread artThread = new Thread(() -> {
                long[] delays = new long[] { 1500L, 5000L, 15000L, 45000L };
                for (long delay : delays) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!expectedKey.equals(this.key) || this.art != null) {
                        return;
                    }
                    lookupOnline(title, artist, expectedKey);
                    if (this.art != null) {
                        return;
                    }
                }
                if (expectedKey.equals(this.key) && this.art == null) {
                    Diag.set("cover", "no cover found (player sent none, Deezer/iTunes had none)");
                }
            }, "LyricsPlus-ArtLookup");
            artThread.setDaemon(true);
            artThread.start();
        }

        long finalDur = durationMs > 0L ? durationMs : this.extraDuration;
        String finalAlbum = album.isBlank() ? this.extraAlbum : album;
        long clampedPos = finalDur > 0L ? Math.min(positionMs, finalDur) : positionMs;

        this.track.set(new TrackInfo(
            title,
            artist,
            finalAlbum,
            finalDur,
            clampedPos,
            playing,
            this.art,
            this.artUrl,
            System.currentTimeMillis(),
            source
        ));
    }

    private void republish() {
        TrackInfo current = this.track.get();
        if (current != null) {
            long dur = current.durationMs() > 0L ? current.durationMs() : this.extraDuration;
            this.track.set(current.withArt(this.art, this.artUrl, this.extraAlbum, dur));
        }
    }

    private void lookupOnline(String title, String artist, String expectedKey) {
        String cleanTitle = LrclibClient.cleanTitle(title);
        String cleanArtist = LrclibClient.cleanArtist(artist);
        String basicQuery = cleanArtist.isBlank() ? cleanTitle : (cleanArtist + " " + cleanTitle);
        String strictQuery = cleanArtist.isBlank()
            ? basicQuery
            : ("artist:\"" + cleanArtist + "\" track:\"" + cleanTitle + "\"");

        try {
            JsonObject obj = JsonParser.parseString(
                get("https://api.deezer.com/search?limit=1&q=" + enc(strictQuery))
            ).getAsJsonObject();
            JsonArray data = obj.getAsJsonArray("data");
            if ((data == null || data.size() == 0) && !strictQuery.equals(basicQuery)) {
                obj = JsonParser.parseString(
                    get("https://api.deezer.com/search?limit=1&q=" + enc(basicQuery))
                ).getAsJsonObject();
                data = obj.getAsJsonArray("data");
            }
            if (data != null && data.size() > 0) {
                JsonObject hit = data.get(0).getAsJsonObject();
                if (hit.has("duration")) {
                    this.extraDuration = hit.get("duration").getAsLong() * 1000L;
                }
                JsonObject alb = hit.getAsJsonObject("album");
                if (alb != null) {
                    if (alb.has("title")) {
                        this.extraAlbum = alb.get("title").getAsString();
                    }
                    String cover = (alb.has("cover_big") && !alb.get("cover_big").isJsonNull())
                        ? alb.get("cover_big").getAsString()
                        : null;
                    if (cover != null && expectedKey.equals(this.key) && this.art == null) {
                        downloadArt(cover, expectedKey);
                        return;
                    }
                }
            }
        } catch (Exception e) {
            Diag.log("cover: Deezer lookup failed: " + String.valueOf(e));
        }

        try {
            JsonObject obj = JsonParser.parseString(
                get("https://itunes.apple.com/search?entity=song&limit=1&term=" + enc(basicQuery))
            ).getAsJsonObject();
            JsonArray results = obj.getAsJsonArray("results");
            if (results != null && results.size() > 0) {
                JsonObject hit = results.get(0).getAsJsonObject();
                if (hit.has("trackTimeMillis")) {
                    this.extraDuration = hit.get("trackTimeMillis").getAsLong();
                }
                if (hit.has("collectionName")) {
                    this.extraAlbum = hit.get("collectionName").getAsString();
                }
                if (hit.has("artworkUrl100") && expectedKey.equals(this.key) && this.art == null) {
                    String cover = hit.get("artworkUrl100").getAsString().replace("100x100bb", "600x600bb");
                    downloadArt(cover, expectedKey);
                }
            }
        } catch (Exception e) {
            Diag.log("cover: iTunes lookup failed: " + String.valueOf(e));
        }
    }

    private void downloadArt(String url, String expectedKey) {
        try {
            HttpResponse<byte[]> resp = HTTP.send(
                HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", BROWSER_UA)
                    .timeout(Duration.ofSeconds(8L))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray()
            );
            if (resp.statusCode() == 200 && resp.body().length > 0) {
                if (expectedKey.equals(this.key) && this.art == null) {
                    this.art = resp.body();
                    this.artUrl = url;
                    republish();
                    Diag.log("cover: downloaded " + (resp.body().length / 1024) + " KB from " + url);
                }
            } else {
                Diag.log("cover: download answered HTTP " + resp.statusCode());
            }
        } catch (Exception e) {
            Diag.log("cover: download failed: " + String.valueOf(e));
        }
    }

    private static String get(String url) throws Exception {
        HttpResponse<String> resp = HTTP.send(
            HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", BROWSER_UA)
                .timeout(Duration.ofSeconds(6L))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
        return resp.body();
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private void scanWindows() {
        AtomicReference<String[]> found = new AtomicReference<>();
        User32.INSTANCE.EnumWindows((hwnd, pointer) -> {
            if (!User32.INSTANCE.IsWindowVisible(hwnd)) {
                return true;
            }
            char[] buf = new char[512];
            int len = User32.INSTANCE.GetWindowText(hwnd, buf, buf.length);
            if (len <= 0) {
                return true;
            }
            String title = new String(buf, 0, len).trim();
            IntByReference pidRef = new IntByReference();
            User32.INSTANCE.GetWindowThreadProcessId(hwnd, pidRef);
            String exe = this.exeCache.computeIfAbsent(pidRef.getValue(), pid ->
                ProcessHandle.of(pid.intValue())
                    .flatMap(ph -> ph.info().command())
                    .map(cmd -> cmd.substring(cmd.lastIndexOf('\\') + 1).toLowerCase())
                    .orElse("")
            );
            String[] parsed = parseWindowTitle(exe, title);
            if (parsed != null) {
                found.set(parsed);
                return false;
            }
            return true;
        }, null);

        if (this.exeCache.size() > 512) {
            this.exeCache.clear();
        }

        String[] match = found.get();
        if (match != null) {
            String newKey = (match[1] + "\0" + match[0]).toLowerCase();
            long pos = newKey.equals(this.key) ? (System.currentTimeMillis() - this.scanStart) : 0L;
            onTrack(match[0], match[1], "", 0L, pos, true, "Window:" + match[2]);
        } else if (!"GSMTC".equals(sourceOf(this.track.get()))) {
            this.track.set(null);
        }
    }

    static String[] parseWindowTitle(String exe, String title) {
        if (exe == null || title == null) return null;

        if ("spotify.exe".equals(exe)) {
            if (title.contains(" - ") && !title.toLowerCase().startsWith("spotify")) {
                String[] parts = title.split(" - ", 2);
                return new String[] { parts[1].trim(), parts[0].trim(), "Spotify" };
            }
            return null;
        }

        if ("ytm-rs.exe".equals(exe) && title.contains(" - ") && !"yt music".equalsIgnoreCase(title)) {
            String stripped = title.replaceFirst("\\s+[-\u2013|]\\s+(?:YT Music|YouTube Music)$", "").trim();
            if (stripped.contains(" - ")) {
                String[] parts = stripped.split(" - ", 2);
                return new String[] { parts[0].trim(), parts[1].trim(), "ytm-rs" };
            }
        }

        boolean isBrowser = exe.matches("(chrome|msedge|brave|firefox|opera|vivaldi|arc|thorium|floorp|zen)\\.exe");
        boolean isYtmDesktop = exe.contains("youtube") || exe.contains("ytmusic") || "electron.exe".equals(exe);

        if (isBrowser || isYtmDesktop) {
            String site = null;
            String raw = null;
            String matchedSuffix = null;

            String[] ytmSuffixes = new String[] { " - YouTube Music", " \u2013 YouTube Music", " | YouTube Music" };
            for (String suffix : ytmSuffixes) {
                int idx = title.indexOf(suffix);
                if (idx > 0) {
                    raw = title.substring(0, idx);
                    site = "YouTube Music";
                    matchedSuffix = suffix;
                    break;
                }
            }

            if (raw == null) {
                String[] ytSuffixes = new String[] { " - YouTube", " \u2013 YouTube", " | YouTube" };
                for (String suffix : ytSuffixes) {
                    int idx = title.indexOf(suffix);
                    if (idx > 0) {
                        raw = title.substring(0, idx).replaceFirst("^\\(\\d+\\)\\s+", "");
                        site = "YouTube";
                        matchedSuffix = suffix;
                        break;
                    }
                }
            }

            if (raw == null) {
                String[] scSuffixes = new String[] { " | SoundCloud", " - SoundCloud" };
                for (String suffix : scSuffixes) {
                    int idx = title.indexOf(suffix);
                    if (idx > 0) {
                        raw = title.substring(0, idx);
                        site = "SoundCloud";
                        matchedSuffix = suffix;
                        break;
                    }
                }
            }

            if (raw == null) {
                return null;
            }

            raw = raw.trim();
            if (raw.contains(" \u2022 ")) {
                String[] parts = raw.split(" \u2022 ", 2);
                return new String[] { parts[0].trim(), parts[1].trim(), site };
            }
            if (raw.contains(" by ") && "SoundCloud".equals(site)) {
                String[] parts = raw.split(" by ", 2);
                return new String[] { parts[0].trim(), parts[1].trim(), site };
            }
            if (raw.contains(" - ")) {
                String[] parts = raw.split(" - ", 2);
                if (" | YouTube Music".equals(matchedSuffix)) {
                    // YouTube Music Desktop formats window titles as "<Title> - <Artist> | YouTube Music"
                    return new String[] { parts[0].trim(), parts[1].trim(), site };
                }
                return new String[] { parts[1].trim(), parts[0].trim(), site };
            }
            return raw.isBlank() ? null : new String[] { raw, "", site };
        }

        if ("applemusic.exe".equals(exe) && title.contains(" - ") && !"apple music".equalsIgnoreCase(title)) {
            String[] parts = title.split(" - ", 2);
            return new String[] { parts[0].trim(), parts[1].trim(), "Apple Music" };
        }

        return null;
    }

    private static String prettyApp(String appId) {
        if (appId == null) return "";
        String lower = appId.toLowerCase();
        if (lower.contains("ytm-rs") || lower.contains("ytm_rs")) return "ytm-rs";
        if (lower.contains("spotify")) return "Spotify";
        if (lower.contains("ytmusic") || lower.contains("youtube music") || lower.contains("youtube-music")) return "YouTube Music";
        if (lower.contains("youtube")) return "YouTube";
        if (lower.contains("chrome")) return "Chrome";
        if (lower.contains("msedge") || lower.contains("edge")) return "Edge";
        if (lower.contains("firefox")) return "Firefox";
        if (lower.contains("opera")) return "Opera";
        if (lower.contains("brave")) return "Brave";
        if (lower.contains("applemusic") || lower.contains("apple")) return "Apple Music";
        if (lower.contains("zune") || lower.contains("media")) return "Media Player";
        if (lower.contains("tidal")) return "TIDAL";
        if (lower.contains("deezer")) return "Deezer";
        if (lower.contains("vlc")) return "VLC";
        if (lower.contains("foobar")) return "foobar2000";
        if (lower.contains("musicbee")) return "MusicBee";

        int bang = appId.indexOf('!');
        String base = bang > 0 ? appId.substring(0, bang) : appId;
        base = base.replaceAll("(?i)\\.exe$", "");
        return base.length() > 18 ? base.substring(0, 18) : base;
    }

    private static long parse(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    public boolean gsmtcAvailable() {
        return this.gsmtcAvailable;
    }

    @Override
    public TrackInfo poll() {
        return this.track.get();
    }

    @Override
    public void playPause() {
        key(VK_PLAY_PAUSE);
    }

    @Override
    public void next() {
        key(VK_NEXT);
    }

    @Override
    public void previous() {
        key(VK_PREV);
    }

    private static void key(byte vk) {
        Thread t = new Thread(() -> {
            try {
                User32Media.INSTANCE.keybd_event(vk, (byte) 0, 0, 0);
                Thread.sleep(15L);
                User32Media.INSTANCE.keybd_event(vk, (byte) 0, 2, 0);
            } catch (Throwable ignored) {
            }
        }, "LyricsPlus-MediaKey");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() {
        this.running = false;
        Process proc = this.process;
        if (proc != null) {
            proc.descendants().forEach(ProcessHandle::destroyForcibly);
            proc.destroyForcibly();
        }
        if (this.gsmtcThread != null) {
            this.gsmtcThread.interrupt();
        }
        if (this.scanThread != null) {
            this.scanThread.interrupt();
        }
    }
}
