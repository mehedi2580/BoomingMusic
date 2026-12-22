<div align="center">

<img src="metadata/en-US/images/icon.png" width="160" height="160" alt="Booming Music icon">

# Booming Music

A fork of [BoomingMusic](https://github.com/mardous/BoomingMusic), made better
than the original with extra options and refinements.

## What's in this fork

- **Progress bar style** — choose Default, Flat, or Squiggly in
  Settings → Now Playing. All three are the same thickness as the original.
- **APK builds** — stable and debug APKs are built automatically on every push.

More improvements will be added over time.

## Download

[Actions](https://github.com/mehedi2580/BoomingMusic/actions)
→ latest successful **Build APKs** run → stable and debug APKs, as two
separate downloads.

The stable APK has the same app ID as the official app but a different
signature, so uninstall the official app before installing it. The debug APK
installs alongside it.

For the official release, use upstream:
[Play Store](https://play.google.com/store/apps/details?id=com.mardous.booming) ·
[F-Droid](https://f-droid.org/packages/com.mardous.booming/) ·
[GitHub Releases](https://github.com/mardous/BoomingMusic/releases)

## Build locally

```bash
./gradlew assembleGithubRelease assembleGithubDebug
```

## Credits

Original app by [mardous](https://github.com/mardous) and contributors.
Fork by [mehedi2580](https://github.com/mehedi2580).

## License

GPLv3. See [LICENSE.txt](LICENSE.txt).
