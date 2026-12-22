# Changelog

All notable changes to this project are documented here. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

When releasing, rename `[Unreleased]` to the new version and date, then push the matching tag -
the release workflow uses that section as the GitHub release notes.

## [Unreleased]

### Fixed
- 3-way PBP status detection failed to connect or omitted the third pane: decode the verified
  16-bit packed `0xE3` format (`bit 15 = 1`, three 5-bit `SourceCode.e3Code` fields left-to-right)
  and map `0xE2 = 0x3907` to `Layout.PBP_3_SQUARE_CENTER`.

## [1.1.1] - 2026-11-16

### Fixed
- Packaged app crash at launch (`ClassNotFoundException: java.net.http.HttpClient`) by using
  `HttpURLConnection` (`java.base`) in `UpdateChecker` instead of the unbundled `java.net.http`
  module.

## [1.1.0] - 2026-11-16

> **Note:** Packaged `1.1.0` builds crash at launch (`java.net.http` missing from the bundled
> runtime) — use [1.1.1] instead.

### Added
- Preset editor dialog: create presets from scratch (layout, per-pane inputs, audio source)
  and edit all fields of existing presets, alongside "Save Current as Preset".
- Firmware `1009.2` requirement notice: one-time first-launch dialog, connection-failure hint,
  and README documentation.
- Update checker against GitHub Releases: automatic check at launch with a dismissible
  dashboard banner, a "Check for updates at launch" setting, and a manual "Check for Updates"
  button in the About dialog.

### Changed
- Monochrome split-screen system tray / menu bar icon adapting to OS light and dark themes
  across macOS, Linux, and Windows (keeping the full-color app/Dock icon).

## [1.0.0] - 2026-10-11

First public release.

### Added
- Control the Samsung Odyssey G95NC's PBP/PIP layouts, input sources and audio source over DDC/CI,
  from a dashboard window or straight from the system tray / menu bar.
- Presets: save, apply, rename, reorder and delete layout + source combinations.
- Safe Mode: changes auto-revert after a countdown unless confirmed.
- Light, dark and follow-system themes.
- Lives in the tray / menu bar: on macOS it has no Dock icon, and on Linux it keeps running in the
  tray when the dashboard is closed.
- Start at login, quietly in the tray / menu bar: a Settings option on macOS, and an option of the
  Linux portable build's `install.sh`.
- Installers for macOS (Apple Silicon and Intel `.dmg`), Windows (`.msi`, untested) and Linux
  (`.deb`, `.rpm`), plus a portable Linux `.tar.gz` for immutable distros (Bazzite, Silverblue,
  SteamOS...) whose `install.sh` adds a start menu entry and supports `--update` and `--uninstall`.

[Unreleased]: https://github.com/ema987/g95nc-ddc-app/compare/v1.1.1...HEAD
[1.1.1]: https://github.com/ema987/g95nc-ddc-app/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/ema987/g95nc-ddc-app/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/ema987/g95nc-ddc-app/releases/tag/v1.0.0
