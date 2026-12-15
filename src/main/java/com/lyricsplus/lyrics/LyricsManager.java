package com.lyricsplus.lyrics;

import com.lyricsplus.diag.Diag;
import com.lyricsplus.media.LocalBridgeServer;
import com.lyricsplus.media.TrackInfo;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class LyricsManager {
    public enum Status {
        IDLE,
        LOADING,
        READY,
        NOT_FOUND,
        INSTRUMENTAL
    }

    private static final LyricsManager INSTANCE = new LyricsManager();
    private static final long[] RETRY_MS = new long[] { 10000L, 30000L, 90000L, 300000L };

    private volatile List<LyricLine> lines = Collections.emptyList();
    private volatile String key = "";
    private volatile Status status = Status.IDLE;
    private volatile long statusSince = System.currentTimeMillis();
    private volatile boolean fromCache;
    private volatile int requestId;
    private volatile long retryAt;
    private volatile int retries;
    private volatile TrackInfo currentTrack;
    private volatile boolean usingBridgeCaptions;

    private final LyricsView view = new LyricsView() {
        @Override
        public List<LyricLine> lines() {
            return LyricsManager.this.lines;
        }

        @Override
        public int indexAt(long posMs) {
            return LyricsManager.this.indexAt(posMs);
        }

        @Override
        public Status status() {
            return LyricsManager.this.status;
        }

        @Override
        public long statusAgeMs() {
            return LyricsManager.this.statusAgeMs();
        }
    };

    private LyricsManager() {
    }

    public static LyricsManager get() {
        return INSTANCE;
    }

    public LyricsView view() {
        return this.view;
    }

    public void onTrack(TrackInfo track) {
        if (track == null || !track.isValid()) {
            this.currentTrack = null;
            if (!this.key.isEmpty()) {
                this.key = "";
                this.lines = Collections.emptyList();
                this.usingBridgeCaptions = false;
                setStatus(Status.IDLE);
            }
            return;
        }

        this.currentTrack = track;
        String trackKey = track.key();
        if (!Objects.equals(trackKey, this.key)) {
            this.key = trackKey;
            this.retries = 0;
            this.retryAt = 0L;
            this.usingBridgeCaptions = false;
            request(track, false);
        } else {
            if (!this.usingBridgeCaptions
                && (this.status == Status.NOT_FOUND || hasDurationMismatch(this.lines, track.durationMs()))) {
                LocalBridgeServer.CaptionData cap = LocalBridgeServer.getCaptions(trackKey);
                if (cap != null && applyBridgeCaptions(trackKey, cap)) {
                    return;
                }
            }
            if (this.retryAt > 0L && System.currentTimeMillis() >= this.retryAt) {
                this.retryAt = 0L;
                request(track, false);
            }
        }
    }

    public void refetch(TrackInfo track) {
        if (track != null && track.isValid()) {
            this.currentTrack = track;
            this.key = track.key();
            this.retries = 0;
            this.retryAt = 0L;
            this.usingBridgeCaptions = false;
            request(track, true);
        }
    }

    private void request(TrackInfo track, boolean force) {
        int id = ++this.requestId;
        this.lines = Collections.emptyList();
        setStatus(Status.LOADING);
        Diag.set("lyrics", "searching for " + track.artist() + " - " + track.title());

        LrclibClient.fetch(track.title(), track.artist(), track.album(), track.durationMs(), force)
            .thenAccept(result -> handleLrclibResult(id, track, result));
    }

    private void setStatus(Status nextStatus) {
        this.status = nextStatus;
        this.statusSince = System.currentTimeMillis();
    }

    public Status status() {
        return this.status;
    }

    public long statusAgeMs() {
        return System.currentTimeMillis() - this.statusSince;
    }

    public boolean fromCache() {
        return this.fromCache;
    }

    public List<LyricLine> lines() {
        return this.lines;
    }

    public int indexAt(long posMs) {
        return LyricsView.indexIn(this.lines, posMs);
    }

    public synchronized void onBridgeCaptions(String trackKey, String lrc, String kind, String lang) {
        if (trackKey == null || !trackKey.equals(this.key)) return;
        boolean streamUpdate = this.usingBridgeCaptions
            || "ai-whisper".equalsIgnoreCase(kind)
            || "ai-status".equalsIgnoreCase(kind);
        boolean needsUpgrade = this.status == Status.NOT_FOUND
            || this.status == Status.LOADING
            || streamUpdate
            || (this.currentTrack != null && hasDurationMismatch(this.lines, this.currentTrack.durationMs()));
        if (needsUpgrade) {
            applyBridgeCaptions(trackKey, new LocalBridgeServer.CaptionData(lrc, kind, lang));
        }
    }

    private static boolean hasDurationMismatch(List<LyricLine> list, long trackDurationMs) {
        if (trackDurationMs <= 0L || list == null || list.isEmpty()) return false;
        long lastTs = list.get(list.size() - 1).timestampMs();
        return lastTs > trackDurationMs + 6000L;
    }

    private synchronized boolean applyBridgeCaptions(String trackKey, LocalBridgeServer.CaptionData cap) {
        if (cap == null || cap.lrc() == null || cap.lrc().isBlank() || !trackKey.equals(this.key)) {
            return false;
        }
        try {
            List<LyricLine> parsed = YtmRsClient.withMelodyGaps(LrcParser.parse(cap.lrc()));
            if (parsed == null || parsed.isEmpty()) {
                return false;
            }
            this.lines = parsed;
            this.fromCache = false;
            this.usingBridgeCaptions = true;
            this.retryAt = 0L;
            setStatus(Status.READY);
            String label;
            if ("ai-whisper".equalsIgnoreCase(cap.kind())) {
                label = "ErlikTube Whisper AI";
            } else if ("ai-status".equalsIgnoreCase(cap.kind())) {
                label = "ErlikTube Whisper AI (loading)";
            } else {
                label = "Bridge Lyrics";
            }
            if (cap.lang() != null && !cap.lang().isBlank()) {
                label = label + " " + cap.lang();
            }
            Diag.set("lyrics", parsed.size() + " lines (" + label + ")");
            return true;
        } catch (Throwable t) {
            Diag.error("lyrics", t);
            return false;
        }
    }

    private synchronized void handleLrclibResult(int id, TrackInfo track, LrclibClient.Result result) {
        if (id != this.requestId) return;

        // If a real synced (non-approx) LRCLIB match was found with matching duration, use it with melody gaps
        if (result != null && result.found() && !result.approx()) {
            try {
                List<LyricLine> parsed = LrcParser.parse(result.synced());
                if (parsed != null && !parsed.isEmpty() && !hasDurationMismatch(parsed, track.durationMs())) {
                    this.lines = YtmRsClient.withMelodyGaps(parsed);
                    this.fromCache = result.fromCache();
                    this.usingBridgeCaptions = false;
                    setStatus(Status.READY);
                    Diag.set(
                        "lyrics",
                        this.lines.size() + " lines" + (result.fromCache() ? " (from disk)" : " (downloaded)")
                    );
                    return;
                }
            } catch (Throwable t) {
                Diag.error("lyrics", t);
            }
        }

        // If instrumental on LRCLIB and not a fan upload, keep instrumental status
        if (result != null && result.instrumental()) {
            this.lines = Collections.emptyList();
            this.usingBridgeCaptions = false;
            setStatus(Status.INSTRUMENTAL);
            Diag.set("lyrics", "instrumental");
            return;
        }

        // Check if local bridge already supplied captions
        LocalBridgeServer.CaptionData cap = LocalBridgeServer.getCaptions(track.key());
        if (cap != null && applyBridgeCaptions(track.key(), cap)) {
            return;
        }

        // Otherwise run the ErlikLyrics pipeline:
        // 1) ErlikTube disk cache -> 2) Better Lyrics + Unison + Smart LRCLIB / speed-edit
        YtmRsClient.fetchBestAsync(track).thenAccept(ytmRes -> handleYtmRsResult(id, track, result, ytmRes));
    }

    private synchronized void handleYtmRsResult(
        int id,
        TrackInfo track,
        LrclibClient.Result lrcResult,
        YtmRsClient.FetchResult ytmRes
    ) {
        if (id != this.requestId) return;

        if (ytmRes != null && ytmRes.found()) {
            this.lines = ytmRes.lines();
            this.fromCache = false;
            this.usingBridgeCaptions = true;
            this.retryAt = 0L;
            setStatus(Status.READY);
            Diag.set("lyrics", this.lines.size() + " lines (" + ytmRes.sourceLabel() + ")");
            return;
        }

        LocalBridgeServer.CaptionData cap = LocalBridgeServer.getCaptions(track.key());
        if (cap != null && applyBridgeCaptions(track.key(), cap)) {
            return;
        }

        this.lines = Collections.emptyList();
        this.usingBridgeCaptions = false;
        setStatus(Status.NOT_FOUND);

        if ((lrcResult == null || lrcResult.failed()) && this.retries < RETRY_MS.length) {
            this.retryAt = System.currentTimeMillis() + RETRY_MS[this.retries++];
        }

        Diag.set(
            "lyrics",
            "none found for \"" + LrclibClient.cleanArtist(track.artist())
                + " - " + LrclibClient.cleanTitle(track.title()) + "\" (LRCLIB + BetterLyrics + Unison)"
        );
    }
}
