package com.lyricsplus.media;

import com.lyricsplus.lyrics.LrcParser;
import com.lyricsplus.lyrics.TrackOffsets;
import java.util.Locale;

public final class TrackInfo {
    private final String title;
    private final String artist;
    private final String album;
    private final String source;
    private final String artUrl;
    private final long durationMs;
    private final long positionMs;
    private final long sampledAt;
    private final boolean playing;
    private final byte[] artBytes;
    private final String key;
    private final double playbackRate;

    public TrackInfo(
        String title,
        String artist,
        String album,
        long durationMs,
        long positionMs,
        boolean playing,
        byte[] artBytes,
        String artUrl,
        long sampledAt,
        String source
    ) {
        this(title, artist, album, durationMs, positionMs, playing, artBytes, artUrl, sampledAt, source, 1.0);
    }

    public TrackInfo(
        String title,
        String artist,
        String album,
        long durationMs,
        long positionMs,
        boolean playing,
        byte[] artBytes,
        String artUrl,
        long sampledAt,
        String source,
        double playbackRate
    ) {
        this.title = LrcParser.clean(title == null ? "" : title.trim());
        this.artist = LrcParser.clean(artist == null ? "" : artist.trim());
        this.album = LrcParser.clean(album == null ? "" : album.trim());
        this.durationMs = Math.max(0L, durationMs);
        this.positionMs = Math.max(0L, positionMs);
        this.playing = playing;
        this.artBytes = artBytes;
        this.artUrl = artUrl;
        this.sampledAt = sampledAt > 0L ? sampledAt : System.currentTimeMillis();
        this.source = source == null ? "" : source;
        this.key = (this.artist + " - " + this.title).toLowerCase(Locale.ROOT).trim();
        this.playbackRate = (Double.isFinite(playbackRate) && playbackRate > 0.0)
            ? Math.max(0.25, Math.min(4.0, playbackRate))
            : 1.0;
    }

    public static String keyFor(String artist, String title) {
        String cleanArtist = LrcParser.clean(artist == null ? "" : artist.trim());
        String cleanTitle = LrcParser.clean(title == null ? "" : title.trim());
        return (cleanArtist + " - " + cleanTitle).toLowerCase(Locale.ROOT).trim();
    }

    public String title() {
        return this.title;
    }

    public String artist() {
        return this.artist;
    }

    public String album() {
        return this.album;
    }

    public long durationMs() {
        return this.durationMs;
    }

    public long positionMs() {
        return this.positionMs;
    }

    public boolean playing() {
        return this.playing;
    }

    public byte[] artBytes() {
        return this.artBytes;
    }

    public String artUrl() {
        return this.artUrl;
    }

    public long sampledAt() {
        return this.sampledAt;
    }

    public String source() {
        return this.source;
    }

    public double playbackRate() {
        return this.playbackRate;
    }

    public boolean isValid() {
        return !this.title.isBlank();
    }

    public String key() {
        return this.key;
    }

    public long positionNow() {
        long pos = this.positionMs;
        if (this.playing) {
            long elapsed = Math.max(0L, System.currentTimeMillis() - this.sampledAt);
            pos += Math.round(elapsed * this.playbackRate);
        }
        return this.durationMs > 0L ? Math.min(pos, this.durationMs) : pos;
    }

    public long lyricPosition(int offsetMs) {
        long trackOffset = TrackOffsets.get(this.key);
        return Math.max(0L, positionNow() + (long) offsetMs + trackOffset);
    }

    public TrackInfo withArt(byte[] artBytes, String artUrl, String album, long durationMs) {
        String nextAlbum = (album != null && !album.isBlank()) ? album : this.album;
        long nextDur = durationMs > 0L ? durationMs : this.durationMs;
        return new TrackInfo(
            this.title,
            this.artist,
            nextAlbum,
            nextDur,
            this.positionMs,
            this.playing,
            artBytes,
            artUrl,
            this.sampledAt,
            this.source,
            this.playbackRate
        );
    }

    public static String formatTime(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        if (sec >= 3600L) {
            return String.format("%d:%02d:%02d", sec / 3600L, (sec / 60L) % 60L, sec % 60L);
        }
        return String.format("%d:%02d", sec / 60L, sec % 60L);
    }
}
