# G95NC DDC/CI Controller App

A lightweight, standalone Desktop application built with Kotlin and Compose Multiplatform to control the Samsung Odyssey G95NC monitor (PBP layouts, inputs, and audio sources) across Windows, Linux, and macOS.

This app is a frontend and extension of the reverse-engineered scripts from the [g95nc-ddc](https://github.com/mwd102/g95nc-ddc) repository.

> [!WARNING]
> **Experimental and vibe-coded.** This app was built largely with AI assistance ([Claude Code](https://claude.com/claude-code) and [Antigravity](https://antigravity.google/)/Gemini) as a personal project. It works on my setup, but it sends raw DDC/CI commands to your monitor - use it at your own risk, and expect rough edges.

> [!NOTE]
> **Windows status.** I haven't personally tested the Windows build (native DXVA2 backend and `.msi` installer) on real Windows hardware, though it has been reported as working by a user in the comments on [my blog post](https://www.emanuelepapa.dev/control-your-samsung-odyssey-g95nc-57-pbp-layouts-and-inputs-from-the-desktop-with-g95nc-controller/). Reports and fixes are still very welcome.

<p align="center">
  <img src="docs/screenshots/dashboard-dark.png" alt="Dashboard (dark theme)" width="420">
  <img src="docs/screenshots/dashboard-light.png" alt="Dashboard (light theme)" width="420">
</p>
<p align="center">
  <img src="docs/screenshots/settings-dark.png" alt="Settings" width="360">
</p>

## Features
- **Cross-Platform**: Runs on Windows, Linux, and macOS.
- **System Tray / Menu Bar**: Lives in the tray for quick access.
- **Presets**: Save and quickly apply your favorite layout and source combinations with one click.
- **Start at login**: Quietly in the tray/menu bar - a Settings option on macOS, an `install.sh`
  option on Linux (portable build).
- **Standalone on Windows**: Uses JNA to bind directly to the Win32 `dxva2.dll` API — no Python or vendor software required.
- **Linux & macOS**: Seamlessly integrates with `ddcutil` and `betterdisplaycli`.

## Download
Prebuilt installers are attached to every [GitHub Release](../../releases/latest):

| OS | File |
|---|---|
| macOS (Apple Silicon) | `G95NC-Controller-<version>-macos-arm64.dmg` |
| macOS (Intel) | `G95NC-Controller-<version>-macos-x64.dmg` |
| Windows | `G95NC-Controller-<version>-windows-x64.msi` |
| Linux (Debian/Ubuntu) | `G95NC-Controller-<version>-linux-x64.deb` |
| Linux (Fedora/openSUSE) | `G95NC-Controller-<version>-linux-x64.rpm` |
| Linux (portable, any distro) | `G95NC-Controller-<version>-linux-x64.tar.gz` |

The portable archive is meant for immutable distros (Bazzite, Silverblue, SteamOS...) or anywhere
you'd rather not install a package. It bundles its own Java runtime and an `install.sh` that sets it
up for your user only (no root): it asks where to put the app (default `~/Apps/G95NC-Controller`),
adds it to your start menu, and optionally starts it on login.
```bash
tar -xzf G95NC-Controller-<version>-linux-x64.tar.gz
./G95NC-Controller-<version>/install.sh
```
Afterwards, from the install folder:
```bash
~/Apps/G95NC-Controller/install.sh --update      # download and install the latest release
~/Apps/G95NC-Controller/install.sh --uninstall   # remove it (keeps your settings/presets)
```
Running `install.sh` from a newer unpacked release also updates in place. See `install.sh --help`
for all options. You can also skip the installer and just run
`"./G95NC-Controller-<version>/bin/G95NC Controller"` directly.

The builds are **not code-signed**. On macOS, right-click the app and choose *Open* the first time
(or run `xattr -dr com.apple.quarantine "/Applications/G95NC Controller.app"`); on Windows,
SmartScreen will ask you to confirm under *More info -> Run anyway*.

## Requirements
- **Monitor firmware**: Your G95NC must be running firmware **`1009.2`** (`M-C9557GGPA-1009.2`).
- **Windows**: No external requirements.
- **Linux**: [ddcutil](https://www.ddcutil.com/) must be installed.
- **macOS**: [betterdisplaycli](https://github.com/waydabber/betterdisplaycli) must be installed.

> [!IMPORTANT]
> **Firmware `1009.2` is required.** Earlier firmware versions (`1007.0` and `1008.2`) do **not** support the vendor-specific DDC/CI codes (`0xE2`, `0xE3`, `0xE8`) needed for PBP/PIP and per-pane source switching — queries return `Unsupported feature code` and writes have no effect (see [rockowitz/ddcutil#397](https://github.com/rockowitz/ddcutil/issues/397)).
>
> Depending on your region, Samsung's local support page may still list `1008.2` as the latest version; `1009.2` is currently available on Samsung's Korean support page and has been [confirmed on Reddit](https://www.reddit.com/r/ultrawidemasterrace/comments/1puluzt/samsung_odyssey_neo_g9_57_g95nc_new_firmware) to work on EU and North American units as well (flash at your own risk). Because these VCP codes are undocumented, future firmware updates could also change or remove them.

## Building and Running
The app is built using Gradle and Compose Multiplatform.

To run the app directly:
```bash
./gradlew run
```

To package a standalone executable/installer for your current OS:
```bash
./gradlew package
```
(This will output to `build/compose/binaries/main/`)

To run the tests:
```bash
./gradlew test
```

The README screenshots are rendered off-screen from fake monitor state (no monitor needed):
```bash
./gradlew test --tests '*ScreenshotGenerator*' -PscreenshotsDir=docs/screenshots
```

## Releasing
CI runs the tests on Linux, macOS and Windows for every push and pull request. Notable changes go
under `[Unreleased]` in [CHANGELOG.md](CHANGELOG.md) as they're made.

To publish a release:
1. In `CHANGELOG.md`, rename `[Unreleased]` to the new version and date (e.g.
   `## [1.1.0] - 2026-10-20`), add a fresh empty `[Unreleased]` above it, update the compare links
   at the bottom, and commit.
2. Push a matching tag - the tag is the only place the version lives (local builds show `dev`):
   ```bash
   git tag v1.1.0 && git push origin v1.1.0
   ```

The [Release workflow](.github/workflows/release.yml) builds the installers on each OS and publishes
a GitHub Release for that tag, using that version's `CHANGELOG.md` section as the release notes (or
GitHub's auto-generated notes if there is none). You can also draft the release in GitHub's UI with
a new tag instead of step 2 - the installers get attached to it and your notes are kept.

## Architecture
- `MonitorController`: Interface defining the core interactions.
- `Win32Dxva2Controller`: JNA implementation for Windows. No automated test coverage exists for
  this one (unlike the other two, which are exercised via a fake command runner) - exercising it
  means either a real Windows box or mocking the JNA interface itself. Correctness here currently
  relies on manual testing on real Windows hardware.
- `DdcutilController`: `ProcessBuilder` implementation for Linux.
- `BetterDisplayCliController`: `ProcessBuilder` implementation for macOS.

## Debug mode
Settings has a collapsed-by-default "Show Debug Info" section (not shown prominently, since it's
meant for development/troubleshooting rather than everyday use) that reads and displays the raw
values of every VCP code this app knows about, including the vendor codes the monitor answers but
nobody has decoded yet (see [docs/PROTOCOL.md](docs/PROTOCOL.md)), with a Copy button. It only
reads - it never writes - so it's safe to use freely while diagnosing an issue.

## Design notes
- **No background status polling, by design.** The dashboard fetches the monitor's status once
  when it opens, and otherwise only re-fetches on an explicit user action (Refresh, applying a
  layout/source/preset). It deliberately does **not** poll on a timer to keep itself in sync with
  changes made outside the app (e.g. switching inputs from the monitor's own remote/OSD). DDC/CI
  is a slow, easily-congested channel on every OS this app targets - background polling would mean
  three cross-platform code paths (a subprocess spawn on Linux/macOS, a native DXVA2 call on
  Windows) continuously contending with the monitor's own on-screen menu and with each other. If
  the on-screen state and the app's displayed state drift apart, hit Refresh.

## Known limitations / open investigations
This README stays focused on installing and using the app. How the monitor's DDC/CI control
actually works (measured on a real G95NC, Windows, firmware 1009.2) is written up in
[docs/PROTOCOL.md](docs/PROTOCOL.md). Unresolved questions and deliberately-deferred fixes live in
[INVESTIGATIONS.md](INVESTIGATIONS.md): 3-way panes 1-2 not being readable yet, an Off/Single
Source false-read quirk, DDC/CI channel degradation under heavy use, undecoded vendor codes, and
Linux/macOS timing that hasn't been re-tested.

## Parked ideas (not yet decided)
- **Keyboard shortcuts** for common actions (layout/source switching, presets). Not yet
  implemented - still needs a decision on scope (global tray-level shortcuts vs. just within the
  open dashboard window) before it's worth picking a shortcut scheme.

## Credits
The DDC/CI protocol details this app relies on (VCP codes, PBP layouts, source values) come from
the reverse-engineering work in [g95nc-ddc](https://github.com/mwd102/g95nc-ddc) by Michael Dobson,
licensed under MIT. Thanks for doing the hard part!

## License
[MIT](LICENSE) - includes the upstream g95nc-ddc license notice.
