<div align="center">
  <img src="assets/icon.png" alt="ErlikLyrics Logo" width="128" height="128" />
  <h1>ErlikLyrics</h1>
  <p><strong>Minecraft 26.2 Fabric synced lyrics &amp; YouTube auto-caption mod built for ErlikTube / ErlikMusic</strong></p>
  <p>
    <a href="https://modrinth.com/mod/erliklyrics"><strong>Modrinth</strong></a> ·
    <a href="https://github.com/Er1ikHan/ErlikLyrics/releases"><strong>Releases</strong></a> ·
    <a href="https://github.com/Er1ikHan/ErlikTube"><strong>ErlikTube Companion App</strong></a>
  </p>
</div>

---

## English Overview

**ErlikLyrics** (maintained by **Er1ikHan**) is a **Minecraft 26.2 (Fabric)** synced in-world &amp; HUD lyrics mod forked from the MIT-licensed **[LyricsPlus](https://www.curseforge.com/minecraft/mc-mods/lyrics)** mod by **FRK**.

It is engineered for deep integration with **[Er1ikHan/ErlikTube](https://github.com/Er1ikHan/ErlikTube)** (native Rust **ErlikTube** &amp; **ErlikMusic** desktop client) and **Windows SMTC (System Media Transport Controls)**.

> **Quick Links**
> - **Modrinth:** https://modrinth.com/mod/erliklyrics
> - **GitHub (Mod):** https://github.com/Er1ikHan/ErlikLyrics
> - **GitHub (ErlikTube &amp; ErlikMusic App):** https://github.com/Er1ikHan/ErlikTube

### Key Features &amp; Enhancements

#### 1. 3-Tier Smart Lyrics &amp; Auto-Caption Pipeline (`YtmRsClient`)
When standard databases lack lyrics for a track, ErlikLyrics runs a 3-stage fallback pipeline instead of showing an empty screen:
1. **ErlikTube / ErlikMusic Disk Cache + Better Lyrics Proxy + Unison:**
   - Reads cached synced `.json.gz` lyrics directly from your local ErlikTube/ErlikMusic cache with zero latency.
   - Queries Better Lyrics Proxy and Unison by `videoId`, stripping `x-translation` / `x-roman` blocks from TTML responses for clean display.
2. **Multi-Candidate LRCLIB Search &amp; Speed-Edit Scaling:**
   - Cleans track/artist names (`feat.`, `prod.`, bracket tags), splits `Artist - Title` fan uploads, and rescales timestamps by `playbackRate` for `Sped Up` / `Slowed` / `Nightcore` edits.
   - Automatically filters out approximate or broken-sync LRCLIB results.
3. **Official YouTube Captions &amp; Auto-Generated Captions (CC / ASR):**
   - Pulls official YouTube InnerTube subtitles or Google Auto-Captions (ASR) and turns them into synced lyric lines when no lyrics exist.

#### 2. Drift-Free Sync &amp; Instrumental Gap Handling
- **Melody / Instrumental Gap Guard (`withMelodyGaps`):** Clears stale lyrics after `5500ms` during instrumental breaks longer than 10 seconds instead of freezing the last line.
- **`playbackRate` + `sampledAt` Extrapolation (`TrackInfo`):** Compensates for playback speed changes and SMTC/HTTP bridge latency down to the millisecond.
- **Per-Track Persistent Offsets (`TrackOffsets`):** Fine-tune sync per song (`-30000ms` to `+30000ms`) with `[` / `]` hotkeys, saved to `config/lyricsplus/offsets.json`.

#### 3. ErlikTube &amp; ErlikMusic Compatibility + Local Bridge
- Automatically recognizes **[Er1ikHan/ErlikTube](https://github.com/Er1ikHan/ErlikTube)** via Windows SMTC and the local HTTP bridge (`ytm-rs`, `ErlikTube.exe`, YouTube Music, Chromium/Electron).
- **Local HTTP Bridge (`LocalBridgeServer`, Port `8974`):** Accepts direct track, timeline position, playback speed, and live caption updates via `/update`, `/captions`, and `/status`.

### Installation
1. **Requirements:** Minecraft **26.2**, **Fabric Loader** (`>=0.18.0`), **Fabric API**, **Java 25+** *(Optional: Mod Menu, **[ErlikTube](https://github.com/Er1ikHan/ErlikTube/releases)**)*.
2. Download `ErlikLyrics-1.0.0+mc26.2.jar` from [Modrinth](https://modrinth.com/mod/erliklyrics) or [GitHub Releases](https://github.com/Er1ikHan/ErlikLyrics/releases).
3. Drop it into `.minecraft/mods` (remove older `lyricsplus` jars first; the internal mod ID is preserved for font and config compatibility).

### Keybindings
Customize all keys under **Controls → Key Binds → ErlikLyrics**:
- **Show / Hide Lyrics HUD**
- **Open Settings** (HUD position, font, scale, in-world vs corner HUD)
- **Offset `-100 ms` / `+100 ms`** (saved per track)
- **Play / Pause, Next / Previous Track**

---

## 🇹🇷 Türkçe Açıklama

**ErlikLyrics**, **FRK** tarafından MIT lisansıyla geliştirilen açık kaynaklı **LyricsPlus** modunu temel alan; **Minecraft 26.2 (Fabric)** için **Er1ikHan** tarafından geliştirilmiş çok katmanlı senkronize şarkı sözü ve YouTube otomatik altyazı modudur.

Özellikle **[Er1ikHan/ErlikTube](https://github.com/Er1ikHan/ErlikTube)** (native Rust **ErlikTube** &amp; **ErlikMusic** masaüstü istemcisi) ve **Windows SMTC** ile tam uyumlu çalışacak şekilde tasarlanmıştır.

> **Bağlantılar**
> - **Modrinth:** https://modrinth.com/mod/erliklyrics
> - **GitHub (Mod):** https://github.com/Er1ikHan/ErlikLyrics
> - **GitHub (Uyumlu ErlikTube &amp; ErlikMusic Uygulaması):** https://github.com/Er1ikHan/ErlikTube

### Öne Çıkan Özellikler
1. **3 Katmanlı Akıllı Söz &amp; Otomatik Altyazı Motoru (`YtmRsClient`):**
   - **ErlikTube / ErlikMusic Disk Önbelleği + Better Lyrics + Unison:** Kurulu disk önbelleğindeki `.json.gz` sözleri sıfır gecikmeyle okur; TTML çeviri/okunuş bloklarını temizler.
   - **LRCLIB &amp; Speed-Edit Desteği:** Sanatçı/parça adlarını temizler; `Sped Up` / `Slowed` / `Nightcore` sürümlerinde zaman damgalarını `playbackRate` ile ölçekler ve bozuk sonuçları eler.
   - **YouTube Resmi &amp; Otomatik Altyazı (CC / ASR):** Söz bulunamayan parçalarda YouTube altyazılarını çekip senkronize satırlara çevirir.
2. **Kayma Önleyici Senkronizasyon &amp; Melodi Boşluğu Koruması:**
   - `withMelodyGaps` ile 10 saniyeden uzun enstrümantal aralarda önceki söz ekranda takılı kalmaz.
   - `[` ve `]` kısayollarıyla her şarkı için `-30000ms` ile `+30000ms` arası kalıcı senkron ayarı `config/lyricsplus/offsets.json` dosyasına kaydedilir.
3. **ErlikTube / ErlikMusic &amp; Yerel HTTP Köprüsü (`127.0.0.1:8974`):**
   - Windows SMTC ve yerel köprü (`/update`, `/captions`, `/status`) üzerinden şarkı bilgisi, saniye konumu ve canlı altyazıları alır.

### Kurulum &amp; Tuşlar
1. **Gereksinimler:** Minecraft **26.2**, **Fabric Loader (`>=0.18.0`)**, **Fabric API**, **Java 25+** *(Önerilen: Mod Menu, [ErlikTube](https://github.com/Er1ikHan/ErlikTube/releases))*.
2. `ErlikLyrics-1.0.0+mc26.2.jar` dosyasını `.minecraft/mods` klasörüne atın (eski `lyricsplus` jar'ı varsa kaldırın).
3. **Kontroller → Tuş Atamaları → ErlikLyrics** altından Göster/Gizle, Ayarlar, `-100ms`/`+100ms` kaydırma ve medya kontrollerini atayın.

---

## Credits &amp; License / Atıf ve Lisans
- **Original Mod / Temel Proje:** [LyricsPlus](https://www.curseforge.com/minecraft/mc-mods/lyrics) — **FRK** (MIT License)
- **ErlikLyrics Fork &amp; ErlikTube/ErlikMusic Integration:** **Er1ikHan** (MIT License)
- See [LICENSE](LICENSE) for full license terms.
