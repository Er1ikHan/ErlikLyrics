<div align="center">
  <img src="assets/icon.png" alt="ErlikLyrics Logo" width="128" height="128" />
  <h1>ErlikLyrics</h1>
  <p><strong>Minecraft 26.2 Fabric için YouTube Music (ytm-rs) & çok katmanlı senkronize şarkı sözü / otomatik altyazı modu</strong></p>
  <p>
    <a href="https://modrinth.com/mod/erliklyrics"><strong>Modrinth</strong></a> ·
    <a href="https://github.com/Er1ikHan/ErlikLyrics/releases"><strong>Releases</strong></a> ·
    <a href="https://github.com/Er1ikHan/ytm-rs"><strong>ytm-rs Companion App</strong></a>
  </p>
</div>

---

## Nedir? / About

**ErlikLyrics**, **FRK** tarafından geliştirilen açık kaynaklı (MIT lisanslı) **LyricsPlus** modunu temel alan; **Minecraft 26.2 (Fabric)** üzerinde YouTube Music masaüstü deneyimi için baştan güçlendirilmiş bir fork ve dağıtım modudur.

Özellikle **[Er1ikHan/ytm-rs](https://github.com/Er1ikHan/ytm-rs)** (hafif Rust/Tauri YouTube Music masaüstü istemcisi) ve **Windows SMTC (System Media Transport Controls)** ile tam uyumlu çalışacak şekilde tasarlanmıştır.

> **Links / Bağlantılar**
> - **Modrinth:** https://modrinth.com/mod/erliklyrics
> - **GitHub (Mod):** https://github.com/Er1ikHan/ErlikLyrics
> - **GitHub (Uyumlu YouTube Music Uygulaması):** https://github.com/Er1ikHan/ytm-rs

---

## Öne Çıkan Özellikler & İyileştirmeler

### 1. 3 Katmanlı Akıllı Söz & Otomatik Altyazı Motoru (`YtmRsClient`)
Bir şarkıda klasik veritabanlarında söz bulunamadığında boş ekran göstermek yerine 3 kademeli otomatik kurtarma zinciri çalıştırır:
1. **`ytm-rs` Disk Önbelleği + Better Lyrics Proxy + Unison:**
   - Kurulu `ytm-rs` önbelleğindeki (`.json.gz`) senkronize sözleri sıfır gecikmeyle okur.
   - `videoId` tabanlı Better Lyrics Proxy ve Unison kaynaklarını sorgular; TTML çıktılarından çeviri/okunuş (`x-translation`, `x-roman`) bloklarını temizleyerek sade satırlar üretir.
2. **Çoklu Aday LRCLIB Arama & Speed-Edit Desteği:**
   - Parça ve sanatçı adını temizler (`feat.`, `prod.`, parantez ekleri vb.), hayran yüklemelerini (`Artist - Title`) ayırır ve `Sped Up` / `Slowed` / `Nightcore` sürümleri için zaman damgalarını otomatik yeniden ölçeklendirir (`playbackRate`).
   - LRCLIB'in tahmini (`approx`) ve bozuk senkronlu sonuçlarını otomatik eler.
3. **YouTube Resmi Altyazı & Otomatik Oluşturulan Altyazı (CC / ASR):**
   - Söz bulunamayan şarkılarda YouTube Innertube üzerinden resmi altyazıları veya Google'ın otomatik konuşmadan metne (Auto-Caption / ASR) altyazılarını çekip senkronize satırlara dönüştürür.

### 2. Kayma Önleyici Senkronizasyon & Melodi Boşluğu Düzeltmeleri
- **Melodi / Enstrümantal Boşluk Koruması (`withMelodyGaps`):** 10 saniyeden uzun enstrümantal aralarda önceki sözü ekranda takılı bırakmak yerine boş/müzik aralığı ekler (`5500ms` sonrası temiz geçiş).
- **`playbackRate` + `sampledAt` Ekstrapolasyonu (`TrackInfo`):** Hızlı/yavaş çalma ve köprü gecikmelerini milisaniye bazında telafi eder.
- **Şarkıya Özel Kalıcı Offset (`TrackOffsets`):** `[` ve `]` kısayollarıyla her şarkı için `-30000ms` ile `+30000ms` arasında ince ayar yapabilir ve ayarları `config/lyricsplus/offsets.json` içine kaydedebilirsiniz.

### 3. YouTube Music & `ytm-rs` Tam Uyumluluğu
- **[Er1ikHan/ytm-rs](https://github.com/Er1ikHan/ytm-rs)** istemcisini yerel medya köprüsü (`127.0.0.1:8974`) ve Windows SMTC üzerinden tanır (`ytm-rs`, `ytm-rs.exe`, YouTube Music, Electron/Chromium).
- **Yerel HTTP Köprüsü (`LocalBridgeServer`, Port `8974`):** `/update`, `/captions`, `/status` uç noktalarıyla harici oynatıcılardan doğrudan parça, konum, çalma hızı ve canlı altyazı verisi kabul eder.

---

## Kurulum / Installation

1. **Gereksinimler:**
   - Minecraft **26.2**
   - **Fabric Loader** (`>=0.18.0`)
   - **Fabric API**
   - Java **25+**
   - *(Önerilen)* **Mod Menu** (oyun içi ayarlar ekranı için)
   - *(Önerilen YouTube Music Uygulaması)* **[Er1ikHan/ytm-rs](https://github.com/Er1ikHan/ytm-rs/releases)**
2. [Modrinth](https://modrinth.com/mod/erliklyrics) veya [GitHub Releases](https://github.com/Er1ikHan/ErlikLyrics/releases) sayfasından `ErlikLyrics-1.0.0+mc26.2.jar` dosyasını indirin.
3. `.minecraft/mods` klasörüne atın (önceden eski `lyricsplus` jar'ı varsa kaldırın; iç mod ID'si ayarlar ve yazı tipleriyle uyumluluk için korunmuştur).

---

## Kontroller / Keybindings

Minecraft **Kontroller -> Tuş Atamaları** altındaki **ErlikLyrics** kategorisinden tüm tuşları özelleştirebilirsiniz:
- **Göster / Gizle:** Şarkı sözü HUD'unu aç/kapat
- **Ayarları Aç:** Konum, yazı tipi, boyut, dünya içi (in-world) veya köşe HUD ayarlarını düzenle
- **Sözleri Öne Al (`-100 ms`) / Geri Al (`+100 ms`):** Şarkıya özel kalıcı senkron kayması ayarı
- **Oynat / Duraklat, Sonraki / Önceki Şarkı**

---

## English Summary

**ErlikLyrics** (`1.0.0+mc26.2`) is a Fabric client mod for **Minecraft 26.2**, forked from **LyricsPlus** (MIT) by **FRK**, maintained by **Er1ikHan**.

It pairs seamlessly with **[Er1ikHan/ytm-rs](https://github.com/Er1ikHan/ytm-rs)** and Windows SMTC, adding a 3-tier lyrics & YouTube auto-caption fallback pipeline, instrumental gap clearing (`withMelodyGaps`), `playbackRate` extrapolation, per-track persistent offsets (`offsets.json`), and a local HTTP bridge on port `8974`.

---

## Lisans & Atıf / Credits & License

- **Temel Proje / Original Mod:** [LyricsPlus](https://www.curseforge.com/minecraft/mc-mods/lyrics) — **FRK** (MIT License)
- **ErlikLyrics Fork & YouTube Music / `ytm-rs` Entegrasyonu:** **Er1ikHan** (MIT License)
- Tam lisans metni için [LICENSE](LICENSE) dosyasına bakın.