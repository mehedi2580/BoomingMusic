<div align="center">

<img src="metadata/en-US/images/icon.png" width="160" height="160" alt="Booming Music icon">

# Booming Music

A fork of [BoomingMusic](https://github.com/mardous/BoomingMusic), made better
than the original with extra options and refinements.

[![Latest Release](https://img.shields.io/github/v/release/mehedi2580/BoomingMusic?style=for-the-badge&label=Release&logo=github)](https://github.com/mehedi2580/BoomingMusic/releases/latest)
[![License: GPL v3](https://img.shields.io/github/license/mehedi2580/BoomingMusic?style=for-the-badge&color=orange&label=License&logo=gnu)](LICENSE.txt)

</div>

## What's in this fork

- **Enhanced color styles** — Vibrant Color Enhanced and Material You
  Enhanced player color modes. On song change, the new color spreads in a
  smooth circular reveal from the play button. Available in the Default
  and Plain player styles (Material You Enhanced also in M3 and Expressive).
- **Progress bar style** — choose Default, Flat, or Squiggly in
  Settings → Now Playing. All three are the same thickness as the original,
  with keyboard and TalkBack seek support.
- **Sleep timer** — sliders restyled to match the volume slider, so the
  ends are no longer cut off.
- **Mini player fixes** — song title and artist no longer blink, jump, or
  overlap on song change or shuffle, and toggling shuffle no longer
  changes the playing song or restarts it.
- **Cover and queue fixes** — no cover blink on shuffle, and queue
  reordering no longer shows the wrong song.
- **Fork credit** — maintainer shown in the app's About screen.

More improvements will be added over time.

## Download

Download the latest stable release from
**[GitHub Releases](https://github.com/mehedi2580/BoomingMusic/releases/latest)**
— APKs for arm64-v8a, armeabi-v7a, universal, x86 and x86_64, as separate
downloads. Most phones need **arm64-v8a**.

The fork APK has the same app ID as the official app but a different
signature, so uninstall the official app before installing it.

For the official release, use upstream:
[Play Store](https://play.google.com/store/apps/details?id=com.mardous.booming) ·
[F-Droid](https://f-droid.org/packages/com.mardous.booming/) ·
[GitHub Releases](https://github.com/mardous/BoomingMusic/releases)

## Build locally

```bash
./gradlew assembleGithubRelease
```

## Credits

Original app by [mardous](https://github.com/mardous) and contributors.
Fork by [Mehedi Hasan](https://github.com/mehedi2580).

## License

GPLv3. See [LICENSE.txt](LICENSE.txt).
