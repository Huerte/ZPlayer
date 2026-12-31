<h1 align="center">
  <img src="docs/images/icon.png" alt="" width="56" height="56" align="absmiddle">&nbsp;ZPlayer
</h1>

<p align="center">
  <b>All-Format Video, Music &amp; IPTV Player</b><br>
  On-device speech Auto-sync for subtitles, synced lyrics, live TV channels, and Chromecast / Google TV casting. No ads, no tracking, no account.
</p>

<p align="center">
  <a href="https://github.com/Huerte/ZPlayer/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/Huerte/ZPlayer?color=0dac08"></a>
  <a href="https://github.com/Huerte/ZPlayer/releases/latest#security--verification"><img alt="VirusTotal" src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2FHuerte%2FZPlayer%2Fbadges%2Fvirustotal.json"></a>
  <img alt="Platform" src="https://img.shields.io/badge/platform-Android%208%2B-blue">
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/badge/license-GPL--3.0--or--later-blue"></a>
</p>

<p align="center"><img src="docs/images/hero.png" alt="ZPlayer on Android: a video with subtitles, wide and upright, movies, music, lyrics and favorites" width="860"></p>

<p align="center">
  <a href="https://github.com/Huerte/ZPlayer/releases/latest/download/ZPlayer.apk"><img alt="Download for Android" src="docs/images/badge-android.svg" width="210" height="56"></a>
  <br/><br/>
  <a href="#install">How to install</a>
  &nbsp;·&nbsp;
  <a href="#build-it-yourself">Build it yourself</a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Huerte/ZPlayer/issues">Report a problem</a>
</p>

---

| | |
|---|---|
| **Auto-sync Subtitles** | Built-in, **100% on-device** speech alignment (Rust + Earshot) that fits subtitles to dialogue automatically, even when scenes were cut or intros differ. Also supports local files, online downloads, drag to move, pinch to resize, and live delay tuning |
| **Video** | Dual-engine playback (**Media3 + libVLC** with automatic decoder fallback), swipes for volume, brightness and skipping, `Original` / `Fill` / `Stretch` / `1:1` aspect ratios, floating window (PiP), speed, visual filters, and an equalizer |
| **Music & Lyrics** | Reorderable queue, playlists, synced karaoke lyrics, album covers, favorites, and lock-screen / notification controls with a Close button |
| **Network Stream & IPTV** | Public channels (`iptv-org`) with category/country counts, search, filtering, favorites, recent history with clear/remove, and automatic live-channel reconnection. Add your own `.m3u` / `.m3u8` playlists by URL, local file, or Xtream login |
| **Cast to TV** | Chromecast and Google TV playback including live channels. Change subtitles and adjust their timing on the fly without restarting the video |
| **Privacy & Files** | Encrypted Private Folder with PIN, fingerprint unlock, and recovery code, plus Trash, cleaner, custom color palette themes, history, favorites, and automatic Movies detection |

## Screenshots

<p align="center"><img src="docs/images/player.jpg" alt="Video player with subtitles" width="820"><br><sub>Video player with subtitles you can drag and resize</sub></p>

<table align="center">
<tr><td align="center"><img src="docs/images/cast.jpg" alt="Cast to TV" width="260"><br><sub>Cast to TV</sub></td><td align="center"><img src="docs/images/stream.jpg" alt="Network Stream" width="260"><br><sub>Network Stream</sub></td><td align="center"><img src="docs/images/lyrics.jpg" alt="Lyrics" width="260"><br><sub>Lyrics</sub></td></tr>
<tr><td align="center"><img src="docs/images/movies.jpg" alt="Movies" width="260"><br><sub>Movies</sub></td><td align="center"><img src="docs/images/music.jpg" alt="Music" width="260"><br><sub>Music</sub></td><td align="center"><img src="docs/images/favorites.jpg" alt="Favorites" width="260"><br><sub>Favorites</sub></td></tr>
<tr><td></td><td align="center"><img src="docs/images/portrait.jpg" alt="Upright video" width="260"><br><sub>Upright video</sub></td><td></td></tr>
</table>

## Install

Open [ZPlayer.apk](https://github.com/Huerte/ZPlayer/releases/latest/download/ZPlayer.apk) on your phone and allow the install if Android asks. On first start, allow access to your files so ZPlayer can find your videos.

It needs Android 8 or newer on a 64-bit ARM phone, which is most phones.

> [!NOTE]
> No ads, no tracking and no account. ZPlayer goes online only for what you use: channels, lyrics, subtitle search and casting. For lyrics and subtitles, it sends the name of the song or video, and OpenSubtitles.com also gets a short fingerprint of the video, so the right subtitle is found.

**Good to know**
- **Auto-sync** is the last item in the subtitle drawer. Unlike simple delay sliders, it analyzes the audio track on your phone in Rust using Earshot to align subtitles to speech, even across cut scenes or different intros. It takes roughly 30 to 60 seconds for a film while you keep watching, and sends no audio anywhere. It works on videos stored on the device and needs audible speech.
- Online subtitles work right away, with no account or key. They come from OpenSubtitles.com and SubSource.
- Casting works with TVs that have Chromecast or Google TV built in. It was tested on a Sharp Android TV.
- Channels come from the public list of [iptv-org](https://github.com/iptv-org/iptv), and you can add your own `.m3u` / `.m3u8` playlists by URL, local file, or Xtream server login. Dropped live channels reconnect automatically with backoff. ZPlayer hosts no video, and some channels are offline or blocked in some countries. Live broadcast subtitles can be toggled when embedded as separate tracks; captions burned into the video stream cannot be turned off. Watch only what you have the right to watch.

## Build it yourself

You need JDK 17 or newer, the Android SDK with its NDK, and [Rust](https://rustup.rs) 1.95 or newer with `rustup target add aarch64-linux-android`.

1. Copy `local.properties.example` to `local.properties` and set the SDK path.
2. Optional: add free OpenSubtitles and SubSource keys there. Everything except online subtitle download works without them.
3. Run `./gradlew :app:assembleRelease`. To share the app with others, add `-PpublicBuild`, which leaves your own OpenSubtitles key out. The app appears in `app/build/outputs/apk/release/`.

## Credits and support

Made by [Huerte](https://github.com/Huerte). If ZPlayer is useful to you, you can [buy me a coffee on Ko-fi](https://ko-fi.com/huerte).

Built with [Media3](https://developer.android.com/media/media3), [libVLC](https://www.videolan.org/vlc/libvlc.html), [Jetpack Compose](https://developer.android.com/compose) and [Earshot](https://github.com/pykeio/earshot), which hears the speech for Auto-sync. Lyrics by [LRCLIB](https://lrclib.net), subtitles by [OpenSubtitles.com](https://www.opensubtitles.com) and [SubSource](https://subsource.net). Design inspired by XPlayer; ZPlayer is not affiliated with it or InShot Inc.

This is a personal, experimental, non-commercial project and is not actively maintained.

## License

[GPL-3.0-or-later](LICENSE), with the extra terms in [NOTICE.md](NOTICE.md). You may use, change and share ZPlayer. If you share a copy or your own version, share its source under the same license and keep the credit and link to this project.
