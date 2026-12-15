package com.lyricsplus;

import com.lyricsplus.config.Config;
import com.lyricsplus.gui.SettingsScreen;
import com.lyricsplus.hud.HudRenderer;
import com.lyricsplus.lyrics.LrclibClient;
import com.lyricsplus.lyrics.LyricsManager;
import com.lyricsplus.lyrics.TrackOffsets;
import com.lyricsplus.media.MediaManager;
import com.lyricsplus.media.TrackInfo;
import com.lyricsplus.platform.Platform;
import com.lyricsplus.ui.Anim;
import com.lyricsplus.ui.Gfx;
import com.lyricsplus.ui.I18n;
import com.lyricsplus.art.CoverArt;

public final class LyricsPlus {
    public static final String MOD_ID = "lyricsplus";
    public static final String VERSION = "1.1.0";

    private static Platform platform;
    private static boolean initialized;
    private static String lastToastKey = "";
    public static volatile boolean suppressInGameHud;
    private static int langCheck;
    private static boolean loggedRenderError;

    private LyricsPlus() {
    }

    public static Platform platform() {
        return platform;
    }

    public static void init(Platform p) {
        if (initialized) return;
        initialized = true;
        platform = p;
        Config.load(p.configDir());
        TrackOffsets.init(p.configDir());
        I18n.refresh();
        LrclibClient.init(p.configDir());
        MediaManager.get().init();
        System.out.println("[ErlikLyrics] v1.1.0 ready on Minecraft " + p.minecraftVersion());
    }

    public static void tick() {
        if (!initialized) return;
        MediaManager.get().tick();
        TrackInfo current = MediaManager.get().current();
        LyricsManager.get().onTrack(current);

        if (current != null && current.isValid()) {
            CoverArt.update(current);
            if (!current.key().equals(lastToastKey)) {
                lastToastKey = current.key();
                if (current.playing()) {
                    HudRenderer.triggerToast(current);
                }
            }
        }

        if (++langCheck % 40 == 0) {
            I18n.refresh();
        }
        Config.tick();
    }

    public static void renderHud(Gfx gfx) {
        if (!initialized || suppressInGameHud) return;
        Anim.frame();
        try {
            HudRenderer.renderInGame(gfx);
        } catch (Throwable t) {
            if (!loggedRenderError) {
                loggedRenderError = true;
                System.err.println("[LyricsPlus] HUD render error: " + String.valueOf(t));
                t.printStackTrace();
            }
        }
    }

    public static void onAction(Platform.Action action) {
        Config cfg = Config.get();
        switch (action) {
            case TOGGLE_HUD -> {
                cfg.enabled = !cfg.enabled;
                Config.markDirty();
                platform.actionBar("ErlikLyrics \u00b7 " + I18n.t(cfg.enabled ? "msg.hud.on" : "msg.hud.off"));
            }
            case OPEN_SETTINGS -> openSettings();
            case PLAY_PAUSE -> {
                if (!MediaManager.get().playPause()) {
                    platform.actionBar(I18n.t("msg.noplayer"));
                }
            }
            case NEXT -> {
                if (!MediaManager.get().next()) {
                    platform.actionBar(I18n.t("msg.noplayer"));
                }
            }
            case PREVIOUS -> {
                if (!MediaManager.get().previous()) {
                    platform.actionBar(I18n.t("msg.noplayer"));
                }
            }
            case OFFSET_MINUS, OFFSET_PLUS -> {
                int delta = (action == Platform.Action.OFFSET_PLUS) ? 100 : -100;
                TrackInfo cur = MediaManager.get().current();
                int offset;
                if (cur != null && cur.isValid()) {
                    offset = TrackOffsets.adjust(cur.key(), delta);
                } else {
                    cfg.offsetMs = Config.clamp(cfg.offsetMs + delta, TrackOffsets.MIN_OFFSET_MS, TrackOffsets.MAX_OFFSET_MS);
                    Config.markDirty();
                    offset = cfg.offsetMs;
                }
                String formatted = (offset > 0 ? "+" : "") + offset;
                platform.actionBar("ErlikLyrics \u00b7 " + I18n.f("msg.offset", formatted));
            }
        }
    }

    public static void openSettings() {
        platform.openScreen(new SettingsScreen());
    }

    public static void shutdown() {
        Config.saveNow();
        TrackOffsets.saveNow();
        MediaManager.get().close();
    }
}
