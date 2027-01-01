<div align="center">

<img src="metadata/en-US/images/icon.png" width="144" height="144" alt="Music icon">

# Music

**A refined, Material 3 offline music player for Android**  
*A customized fork of [BoomingMusic](https://github.com/mardous/BoomingMusic) maintained by [Mehedi Hasan](https://github.com/mehedi2580).*

<p>
  <a href="https://github.com/mehedi2580/Music/releases/latest">
    <img src="https://img.shields.io/github/v/release/mehedi2580/Music?style=for-the-badge&label=Release&logo=github&color=5B7CFA" alt="Latest Release">
  </a>
  <a href="https://github.com/mehedi2580/Music/releases">
    <img src="https://img.shields.io/github/downloads/mehedi2580/Music/total?style=for-the-badge&label=Downloads&logo=android&color=2EA043" alt="Total Downloads">
  </a>
  <a href="LICENSE.txt">
    <img src="https://img.shields.io/github/license/mehedi2580/Music?style=for-the-badge&color=E67E22&label=License&logo=gnu" alt="License: GPL v3">
  </a>
  <a href="https://t.me/Mehedi322">
    <img src="https://img.shields.io/badge/Telegram-Community-26A5E4?style=for-the-badge&logo=telegram&logoColor=white" alt="Telegram">
  </a>
</p>

<p>
  <a href="#highlights">Highlights</a> •
  <a href="#screenshots">Screenshots</a> •
  <a href="#download--install">Download</a> •
  <a href="CHANGELOG.md">Changelog</a> •
  <a href="#build-locally">Build</a> •
  <a href="https://github.com/mehedi2580/Music/wiki/FAQ">FAQ</a> •
  <a href="https://github.com/mehedi2580/Music/issues">Issues</a>
</p>

</div>

---

## Highlights

| Area | What's Enhanced |
| :--- | :--- |
| **Dynamic & Enhanced Colors** | **Vibrant Color Enhanced** and **Material You Enhanced** modes with smooth circular color reveals, plus readable playing-song highlights across Dark, Pitch Black, and White themes. |
| **Instant Mini Player** | Exact song colors for title, controls, and progress ring with zero white flash, persisted across restarts, optional Mini Player scrolling text, and smooth swipe-down return. |
| **Now Playing & Marquee** | Synchronized title, artist, and extra info marquee scrolling across portrait and landscape, crisp first-song icon tinting, and **Default / Flat / Squiggly** progress bar styles. |
| **Lists & Animations** | Animated EQ playing indicators, smooth list entrance animations across Songs, Search, Playlists, Queue, History, and Rediscover, uppercase fast-scroll popups, and optional Songs shuffle toggle. |
| **Queue Track Locate** | Floating target button with backdrop glass blur linked to your Blur intensity setting to jump straight back to the currently playing track. |
| **Refined Settings UI** | Consistent 24dp vector icons across all Settings screens and cleaner About links & credits. |

---

## Screenshots

<div align="center">
  <table>
    <tr>
      <td align="center"><img src="assets/screenshots/Home.jpg" width="190" alt="Home"><br><sub><b>Home</b></sub></td>
      <td align="center"><img src="assets/screenshots/Player_Expressive.jpg" width="190" alt="Expressive Player"><br><sub><b>Expressive Player</b></sub></td>
      <td align="center"><img src="assets/screenshots/Player_Gradient.jpg" width="190" alt="Gradient Player"><br><sub><b>Gradient Player</b></sub></td>
      <td align="center"><img src="assets/screenshots/Lyrics_Full.jpg" width="190" alt="Synced Lyrics"><br><sub><b>Lyrics</b></sub></td>
    </tr>
  </table>
</div>

---

## Download & Install

<div align="center">
  <a href="https://github.com/mehedi2580/Music/releases/latest">
    <img src="assets/badge-github.png" height="64" alt="Get it on GitHub Releases">
  </a>
</div>

Download the latest stable APK from **[GitHub Releases](https://github.com/mehedi2580/Music/releases/latest)**.

| Architecture | Recommended For |
| :--- | :--- |
| **`arm64-v8a`** | Most modern 64-bit Android phones *(recommended)* |
| **`universal`** | Any device if you're unsure about your CPU architecture |
| **`armeabi-v7a`** | Older 32-bit ARM devices |
| **`x86_64` / `x86`** | Emulators and x86 tablets / Chromebooks |

> [!NOTE]
> This fork uses the same application ID as upstream Booming Music with a different signature. Please uninstall the official upstream app before installing this APK.

<details>
<summary>Looking for the official upstream release?</summary>
<br>

- [Play Store](https://play.google.com/store/apps/details?id=com.mardous.booming)
- [F-Droid](https://f-droid.org/packages/com.mardous.booming/)
- [Upstream GitHub Releases](https://github.com/mardous/BoomingMusic/releases)

</details>

---

## Build Locally

Requires **JDK 21** and Android SDK.

```bash
git clone https://github.com/mehedi2580/Music.git
cd Music
./gradlew assembleGithubRelease
```

---

## Credits & License

- **Original App:** [Christians Martínez A. (mardous)](https://github.com/mardous) and all upstream contributors.
- **Fork Maintainer:** [Mehedi Hasan](https://github.com/mehedi2580)
- **License:** Licensed under **GNU GPL v3.0** — see [LICENSE.txt](LICENSE.txt) for details.
